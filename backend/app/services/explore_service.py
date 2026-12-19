"""Stateless Explore catalog browser over Hugging Face Parquet.

This module is deliberately separate from ``job_search`` (Matched).  It queries
the HF Parquet index directly with DuckDB httpfs and returns real pagination
totals.  No local index, no profile ranking, no background crawls, no live
refresh.
"""

from __future__ import annotations

import os
import re
import logging
from typing import Any

from pydantic import BaseModel, Field, field_validator

logger = logging.getLogger(__name__)

# Lazy duckdb import, mirroring job_search so the module stays importable in
# minimal test environments.
try:
    import duckdb as _duckdb_mod
except Exception:  # noqa: BLE001
    _duckdb_mod = None  # type: ignore[assignment]

duckdb = _duckdb_mod  # module-level alias some tests monkeypatch

# Module globals that tests may reset/monkeypatch (mirrors job_search).
_HF_CONN: Any = None
_HF_HTTPFS_LOADED: bool = False
_HF_SECRET_TOKEN: str | None = None

# Columns actually present in index.parquet that Explore needs.
EXPLORE_COLUMNS = (
    "job_id",
    "title",
    "company",
    "country",
    "country_code",
    "region",
    "category",
    "career_family",
    "location",
    "remote",
    "remote_scope",
    "salary_min",
    "salary_max",
    "posted_at",
    "closing_date",
    "apply_url",
    "skills_tags",
    "source_name",
)

_COUNTRY_RE = re.compile(r"^[A-Z]{2}$")


def _hf_duckdb():
    """Return the duckdb module, importing it lazily if needed."""
    global duckdb
    if duckdb is None:
        try:
            import duckdb as _duckdb

            duckdb = _duckdb
        except Exception as exc:  # noqa: BLE001
            raise ImportError("duckdb is required for explore search") from exc
    return duckdb


def _reset_hf_connection() -> None:
    global _HF_CONN, _HF_HTTPFS_LOADED, _HF_SECRET_TOKEN
    con = _HF_CONN
    _HF_CONN = None
    _HF_HTTPFS_LOADED = False
    _HF_SECRET_TOKEN = None
    if con is not None:
        try:
            con.close()
        except Exception:  # noqa: BLE001
            pass


def _hf_connection(duckdb_mod: Any) -> Any:
    """Create and configure a DuckDB connection for one explore request."""
    global _HF_CONN, _HF_HTTPFS_LOADED, _HF_SECRET_TOKEN
    if _HF_CONN is not None and _HF_CONN is not False:
        # Reuse an existing live connection when present.
        con = _HF_CONN
    else:
        con = duckdb_mod.connect()
        try:
            con.execute("SET home_directory='/tmp'")
            con.execute("SET temp_directory='/tmp'")
            con.execute("SET memory_limit = '64MB'")
            con.execute("SET threads = 1")
            con.execute("SET preserve_insertion_order = false")
        except Exception:
            try:
                con.close()
            except Exception:  # noqa: BLE001
                pass
            raise
        _HF_CONN = con
        _HF_HTTPFS_LOADED = False
        _HF_SECRET_TOKEN = None

    if not _HF_HTTPFS_LOADED:
        con.execute("INSTALL httpfs; LOAD httpfs;")
        _HF_HTTPFS_LOADED = True

    token = os.environ.get("HF_TOKEN") or os.environ.get("HUGGING_FACE_HUB_TOKEN")
    if token and token != _HF_SECRET_TOKEN:
        try:
            con.execute("CREATE SECRET hf_applyallai (TYPE huggingface, TOKEN ?)", [token])
        except Exception:  # noqa: BLE001
            pass
        _HF_SECRET_TOKEN = token
    return con


class ExploreRequest(BaseModel):
    query: str = ""
    country: str | None = None
    remote_only: bool = False
    posted_within_days: int | None = None
    min_salary: float | None = None
    sort: str = "newest"
    offset: int = Field(default=0, ge=0)
    limit: int = Field(default=20, ge=1, le=50)

    @field_validator("sort", mode="before")
    @classmethod
    def _sort(cls, value: Any) -> str:
        v = str(value or "newest").strip().lower()
        return v if v in {"newest", "salary_desc"} else "newest"

    @field_validator("country", mode="before")
    @classmethod
    def _country(cls, value: Any) -> str | None:
        if value is None:
            return None
        v = str(value).strip().upper()
        if v == "":
            return None
        return v

    @field_validator("posted_within_days", mode="before")
    @classmethod
    def _pwd(cls, value: Any) -> int | None:
        if value is None or value == "":
            return None
        try:
            return max(0, int(value))
        except (TypeError, ValueError):
            return None

    @field_validator("min_salary", mode="before")
    @classmethod
    def _ms(cls, value: Any) -> float | None:
        if value is None or value == "":
            return None
        try:
            return float(value)
        except (TypeError, ValueError):
            return None

    @field_validator("limit", mode="before")
    @classmethod
    def _limit(cls, value: Any) -> int:
        try:
            v = int(value)
        except (TypeError, ValueError):
            v = 20
        return max(1, min(50, v))

    @field_validator("offset", mode="before")
    @classmethod
    def _offset(cls, value: Any) -> int:
        try:
            v = int(value)
        except (TypeError, ValueError):
            v = 0
        return max(0, v)


