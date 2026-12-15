"""``/api/v1/jobs/search`` orchestration.

Execution flow:

1. Query the shared local catalog and rank with :mod:`ranking`
   (BM25 + dense similarity + skills/title/metadata/recency).
2. If fewer than ten candidates survive, schedule a *background* refresh from
   the zero-key feeds and best-effort boards (never blocks the response).
3. For ``tier="pro"``, merge JSearch/SerpAPI results through the paid gate,
   upsert them into the catalog and re-rank.
"""

from __future__ import annotations

try:  # optional dependency for HF Parquet access
    import duckdb
except Exception:  # noqa: BLE001 - keep module importable without duckdb
    duckdb = None  # type: ignore[assignment]

import concurrent.futures
import gc
import logging
import os
import re
import threading
import time
from typing import Any, Mapping

from pydantic import BaseModel, Field, field_validator

from .. import contracts
from . import ranking, regions as _regions_mod, remote_scope, sponsor_register, sponsorship
from . import search as eligibility
from .engines import (
    fetch_public_feeds,
    search_boards,
    search_pro,
    sync_ats,
)
from .engines.common import get_search_cache, stable_key
from .job_index import (
    NormalizedJob,
    _as_datetime,
    dedupe_jobs,
    get_job_index,
)
from .org_chart import build_org_chart

logger = logging.getLogger(__name__)

MIN_LOCAL_MATCHES = 15
REFRESH_COOLDOWN_SECONDS = 600

#: Live-refresh time budget per request; the request never waits longer.
LIVE_REFRESH_TIMEOUT_SECONDS = 4.0
#: HF Parquet search gets its own, larger budget: one cold httpfs query is
#: slower than an in-memory feed fetch and must not be cut off at 4 s.
HF_SEARCH_TIMEOUT_SECONDS = 25.0

#: Hard cap on local index rows pulled into RAM per search.  ``limit=None``
#: used to load every row, including description/raw JSON, on a 512 MB box.
INDEX_QUERY_LIMIT = 200

#: Maximum HF partition scans per request.  Each partition is one httpfs
#: query that buffers its own parquet pages, so two is the safe ceiling for a
#: 512 MB box; the loop stops early once enough rows are collected.
HF_MAX_PARTITION_SCANS = 4
HF_CATEGORIES = (
    "it_software",
    "data_ai",
    "healthcare",
    "finance",
    "design",
    "sales_marketing",
    "trades_manual",
    "operations_ngo",
    "general",
)
_COUNTRY_NAME_ISO = {
    "united states": "US", "usa": "US", "united kingdom": "GB", "uk": "GB",
    "canada": "CA", "australia": "AU", "india": "IN", "germany": "DE",
    "france": "FR", "spain": "ES", "italy": "IT", "netherlands": "NL",
    "singapore": "SG", "qatar": "QA", "united arab emirates": "AE", "uae": "AE",
    "saudi arabia": "SA", "bahrain": "BH", "kuwait": "KW", "oman": "OM",
    "pakistan": "PK", "remote": "GLOBAL_REMOTE", "worldwide": "GLOBAL_REMOTE",
    "global": "GLOBAL_REMOTE", "global remote": "GLOBAL_REMOTE", "global_remote": "GLOBAL_REMOTE",
}


def _normalize_hf_country(value: str) -> str:
    v = (value or "").strip()
    mapped = _COUNTRY_NAME_ISO.get(v.lower())
    if mapped:
        return mapped
    if len(v) == 2 and v.isalpha():
        return v.upper()
    return v.upper()


def _hf_region_for_country(country_code: str) -> tuple[str | None, list[str]]:
    """Canonical region name and sibling ISO codes for ``country_code``."""
    cc = (country_code or "").strip().upper()
    if not cc or cc == "GLOBAL_REMOTE":
        return None, []
    table = _regions_mod.regions()
    for region_name in (
        "EU", "EEA", "EUROPE", "MIDDLE_EAST", "NORTH_AMERICA",
        "LATAM", "APAC", "AFRICA", "EMEA",
    ):
        members = table.get(region_name, frozenset())
        if cc in members:
            return region_name, sorted(member for member in members if member != cc)
    return None, []


def _hf_region_countries(country_code: str) -> list[str]:
    """ISO codes of the smallest region that names ``country_code``."""
    return _hf_region_for_country(country_code)[1]


def _hf_work_mode(row: Mapping[str, Any]) -> str:
    """Normalize the HF row's work arrangement without guessing an unknown."""
    raw = str(row.get("work_mode") or row.get("work_arrangement") or "").strip().lower()
    if raw in {"remote", "hybrid", "onsite", "on-site", "office"}:
        return "onsite" if raw in {"on-site", "office"} else raw
    location = str(row.get("location") or "").lower()
    if "hybrid" in location:
        return "hybrid"
    if "on-site" in location or "onsite" in location:
        return "onsite"
    if row.get("remote") is True:
        return "remote"
    if str(row.get("country") or "").strip().upper() == "GLOBAL_REMOTE":
        return "remote"
    return "unknown"


def _hf_row_country(row: Mapping[str, Any]) -> str:
    value = str(row.get("country") or "").strip()
    return _normalize_hf_country(value) if value else ""


def _hf_row_reach(row: Mapping[str, Any]) -> dict[str, Any]:
    location = str(row.get("location") or "").replace("_", " ")
    description = str(row.get("description_text") or row.get("description") or "")
    return remote_scope.remote_scope_from_text(
        location_text=location,
        description=description,
        work_mode="remote",
        remote=True,
    )