def _parquet_path(country: str | None, remote_only: bool) -> str:
    if country:
        cc = country.strip().upper()
        if not _COUNTRY_RE.match(cc):
            raise ValueError(f"invalid country: {country!r}")
        return f"hf://datasets/Ferax12/applyallai-jobs/{cc}/*/index.parquet"
    if remote_only:
        return "hf://datasets/Ferax12/applyallai-jobs/GLOBAL_REMOTE/*/index.parquet"
    return "hf://datasets/Ferax12/applyallai-jobs/*/*/index.parquet"


def _build_where(req: ExploreRequest) -> tuple[str, list[Any]]:
    conditions: list[str] = ["(closing_date IS NULL OR closing_date >= CURRENT_DATE)"]
    params: list[Any] = []

    if req.posted_within_days:
        days = int(req.posted_within_days)
        conditions.append(f"posted_at >= CURRENT_DATE - INTERVAL '{days}' DAY")

    if req.remote_only:
        conditions.append("remote = true")

    if req.min_salary is not None:
        conditions.append("(salary_max >= ? OR salary_min >= ?)")
        params.append(float(req.min_salary))
        params.append(float(req.min_salary))

    q = (req.query or "").strip()
    if q:
        tokens = [t for t in re.split(r"\s+", q) if t]
        for tok in tokens:
            conditions.append(
                "(title ILIKE ? OR company ILIKE ? OR location ILIKE ? OR CAST(skills_tags AS VARCHAR) ILIKE ?)"
            )
            like = f"%{tok}%"
            params.extend([like, like, like, like])

    return " AND ".join(conditions), params


def _row_to_listing(columns: list[str], row: tuple) -> dict[str, Any]:
    data = dict(zip(columns, row))
    # Normalise types for JSON serialization.
    out: dict[str, Any] = {}
    for k, v in data.items():
        if hasattr(v, "isoformat"):
            out[k] = v.isoformat() if v is not None else None
        else:
            out[k] = v
    # Ensure skills_tags is a list-friendly value (keep as-is).
    return out


def _execute_explore(req: ExploreRequest) -> dict[str, Any]:
    # Validate country strictly.
    if req.country is not None and not _COUNTRY_RE.match(req.country.strip().upper()):
        raise ValueError(f"invalid country: {req.country!r}")

    path = _parquet_path(req.country, req.remote_only)
    where_sql, where_params = _build_where(req)

    projection = ", ".join(EXPLORE_COLUMNS)
    from_sql = f"read_parquet('{path}', union_by_name=true)"

    count_sql = f"SELECT COUNT(*) FROM {from_sql} WHERE {where_sql}"
    order_by = (
        "posted_at DESC NULLS LAST"
        if req.sort == "newest"
        else "salary_max DESC NULLS LAST, posted_at DESC NULLS LAST"
    )
    select_sql = (
        f"SELECT {projection} FROM {from_sql} WHERE {where_sql} "
        f"ORDER BY {order_by} LIMIT ? OFFSET ?"
    )

    duckdb_mod = _hf_duckdb()
    con = None
    try:
        con = _hf_connection(duckdb_mod)
        # COUNT
        cur = con.execute(count_sql, where_params)
        total_row = cur.fetchone()
        total = int(total_row[0]) if total_row else 0
        # SELECT
        select_params = list(where_params) + [int(req.limit), int(req.offset)]
        cur2 = con.execute(select_sql, select_params)
        columns = [d[0] for d in cur2.description]
        rows = cur2.fetchall()
        listings = [_row_to_listing(columns, r) for r in rows]
        has_more = (req.offset + len(listings)) < total
        next_offset = req.offset + len(listings) if has_more else None
        return {
            "listings": listings,
            "total": total,
            "has_more": has_more,
            "next_offset": next_offset,
        }
    except Exception as exc:  # noqa: BLE001
        # Reset the shared connection so a broken one does not poison later calls.
        _reset_hf_connection()
        raise
    finally:
        # Per-request close is not done on the shared connection (reuse), but we
        # ensure cleanup on failure paths above.  Nothing to close here.
        pass


def explore_jobs(payload: Any = None, **kwargs: Any) -> dict[str, Any]:
    """Public entry point used by the HTTP route and tests.

    Accepts either a dict, an ``ExploreRequest``, or keyword arguments.
    """
    if isinstance(payload, ExploreRequest):
        req = payload
    elif isinstance(payload, dict):
        req = ExploreRequest(**payload)
    elif payload is None:
        req = ExploreRequest(**kwargs)
    else:
        # Maybe a pydantic model or mapping.
        try:
            req = ExploreRequest(**dict(payload))
        except Exception:
            req = ExploreRequest(**kwargs)
    # If kwargs provided alongside payload, merge.
    if kwargs and not isinstance(payload, ExploreRequest):
        merged = {}
        if isinstance(payload, dict):
            merged.update(payload)
        merged.update(kwargs)
        req = ExploreRequest(**merged)

    try:
        return _execute_explore(req)
    except ValueError as exc:
        # Invalid country etc. -> re-raise as ValueError (route converts to 400).
        raise
    except Exception as exc:  # noqa: BLE001
        # Convert any DuckDB/httpfs failure into a 502-facing exception.
        # Use HTTPException if fastapi available.
        try:
            from fastapi import HTTPException

            raise HTTPException(
                status_code=502,
                detail={"error": str(exc), "code": "hf_query_failed"},
            ) from exc
        except ImportError:
            raise RuntimeError(f"hf_query_failed: {exc}") from exc


# Aliases for callers/tests that expect different names.
explore = explore_jobs
run_explore = explore_jobs
search_explore = explore_jobs


__all__ = [
    "ExploreRequest",
    "explore_jobs",
    "explore",
    "run_explore",
    "search_explore",
    "EXPLORE_COLUMNS",
]