def _hf_row_allowed(
    row: Mapping[str, Any],
    *,
    stage: str,
    requested_cc: str,
    region_codes: list[str],
    role_tokens: list[str],
) -> bool:
    """Enforce the keyword and country constraints for one fallback ring."""
    if not isinstance(row, Mapping):
        return False
    work_mode = _hf_work_mode(row)
    remote = work_mode == "remote" or (stage == "worldwide" and work_mode == "unknown")
    row_cc = _hf_row_country(row)
    if requested_cc:
        if stage == "country":
            if row_cc == requested_cc:
                pass
            elif remote and row_cc in {"", "GLOBAL_REMOTE", "WORLDWIDE"}:
                reach = _hf_row_reach(row)
                if remote_scope.covers_country(
                    reach["scope"], reach["countries"], requested_cc
                ) is not True:
                    return False
            else:
                return False
        elif stage == "region":
            # Only a remote role whose stated reach covers the requested country
            # may enter from the region ring.  Sibling onsite jobs never do.
            if not remote:
                return False
            if row_cc and row_cc not in {"GLOBAL_REMOTE", "WORLDWIDE", "", requested_cc, *region_codes}:
                return False
            reach = _hf_row_reach(row)
            if remote_scope.covers_country(
                reach["scope"], reach["countries"], requested_cc
            ) is not True:
                return False
        else:  # worldwide fallback
            if not remote:
                return False
            if row_cc and row_cc not in {"GLOBAL_REMOTE", "WORLDWIDE", "", requested_cc}:
                return False
    else:
        # No country was requested: only remote worldwide rows qualify.
        if not remote:
            return False
        if row_cc and row_cc not in {"GLOBAL_REMOTE", "WORLDWIDE", ""}:
            return False
    if role_tokens:
        haystack = " ".join(
            str(row.get(field) or "")
            for field in ("title", "company", "location", "description_text", "description")
        ).lower()
        if not any(token in haystack for token in role_tokens):
            return False
    return True


def _role_tokens(roles: list[str], skills: list[str], query: str | None) -> list[str]:
    """Split roles, skills and the query into up to five search tokens."""
    text = " ".join([query or "", *roles, *skills[:5]]).lower()
    stop = {"senior", "junior", "lead", "manager", "the", "and", "for", "with"}
    toks = [t for t in re.findall(r"[a-z0-9+#.]{2,}", text) if t not in stop]
    return list(dict.fromkeys(toks))[:5]


#: Only these indexed columns are read; never ``SELECT *`` from the parquet.
HF_INDEX_COLUMNS = (
    "job_id",
    "title",
    "company",
    "country",
    "location",
    "remote",
    "posted_at",
    "closing_date",
    "salary_min",
    "salary_max",
    "apply_url",
)

_LAST_REFRESH = 0.0
_REFRESH_LOCK = threading.Lock()

# Non-blocking single-flight flags: a timed-out worker keeps its flag until it
# really exits, so retries never stack another feed / DuckDB thread in RAM.
_LIVE_QUERY_IN_FLIGHT = threading.Lock()
_HF_FETCH_IN_FLIGHT = threading.Lock()

# One shared DuckDB connection for the whole process.
_HF_CONNECTION_LOCK = threading.RLock()
_HF_QUERY_LOCK = threading.RLock()
_HF_CONN: Any | None = None
_HF_HTTPFS_LOADED = False
_HF_SECRET_TOKEN: str | None = None


def live_refresh_enabled() -> bool:
    return os.environ.get("JOB_SEARCH_LIVE_REFRESH", "1").strip() != "0"


def _run_single_flight(
    flag: threading.Lock,
    fn: Any,
    *,
    timeout: float,
    name: str,
) -> Any | None:
    """Run ``fn`` once at a time; skip when a previous run is still in flight.

    On timeout the worker thread is *not* waited for (``shutdown(wait=False)``)
    and keeps the flag until it finishes, so client retries can never pile up
    concurrent workers.
    """
    if not flag.acquire(blocking=False):
        logger.info("job_search_in_flight task=%s", name)
        return None

    def _worker() -> Any:
        try:
            return fn()
        except Exception as exc:  # noqa: BLE001 - live sources degrade to local
            logger.warning("%s_failed error=%s", name, type(exc).__name__)
            return None
        finally:
            flag.release()

    pool = concurrent.futures.ThreadPoolExecutor(max_workers=1, thread_name_prefix=name)
    future = pool.submit(_worker)
    try:
        return future.result(timeout=timeout)
    except concurrent.futures.TimeoutError:
        logger.warning("%s_timeout timeout=%s", name, timeout)
        return None
    finally:
        pool.shutdown(wait=False)


class JobSearchRequest(BaseModel):
    roles: list[str] = Field(default_factory=list)
    skills: list[str] = Field(default_factory=list)
    location: str | None = None
    country: str | None = None
    city: str | None = None
    include_remote: bool = True
    closing_soon: bool = False
    work_modes: list[str] = Field(default_factory=list)
    employment_types: list[str] = Field(default_factory=list)
    remote_scopes: list[str] = Field(default_factory=list)
    seniorities: list[str] = Field(default_factory=list)
    posted_within_days: int = 0
    query: str | None = None
    tier: str = "free"
    limit: int = Field(default=25, ge=1, le=100)
    offset: int = Field(default=0, ge=0)
    # Browse mode: "matched"/"for_you" applies profile (roles/skills) filtering;
    # "all"/"all_jobs" browses the whole catalog unfiltered by profile.
    mode: str = "matched"
    all_jobs: bool = False
    unfiltered: bool = False
    profile_filter: bool = True
    # Eligibility facts from the client profile; absent means "not stated".
    needs_sponsorship: bool = False
    residence_country: str | None = None
    work_authorisations: list[str] = Field(default_factory=list)

    @field_validator("mode", mode="before")
    @classmethod
    def _mode(cls, value: Any) -> str:
        return str(value or "matched").strip().lower().replace(" ", "_").replace("-", "_")

    @field_validator(
        "roles", "skills", "work_modes", "employment_types", "work_authorisations",
        "remote_scopes", "seniorities",
        mode="before",
    )
    @classmethod
    def _coerce_list(cls, value: Any) -> list[str]:
        if value is None:
            return []
        if isinstance(value, str):
            return [item.strip() for item in value.split(",") if item.strip()]
        if isinstance(value, (list, tuple, set)):
            return [str(item).strip()[:120] for item in value if str(item).strip()]
        return []

    @field_validator("tier", mode="before")
    @classmethod
    def _tier(cls, value: Any) -> str:
        tier = str(value or "free").strip().lower()
        return tier if tier in {"free", "pro"} else "free"

    @field_validator("posted_within_days", mode="before")
    @classmethod
    def _posted_within_days(cls, value: Any) -> int:
        if value is None or value == "":
            return 0
        try:
            return max(0, int(value))
        except (TypeError, ValueError):
            return 0

    def search_text(self) -> str:
        parts = [*(self.roles or []), self.query or "", *(self.skills or [])]
        return " ".join(part.strip() for part in parts if part and part.strip()).strip()

    def all_jobs_mode(self) -> bool:
        if self.all_jobs or self.unfiltered or self.profile_filter is False:
            return True
        return self.mode in {"all", "all_jobs", "alljobs", "unfiltered", "browse", "everything"}

    def effective_search_text(self) -> str:
        if self.all_jobs_mode():
            return (self.query or "").strip()
        return self.search_text()

    def eligibility_policy(self) -> "eligibility.EligibilityPolicy | None":
        """Build the eligibility policy, or ``None`` when no fact was stated.

        An absent residence or authorisation is not treated as "none": the
        decision then stays ``UNCLEAR`` instead of rejecting the job.
        """
        residence = str(self.residence_country or "").strip().upper()
        if not (self.needs_sponsorship or residence or self.work_authorisations):
            return None
        return eligibility.EligibilityPolicy(
            remote_ok=self.include_remote,
            work_authorisations=frozenset(
                code for code in (str(item).strip().upper() for item in self.work_authorisations)
                if len(code) == 2 and code.isalpha()
            ),
            residence_country=residence if len(residence) == 2 and residence.isalpha() else None,
            sponsorship_needed=bool(self.needs_sponsorship),
        )


def _listing(
    job: Mapping[str, Any],
    policy: "eligibility.EligibilityPolicy | None" = None,
) -> dict[str, Any]:
    data = dict(job)
    # ``raw`` holds the full source payload (HTML, duplicated text) and no
    # client reads it; sending it on every listing dominates the response.
    data.pop("raw", None)
    description = data.get("description")
    if isinstance(description, str) and len(description) > 12_000:
        data["description"] = description[:12_000]
    # Structure-preserving descriptions need room for sections and the EEO block;
    # the org chart is always computed from the untruncated posting text.
    data["org_chart"] = build_org_chart(
        str(data.get("company") or ""),
        str(data.get("title") or ""),
        description if isinstance(description, str) else "",
    )
    data.setdefault("job_url", data.get("job_url") or "")
    data.setdefault("match_reasons", [])
    data.setdefault("match_score", 0.0)

    # Sponsorship (Phase 2): a stored decision with evidence wins, otherwise the
    # posting text is read. Silence stays UNKNOWN; the text is never guessed.
    sponsorship_fields = sponsorship.sponsorship_for_job(data)
    data["sponsorship"] = contracts.sponsorship_state(sponsorship_fields.get("sponsorship")).value
    data["sponsorship_evidence"] = list(sponsorship_fields.get("sponsorship_evidence") or [])
    if "requires_existing_work_authorisation" in sponsorship_fields:
        data["requires_existing_work_authorisation"] = sponsorship_fields[
            "requires_existing_work_authorisation"
        ]

    # Employer licence is an employer fact, separate from the vacancy statement.
    register = _sponsor_register()
    if register is None:
        data["sponsor_licence"] = "UNKNOWN"
        data["sponsor_licence_evidence"] = []
    else:
        licence, licence_evidence = register.licence_for(str(data.get("company") or ""))
        data["sponsor_licence"] = licence
        data["sponsor_licence_evidence"] = licence_evidence

    # Remote reach (Phase 2): supplied values win; otherwise read the posting.
    supplied_scope = str(data.get("remote_scope") or "").strip().upper()
    if supplied_scope:
        data["remote_scope"] = contracts.remote_scope(supplied_scope).value
        data["remote_countries"] = contracts.country_codes(data.get("remote_countries"))
    else:
        resolved = remote_scope.remote_scope_from_text(
            location_text=str(data.get("location_text") or data.get("location") or ""),
            description=description if isinstance(description, str) else None,
            work_mode=str(data.get("work_mode") or ""),
            remote=str(data.get("work_mode") or "").lower() == "remote"
            or bool(data.get("remote")),
            source_url=str(data.get("job_url") or "").strip() or None,
            observed_at=str(data.get("last_verified_at") or "").strip() or None,
        )
        data["remote_scope"] = resolved["scope"]
        data["remote_countries"] = resolved["countries"]
        data["remote_region"] = resolved["region"]
        data["remote_scope_evidence"] = resolved["evidence"]

    # Eligibility (Phase 2): the backend decides from the caller's facts plus
    # the facts above. Without a policy the stored value is kept, neutrally.
    data["eligibility"] = contracts.eligibility_state(data.get("eligibility")).value
    data["eligibility_evidence"] = list(data.get("eligibility_evidence") or [])
    data["eligibility_blockers"] = list(data.get("eligibility_blockers") or [])
    if policy is not None:
        decision = eligibility.evaluate_eligibility(data, policy)
        data["eligibility"] = decision.state
        data["eligibility_evidence"] = decision.evidence
        data["eligibility_blockers"] = decision.blockers
        data["eligibility_gates"] = decision.failed_gates

    data["salary_currency"] = contracts.currency_code(data.get("salary_currency"))
    data.setdefault("first_seen_at", None)
    data.setdefault("last_verified_at", None)
    # The client renders and orders results; this score is advisory metadata.
    data["match_score_advisory"] = True
    return data


_REGISTER_UNSET = object()


def _sponsor_register() -> "sponsor_register.SponsorRegister | None":
    """Load the optional register once per process; absent stays UNKNOWN."""
    cached = getattr(_sponsor_register, "_cached", _REGISTER_UNSET)
    if cached is not _REGISTER_UNSET:
        return cached  # type: ignore[return-value]
    loaded = sponsor_register.register_from_env()
    _sponsor_register._cached = loaded  # type: ignore[attr-defined]
    return loaded


def _query_index(
    index: Any,
    query_text: str,
    *,
    work_modes: list[str] | None = None,
    employment_types: list[str] | None = None,
    country: str | None = None,
    city: str | None = None,
) -> list[NormalizedJob]:
    kwargs = dict(
        query=query_text,
        work_modes=work_modes or [],
        employment_types=employment_types or [],
        country=country,
        city=city,
    )
    try:
        return index.query(limit=INDEX_QUERY_LIMIT, offset=0, **kwargs)
    except TypeError:  # older index has no filter parameters
        try:
            return index.query(limit=INDEX_QUERY_LIMIT, offset=0, query=query_text)
        except TypeError:
            return index.query(limit=INDEX_QUERY_LIMIT, offset=0)


def search_jobs(
    request: JobSearchRequest,
    *,
    user_id: str = "",
    index: Any | None = None,
    budget: Any | None = None,
    allow_pro: bool = True,
) -> dict[str, Any]:
    """Run the full multi-engine search and return the API payload."""
    index = index if index is not None else get_job_index()
    query_text = request.effective_search_text()
    # Only the typed query goes to the lexical index filter.  ``query_text``
    # also holds roles + skills, and ``plainto_tsquery`` needs every one of
    # those words in one posting, which emptied the local index in Matched
    # mode.  Roles and skills are scored by ``ranking`` instead.
    index_query = (request.query or "").strip()
    all_jobs = request.all_jobs_mode()

    # Redis/in-memory cache keyed on filters + pagination cursor.
    cache = get_search_cache()
    cache_key = stable_key(
        "jobsearch",
        query_text,
        request.work_modes,
        request.employment_types,
        request.remote_scopes,
        request.seniorities,
        request.posted_within_days,
        request.country,
        request.city,
        request.location,
        request.closing_soon,
        request.roles,
        request.skills,
        request.tier,
        request.offset,
        request.limit,
        getattr(index, "count", lambda: 0)(),
        request.mode,
        request.all_jobs,
        request.unfiltered,
        request.profile_filter,
        request.needs_sponsorship,
        request.residence_country,
        sorted(request.work_authorisations),
    )
    cached = cache.get(cache_key)
    if isinstance(cached, dict):
        return cached

    candidates = _query_index(
        index,
        index_query,
        work_modes=request.work_modes,
        employment_types=request.employment_types,
        country=request.country,
        city=request.city,
    )

    # Demand-driven city search: when a user picks a country/city and fewer
    # than 15 local rows exist, start online company discovery and crawl while
    # returning the matches already available.  ``crawl_in_progress`` tells the
    # client to refresh once more shortly.
    crawl_in_progress = False
    if (request.city or request.country) and len(candidates) < MIN_LOCAL_MATCHES:
        from .company_discovery import start_location_discovery

        crawl_in_progress = start_location_discovery(
            request.country or "",
            request.city or "",
            country_code=request.country or "",
        )

    # Bounded live refresh for explicit searches / thin catalogs: never sit on
    # stale index rows when the user typed a query or fewer than 15 survived.
    if ((request.query and str(request.query).strip()) or len(candidates) < 10) and live_refresh_enabled():
        def _live_query() -> list[NormalizedJob]:
            collected: list[NormalizedJob] = []
            try:
                feed_jobs, _sources = fetch_public_feeds(
                    query_text or "jobs", limit_per_feed=20
                )
                collected.extend(feed_jobs)
            except Exception as exc:  # noqa: BLE001
                logger.warning("live_feed_failed error=%s", type(exc).__name__)
            try:
                ats_jobs, _failures = sync_ats()
                collected.extend(ats_jobs)
            except Exception as exc:  # noqa: BLE001
                logger.warning("live_ats_failed error=%s", type(exc).__name__)
            return collected

        live_jobs = _run_single_flight(
            _LIVE_QUERY_IN_FLIGHT,
            _live_query,
            timeout=LIVE_REFRESH_TIMEOUT_SECONDS,
            name="live_query",
        )
        if live_jobs:
            try:
                index.upsert(live_jobs)
            except Exception as exc:  # noqa: BLE001
                logger.warning("live_upsert_failed error=%s", type(exc).__name__)
            candidates = _query_index(
                index,
                index_query,
                work_modes=request.work_modes,
                employment_types=request.employment_types,
                country=request.country,
                city=request.city,
            )

    pro_jobs: list[NormalizedJob] = []
    pro_source = ""
    if allow_pro and request.tier == "pro":
        try:
            pro_jobs, pro_source = search_pro(
                query_text or "jobs",
                location=request.location or "",
                country=request.country or "",
                limit=min(request.limit, 25),
                tier=request.tier,
                budget=budget,
            )
        except Exception as exc:  # noqa: BLE001 - paid tier degrades to free results
            logger.warning("pro_search_failed error=%s", type(exc).__name__)
            pro_jobs, pro_source = [], ""
        if pro_jobs:
            try:
                index.upsert(pro_jobs)
            except Exception as exc:  # noqa: BLE001 - a cache write must not fail search
                logger.warning("job_index_upsert_failed error=%s", type(exc).__name__)

    if pro_jobs:
        candidates = dedupe_jobs([*candidates, *pro_jobs])

    # Hugging Face Parquet catalog: when the local index is still thin, pull
    # rows from the HF partitions so the feed is never empty.  Network/DuckDB
    # errors degrade gracefully.
    hf_jobs: list[NormalizedJob] = []
    if len(candidates) < MIN_LOCAL_MATCHES:
        def _convert_hf_row(
            row: Any,
            *,
            stage: str,
            requested_cc: str,
            region_codes: list[str],
        ) -> NormalizedJob | None:
            try:
                if not isinstance(row, Mapping):
                    return None
                title = str(row.get("title") or "").strip()
                apply_url = str(row.get("apply_url") or row.get("job_url") or "").strip()
                if not title or not apply_url:
                    return None
                company = str(row.get("company") or "").strip() or "Unspecified employer"
                country_raw = row.get("country")
                row_cc = str(country_raw).strip().upper() if country_raw is not None and str(country_raw).strip() else ""
                # Region/worldwide fallback rows are remote roles whose reach
                # covers the request; they are not country-restricted rows.
                country = None if stage in {"region", "worldwide"} and row_cc != requested_cc else (row_cc or None)
                location = row.get("location")
                if isinstance(location, str):
                    location = location.replace("_", " ")
                work_mode = _hf_work_mode(row)
                if stage == "worldwide" and work_mode == "unknown":
                    work_mode = "remote"
                discovery_scope = stage
                scope_value: str | None = None
                scope_countries: list[str] = []
                if work_mode == "remote":
                    if stage == "worldwide" and not requested_cc:
                        scope_value, scope_countries = "WORLDWIDE", []
                    elif stage == "worldwide":
                        scope_value, scope_countries = "WORLDWIDE", []
                    elif stage == "region":
                        reach = _hf_row_reach(row)
                        if reach["scope"] == "WORLDWIDE":
                            scope_value, scope_countries = "WORLDWIDE", []
                        elif reach["scope"] == "REGION":
                            scope_value = "REGION"
                            scope_countries = list(reach["countries"] or sorted(region_codes))
                        else:
                            scope_value = "COUNTRY"
                            scope_countries = [requested_cc] if requested_cc else ([row_cc] if row_cc else [])
                    elif requested_cc:
                        if row_cc == requested_cc:
                            scope_value, scope_countries = "COUNTRY", [requested_cc]
                        else:
                            reach = _hf_row_reach(row)
                            if reach["scope"] == "WORLDWIDE":
                                scope_value, scope_countries = "WORLDWIDE", []
                            elif reach["scope"] == "REGION":
                                scope_value = "REGION"
                                scope_countries = list(reach["countries"] or [])
                            else:
                                scope_value, scope_countries = "COUNTRY", [requested_cc]
                    elif row_cc in {"GLOBAL_REMOTE", "WORLDWIDE", ""}:
                        scope_value, scope_countries = "WORLDWIDE", []
                if stage == "country" and requested_cc and row_cc != requested_cc:
                    if scope_value == "WORLDWIDE":
                        discovery_scope = "worldwide"
                    elif scope_value == "REGION":
                        discovery_scope = "region"
                posted_at = _as_datetime(row.get("posted_at"))
                closing = _as_datetime(row.get("closing_date"))
                salary_min = row.get("salary_min")
                salary_max = row.get("salary_max")
                job_id = row.get("job_id")
                return NormalizedJob(
                    source="huggingface",
                    source_job_id=str(job_id).strip() if job_id is not None and str(job_id).strip() else None,
                    title=title,
                    company=company,
                    location_text=str(location).strip() if location is not None and str(location).strip() else None,
                    country=country,
                    work_mode=work_mode,  # type: ignore[arg-type]
                    salary_min=salary_min,
                    salary_max=salary_max,
                    description=None,
                    posted_at=posted_at,
                    closing_at=closing,
                    expires_at=closing,
                    job_url=apply_url,
                    discovery_scope=discovery_scope,
                    remote_scope=scope_value,
                    remote_countries=scope_countries,
                    raw=dict(row),
                )
            except Exception:  # noqa: BLE001 - skip malformed rows
                return None

        def _fetch_hf() -> list[NormalizedJob]:
            remote_only = [m.lower() for m in (request.work_modes or [])] == ["remote"]
            wanted_text = " ".join(
                [*(request.roles or []), request.query or "", *(request.skills or [])]
            ).lower()
            cat_rules = [
                (r"\b(environment|environmental|chemist|chemistry|sustainability|wastewater|climate|energy|hse|ehs|ohsms|safety|lecturer|professor|faculty|academic|researcher|research fellow|postdoc|laboratory|lab\b)\b", "operations_ngo"),
                (r"\b(nurse|doctor|physician|medical|clinical|healthcare|hospital|pharmacist|therapist|biosafety)\b", "healthcare"),
                (r"\b(accountant|finance|financial|banker|auditor|tax|payroll|treasury|controller)\b", "finance"),
                (r"\b(designer|ux|ui|graphic|product design|illustrator|art director)\b", "design"),
                (r"\b(sales|marketing|growth|account executive|business development|seo|content|brand)\b", "sales_marketing"),
                (r"\b(electrician|plumber|carpenter|mechanic|welder|technician|maintenance)\b", "trades_manual"),
                (r"\b(operations|project coordinator|logistics|supply chain|humanitarian|ngo|program officer)\b", "operations_ngo"),
                (r"\b(software|developer|programmer|devops|backend|frontend|fullstack|sre|cloud|cyber|sysadmin)\b", "it_software"),
                (r"\b(data scientist|data analyst|data engineer|machine learning|ml engineer|bi analyst|sql|etl|warehouse)\b", "data_ai"),
            ]
            primary_cat = "general"
            for pat, cat in cat_rules:
                if re.search(pat, wanted_text):
                    primary_cat = cat
                    break
            base_cats = [primary_cat] + [c for c in HF_CATEGORIES if c != primary_cat]

            cc = _normalize_hf_country(request.country) if request.country else ""
            region_name, siblings = _hf_region_for_country(cc) if cc and cc != "GLOBAL_REMOTE" else (None, [])
            rings: list[tuple[str, list[tuple[str, str]], list[str]]] = []
            if cc and cc != "GLOBAL_REMOTE":
                # Explicit country -> region -> worldwide rings.  Each ring is
                # constrained by _hf_row_allowed; fallback rows are labelled
                # with the ring that produced them instead of being passed off
                # as country matches.
                rings.append(("country", [(cc, base_cats[0]), (cc, "general")], [cc]))
                if siblings:
                    region_codes = sorted({cc, *siblings})
                    rings.append(("region", [(siblings[0], base_cats[0])], region_codes))
                rings.append(("worldwide", [("GLOBAL_REMOTE", base_cats[0]), ("GLOBAL_REMOTE", "general")], []))
            else:
                rings.append(("worldwide", [("GLOBAL_REMOTE", cat) for cat in base_cats[:2]], []))

            role_tokens = _role_tokens(request.roles or [], request.skills or [], index_query)
            # Expand academic/environmental/safety terms so industry titles match
            expansions = {
                "environmental": ["sustainability", "environment", "hse", "ehs", "water"],
                "chemist": ["chemistry", "laboratory", "lab", "chemical", "analytical"],
                "lecturer": ["professor", "faculty", "academic", "instructor", "research"],
                "research": ["scientist", "fellow", "associate", "analyst"],
                "energy": ["renewable", "clean", "sustainability", "climate"],
            }
            for base, extras in expansions.items():
                if any(base in t for t in role_tokens):
                    for ex in extras:
                        if ex not in role_tokens:
                            role_tokens.append(ex)
            role_query = role_tokens[:6] or None
            collected: list[NormalizedJob] = []
            seen_urls: set[str] = set()
            wanted = max(15, min(int(request.limit or 20), 60))
            scans = 0
            for stage, ring, region_codes in rings:
                if len(collected) >= wanted or scans >= HF_MAX_PARTITION_SCANS:
                    break
                for country, category in ring:
                    if len(collected) >= wanted or scans >= HF_MAX_PARTITION_SCANS:
                        break
                    scans += 1
                    try:
                        rows = search_hf_partitions(
                            [(country, category)],
                            query=role_query,
                            remote_only=remote_only,
                            limit=wanted,
                        )
                        for row in rows or []:
                            if not _hf_row_allowed(
                                row,
                                stage=stage,
                                requested_cc=cc if cc != "GLOBAL_REMOTE" else "",
                                region_codes=region_codes,
                                role_tokens=role_tokens,
                            ):
                                continue
                            job = _convert_hf_row(
                                row,
                                stage=stage,
                                requested_cc=cc if cc != "GLOBAL_REMOTE" else "",
                                region_codes=region_codes,
                            )
                            if job is not None:
                                key = job.canonical_url or job.job_url
                                if key not in seen_urls:
                                    seen_urls.add(key)
                                    collected.append(job)
                    except Exception as exc:  # noqa: BLE001 - skip this partition
                        logger.warning(
                            "hf_search_failed partition=%s/%s error=%s",
                            country,
                            category,
                            type(exc).__name__,
                        )
                    finally:
                        _reset_hf_connection()
                        gc.collect()
            if not collected and role_query and scans < HF_MAX_PARTITION_SCANS:
                # Nothing matched the tokens: try the newest rows with the
                # same country and keyword constraints still enforced.
                for stage, ring, region_codes in rings:
                    for country, category in ring[:1]:
                        if scans >= HF_MAX_PARTITION_SCANS:
                            break
                        scans += 1
                        try:
                            rows = search_hf_partitions(
                                [(country, category)],
                                query=None,
                                remote_only=remote_only,
                                limit=wanted,
                            )
                            for row in rows or []:
                                if not _hf_row_allowed(
                                    row,
                                    stage=stage,
                                    requested_cc=cc if cc != "GLOBAL_REMOTE" else "",
                                    region_codes=region_codes,
                                    role_tokens=role_tokens,
                                ):
                                    continue
                                job = _convert_hf_row(
                                    row,
                                    stage=stage,
                                    requested_cc=cc if cc != "GLOBAL_REMOTE" else "",
                                    region_codes=region_codes,
                                )
                                if job is not None:
                                    key = job.canonical_url or job.job_url
                                    if key not in seen_urls:
                                        seen_urls.add(key)
                                        collected.append(job)
                        except Exception:  # noqa: BLE001
                            pass
                        finally:
                            _reset_hf_connection()
                            gc.collect()
            return collected

        hf_jobs = _run_single_flight(
            _HF_FETCH_IN_FLIGHT,
            _fetch_hf,
            timeout=HF_SEARCH_TIMEOUT_SECONDS,
            name="hf_search",
        ) or []

        if hf_jobs:
            try:
                index.upsert(hf_jobs)
            except Exception as exc:  # noqa: BLE001
                logger.warning("hf_upsert_failed error=%s", type(exc).__name__)
            candidates = dedupe_jobs([*candidates, *hf_jobs])

    ranked = ranking.rank_search_results(
        query=index_query,
        roles=[] if all_jobs else request.roles,
        skills=[] if all_jobs else request.skills,
        jobs=[job.model_dump(mode="json") for job in candidates],
        work_modes=request.work_modes,
        employment_types=request.employment_types,
        remote_scopes=request.remote_scopes,
        seniorities=request.seniorities,
        posted_within_days=request.posted_within_days,
        # Ranking compares ISO codes, so accept a country name here too.
        country=_normalize_hf_country(request.country) if request.country else None,
        city=request.city,
        location=request.location,
        closing_soon=request.closing_soon,
        limit=None,
        mode="all" if all_jobs else "matched",
    )

    total = len(ranked)
    page = ranked[request.offset : request.offset + request.limit]
    has_more = (request.offset + request.limit) < total
    next_cursor = (request.offset + request.limit) if has_more else None

    sources = sorted({str(item.get("source")) for item in ranked if item.get("source")})
    if pro_source and pro_source not in sources:
        sources.append(pro_source)

    policy = request.eligibility_policy()
    result = {
        "total": total,
        "total_count": total,
        "tier": request.tier,
        "listings": (_page_listings := [_listing(item, policy) for item in page]),
        "items": _page_listings,
        "sources_used": sources,
        "index_size": index.count() if hasattr(index, "count") else len(candidates),
        "needs_refresh": len(candidates) < MIN_LOCAL_MATCHES,
        "crawl_in_progress": crawl_in_progress,
        "offset": request.offset,
        "limit": request.limit,
        "has_more": has_more,
        "next_cursor": next_cursor,
    }
    cache.set(cache_key, result, ttl=600)
    return result


# ---------------------------------------------------------------------------
# Background refresh
# ---------------------------------------------------------------------------


def refresh_index(
    request: JobSearchRequest,
    *,
    index: Any | None = None,
    public_engine: Any = fetch_public_feeds,
    board_engine: Any = search_boards,
    ats_engine: Any = sync_ats,
    include_ats: bool = False,
) -> dict[str, Any]:
    """Fetch public feeds + best-effort boards and upsert into the catalog."""
    index = index if index is not None else get_job_index()
    query = request.search_text()
    jobs: list[NormalizedJob] = []
    sources: list[str] = []

    seed_queries = [query] if query.strip() else [
        "data analyst", "business intelligence", "bi engineer",
        "analytics engineer", "data engineer",
    ]
    for seed in seed_queries:
        try:
            feed_jobs, feed_sources = public_engine(seed, limit_per_feed=40)
            jobs.extend(feed_jobs)
            sources.extend(feed_sources)
        except Exception as exc:  # noqa: BLE001
            logger.warning("refresh_feeds_failed error=%s", type(exc).__name__)

    try:
        board_jobs = board_engine(
            query or "software engineer",
            request.location or "",
            work_mode=(request.work_modes or [None])[0],
            employment_type=(request.employment_types or [None])[0],
        )
        jobs.extend(board_jobs)
        sources.extend(sorted({job.source for job in board_jobs}))
    except Exception as exc:  # noqa: BLE001
        logger.warning("refresh_boards_failed error=%s", type(exc).__name__)

    if include_ats:
        try:
            ats_jobs, _failures = ats_engine()
            jobs.extend(ats_jobs)
            sources.extend(sorted({job.source for job in ats_jobs}))
        except Exception as exc:  # noqa: BLE001
            logger.warning("refresh_ats_failed error=%s", type(exc).__name__)

    added = index.upsert(jobs) if jobs else 0
    return {"fetched": len(jobs), "added": added, "sources": sorted(set(sources))}


def refresh_in_background(request: JobSearchRequest, *, index: Any | None = None) -> bool:
    """Schedule a refresh without blocking; returns whether one was started."""
    global _LAST_REFRESH
    if not live_refresh_enabled():
        return False
    now = time.monotonic()
    with _REFRESH_LOCK:
        if now - _LAST_REFRESH < REFRESH_COOLDOWN_SECONDS:
            return False
        _LAST_REFRESH = now

    def _run() -> None:
        try:
            refresh_index(request, index=index)
        except Exception as exc:  # noqa: BLE001 - background best-effort
            logger.warning("background_refresh_failed error=%s", type(exc).__name__)

    threading.Thread(target=_run, name="job-search-refresh", daemon=True).start()
    return True


# ---------------------------------------------------------------------------
# Hugging Face Parquet (DuckDB over httpfs) helpers
# ---------------------------------------------------------------------------


def _hf_duckdb():
    """Return the duckdb module, importing it lazily if needed."""
    global duckdb
    if duckdb is None:
        try:
            import duckdb as _duckdb

            duckdb = _duckdb
        except Exception as exc:  # noqa: BLE001 - surface a clear error to callers
            raise ImportError("duckdb is required for HF parquet search") from exc
    return duckdb


def _reset_hf_connection() -> None:
    """Drop the shared connection so the next query starts clean."""
    global _HF_CONN, _HF_HTTPFS_LOADED, _HF_SECRET_TOKEN
    with _HF_CONNECTION_LOCK:
        con = _HF_CONN
        _HF_CONN = None
        _HF_HTTPFS_LOADED = False
        _HF_SECRET_TOKEN = None
    if con is not None:
        try:
            con.close()
        except Exception:  # noqa: BLE001
            pass


#: Extension cache baked into the image.  Some container runtimes mount an
#: empty /tmp, which would hide a copy cached there.
_HF_EXTENSION_DIR = "/app/.duckdb_extensions"


def _hf_extension_directory() -> str:
    """Return a writable extension cache, preferring the image's prebuilt one."""
    try:
        if os.path.isdir(_HF_EXTENSION_DIR) and os.access(_HF_EXTENSION_DIR, os.W_OK):
            return _HF_EXTENSION_DIR
    except Exception:  # noqa: BLE001 - fall back to /tmp on any stat error
        pass
    return "/tmp"


def _hf_connection(duckdb_mod: Any):
    """Return the process-wide DuckDB connection, capped for a 512 MB box.

    The memory limit and single thread are set right after ``connect()`` and
    ``httpfs`` is loaded once per process instead of on every partition query.
    """
    global _HF_CONN, _HF_HTTPFS_LOADED, _HF_SECRET_TOKEN
    with _HF_CONNECTION_LOCK:
        if _HF_CONN is None:
            con = duckdb_mod.connect()
            try:
                con.execute("SET home_directory='/tmp'")
                con.execute("SET temp_directory='/tmp'")
                con.execute(f"SET extension_directory='{_hf_extension_directory()}'")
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

        con = _HF_CONN
        if not _HF_HTTPFS_LOADED:
            con.execute("INSTALL httpfs; LOAD httpfs;")
            _HF_HTTPFS_LOADED = True

        token = os.environ.get("HF_TOKEN") or os.environ.get("HUGGING_FACE_HUB_TOKEN")
        if token and token != _HF_SECRET_TOKEN:
            try:
                con.execute("CREATE SECRET hf_applyallai (TYPE huggingface, TOKEN ?)", [token])
            except Exception:  # noqa: BLE001 - secret may already exist
                pass
            _HF_SECRET_TOKEN = token
        return con


def _hf_execute(duckdb_mod: Any, sql: str, params: Any) -> tuple[list[str], list[tuple]]:
    """Run one query on the shared connection, serialized across threads."""
    with _HF_QUERY_LOCK:
        con = _hf_connection(duckdb_mod)
        try:
            result = con.execute(sql, params)
            columns = [desc[0] for desc in result.description]
            rows = result.fetchall()
        except Exception:
            # A broken connection/extension must not poison every later search.
            _reset_hf_connection()
            raise
    return columns, rows


_HF_PATH_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-."


def _hf_partition_path(country: Any, category: Any) -> str:
    """Validate one partition name and return its index parquet URL."""
    for value, name in ((country, "country"), (category, "category")):
        if not isinstance(value, str) or not value:
            raise ValueError(f"invalid {name}: {value!r}")
        if any(ch not in _HF_PATH_CHARS for ch in value):
            raise ValueError(f"invalid {name}: {value!r}")
    return f"hf://datasets/Ferax12/applyallai-jobs/{country}/{category}/index.parquet"


def search_hf_partitions(partitions, query=None, last_posted_at=None, limit=50, remote_only=False):
    """Search several HF Parquet partitions with one DuckDB query.

    A single ``read_parquet([...], union_by_name=true)`` over the capped
    partition list replaces the per-partition loop, and only
    :data:`HF_INDEX_COLUMNS` are projected.  Uses keyset pagination
    (``posted_at < $last_posted_at``) instead of OFFSET and filters out
    expired postings.
    """
    os.environ["HOME"] = "/tmp"

    capped = list(partitions or [])[:HF_MAX_PARTITION_SCANS]
    if not capped:
        return []

    duckdb_mod = _hf_duckdb()
    paths = [_hf_partition_path(country, category) for country, category in capped]

    conditions = [
        "(closing_date >= CURRENT_DATE OR (closing_date IS NULL AND posted_at >= CURRENT_DATE - INTERVAL '30 days'))"
    ]
    params = {"limit": int(limit) if limit is not None else 50}
    if remote_only:
        conditions.append("remote = true")
    if last_posted_at is not None:
        conditions.append("posted_at < $last_posted_at")
        params["last_posted_at"] = last_posted_at
    tokens = _role_tokens([], [], query) if isinstance(query, str) else list(query or [])
    if tokens:
        or_clauses = []
        for idx, tok in enumerate(tokens[:6]):
            pname = f"tok_{idx}"
            params[pname] = tok
            or_clauses.append(
                f"(title ILIKE '%' || ${pname} || '%' OR company ILIKE '%' || ${pname} || '%')"
            )
        conditions.append("(" + " OR ".join(or_clauses) + ")")

    where_sql = " AND ".join(conditions)
    projection = ", ".join(HF_INDEX_COLUMNS)
    path_sql = ", ".join(f"'{path}'" for path in paths)
    sql = (
        f"SELECT {projection} FROM read_parquet([{path_sql}], union_by_name=true) "
        f"WHERE {where_sql} "
        f"ORDER BY posted_at DESC LIMIT $limit"
    )
    columns, rows = _hf_execute(duckdb_mod, sql, params)
    return [dict(zip(columns, row)) for row in rows]


def search_hf_jobs(country, category, query=None, last_posted_at=None, limit=50):
    """Search one country/category partition of the HF Parquet job index."""
    return search_hf_partitions(
        [(country, category)], query=query, last_posted_at=last_posted_at, limit=limit
    )


def get_hf_job_description(country, category, job_id):
    """Return the full description row for one job from descriptions.parquet."""
    import os

    os.environ["HOME"] = "/tmp"

    duckdb_mod = _hf_duckdb()

    for value, name in ((country, "country"), (category, "category")):
        if not isinstance(value, str) or not value:
            raise ValueError(f"invalid {name}: {value!r}")
        if any(ch not in "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-." for ch in value):
            raise ValueError(f"invalid {name}: {value!r}")

    path = f"hf://datasets/Ferax12/applyallai-jobs/{country}/{category}/descriptions.parquet"
    sql = f"SELECT job_id, description_text FROM read_parquet('{path}') WHERE job_id = $job_id"
    _columns, rows = _hf_execute(duckdb_mod, sql, {"job_id": str(job_id)})
    if not rows:
        return None
    row = rows[0]
    return {"job_id": row[0], "description_text": row[1], "description": row[1]}
