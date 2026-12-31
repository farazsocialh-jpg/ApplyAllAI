#!/usr/bin/env python3
"""Sync active job records into a partitioned Hugging Face dataset."""

import argparse
import gc
import gzip
import hashlib
import json
import math
import multiprocessing
import os
import resource
import signal
import sys
import shutil
import tempfile
import threading
import time
from concurrent.futures import (
    FIRST_COMPLETED,
    ProcessPoolExecutor,
    ThreadPoolExecutor,
    as_completed,
    wait,
)
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit

import duckdb
from bs4 import BeautifulSoup
from huggingface_hub import HfApi

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import jd_cleaner  # noqa: E402
import jd_parser  # noqa: E402

try:
    import html_text  # noqa: E402
except Exception:  # pragma: no cover
    html_text = None

REPO_ID = "Ferax12/applyallai-jobs"

_STOP_REQUESTED = False
_HANDLING_SIGTERM = False
_CURRENT_STAGE = "startup"
_ACTIVE_JD_CACHE = None
_JD_CACHE_PATH = None
PROGRESS_EVERY = 5000
CACHE_SAVE_EVERY = 50000
CACHE_SAVE_SECONDS = 60
PREFETCH_WORKERS = 4
PREFETCH_WINDOW = 32
DUCKDB_MEMORY_LIMIT = os.environ.get("SYNC_DUCKDB_MEMORY_LIMIT", "4GB")
DUCKDB_THREADS = int(os.environ.get("SYNC_DUCKDB_THREADS", "2"))
PARALLEL_MIN_ROWS = 5000
PARALLEL_CHUNK_SIZE = 1000


def _utc_stamp():
    return datetime.now(timezone.utc).strftime("%H:%M:%S")


def _log(message):
    print(f"[{_utc_stamp()}] {message}", flush=True)


def _rss_mb():
    """Current resident memory of this process in MB (not the peak)."""
    try:
        with open("/proc/self/status", encoding="utf-8") as fh:
            for line in fh:
                if line.startswith("VmRSS:"):
                    return int(line.split()[1]) / 1024.0
    except Exception:
        pass
    try:
        rss = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
        return rss / (1024 * 1024) if sys.platform == "darwin" else rss / 1024.0
    except Exception:
        return -1.0


def _peak_rss_mb():
    try:
        rss = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
        return rss / (1024 * 1024) if sys.platform == "darwin" else rss / 1024.0
    except Exception:
        return -1.0


def _trim_heap():
    """Collect garbage and return freed heap pages to the OS."""
    gc.collect()
    try:
        import ctypes
        ctypes.CDLL("libc.so.6").malloc_trim(0)
    except Exception:
        pass


def _check_stop(stage):
    if _STOP_REQUESTED:
        _log(f"SIGTERM: stopped during {stage}; exiting cleanly")
        raise SystemExit(0)


def _save_cache_for_sigterm():
    try:
        cache = _ACTIVE_JD_CACHE
        if cache is None:
            cache = jd_parser.load_cache(_JD_CACHE_PATH, compact=True)
            jd_parser.save_cache(_JD_CACHE_PATH, cache)
            close = getattr(cache, "close", None)
            if close is not None:
                close()
        else:
            jd_parser.save_cache(_JD_CACHE_PATH, cache)
        _log(f"SIGTERM: saved JD cache to {_JD_CACHE_PATH or 'memory-only (no path)'}")
    except Exception as exc:
        _log(f"SIGTERM: failed to save JD cache: {exc}")


def _handle_sigterm(signum, frame):
    global _STOP_REQUESTED, _HANDLING_SIGTERM
    if _HANDLING_SIGTERM:
        os._exit(0)
    _HANDLING_SIGTERM = True
    _STOP_REQUESTED = True
    _log(f"Received SIGTERM during {_CURRENT_STAGE}")
    _save_cache_for_sigterm()
    raise SystemExit(0)

BASE_INDEX_COLS = [
    "job_id", "title", "company", "country", "category", "location",
    "remote", "salary_min", "salary_max", "posted_at", "closing_date",
    "apply_url",
]

PROVENANCE_COLS = [
    "source_id", "source_name", "source_url", "source_job_id",
    "first_seen_at", "last_seen_at", "ingested_at", "country_code",
    "career_family", "content_hash", "deduplication_key",
]

JD_INDEX_COLS = [
    "parse_status", "parse_confidence", "min_years_exp", "work_mode",
    "visa_sponsorship", "required_skills_json", "preferred_skills_json",
    "domain_tags_json", "freshness_days",
]

JD_DESC_COLS = [
    "sections_json", "requirements_detail_json", "is_truncated", "description_hash",
]

ELIGIBILITY_COLS = [
    "eligibility", "eligibility_evidence", "eligibility_blockers",
]


def load_country_to_region():
    try:
        cfg = json.loads((ROOT / "data" / "regions.json").read_text(encoding="utf-8"))
    except Exception:
        return {}
    mapping = {}
    for rname, rcfg in (cfg.get("regions") or {}).items():
        for cc in (rcfg or {}).get("countries") or []:
            mapping[str(cc).upper()] = rname
    return mapping


COUNTRY_TO_REGION = load_country_to_region()


def load_records(path):
    path = Path(path)
    records = []
    if path.suffix.lower() == ".jsonl":
        with path.open(encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if line:
                    records.append(json.loads(line))
    elif path.suffix.lower() == ".json":
        data = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(data, dict):
            data = data.get("jobs", data.get("records", []))
        records = data
    elif path.suffix.lower() == ".csv":
        import csv
        with path.open(newline="", encoding="utf-8") as f:
            records = [r for r in csv.DictReader(f)]
    elif path.suffix.lower() == ".parquet":
        con = duckdb.connect()
        rows = con.execute("SELECT * FROM read_parquet(?)", [str(path)]).fetchall()
        cols = [d[0] for d in con.description]
        records = [dict(zip(cols, r)) for r in rows]
    return records


def write_jsonl(records, path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as f:
        for r in records:
            f.write(json.dumps(r, default=str, ensure_ascii=False) + "\n")


def strip_html(text):
    if not text:
        return ""
    if html_text is not None:
        try:
            return html_text.html_to_markdown(text)
        except Exception:
            pass
    return BeautifulSoup(str(text), "html.parser").get_text(" ", strip=True)


def write_sync_manifest(manifest_rows, source_manifests, partitions_count, out_root=None):
    country_counts = {}
    category_counts = {}
    source_counts = {}
    family_counts = {}
    for _row in manifest_rows:
        _cc = str(_row[1]) if len(_row) > 1 else "unknown"
        _cat = str(_row[2]) if len(_row) > 2 else "unknown"
        _src = str(_row[4]) if len(_row) > 4 and _row[4] else "unknown"
        _fam = str(_row[5]) if len(_row) > 5 and _row[5] else "unknown"
        country_counts[_cc] = country_counts.get(_cc, 0) + 1
        category_counts[_cat] = category_counts.get(_cat, 0) + 1
        source_counts[_src] = source_counts.get(_src, 0) + 1
        family_counts[_fam] = family_counts.get(_fam, 0) + 1

    executions = []
    for sm in source_manifests:
        executions.extend(sm.get("executions") or [])
    source_health = {}
    for ex in executions:
        sid = str(ex.get("source_id") or "unknown")
        entry = source_health.setdefault(
            sid,
            {
                "attempts": 0, "successes": 0, "failures": 0,
                "blocked_external": 0, "last_attempt_at": None,
                "last_success_at": None, "last_error": None,
                "records_discovered": 0, "records_accepted": 0,
                "records_rejected": 0, "duplicates": 0, "statuses": {},
            },
        )
        entry["attempts"] += 1
        status = str(ex.get("status") or "")
        entry["statuses"][status] = entry["statuses"].get(status, 0) + 1
        if status in ("SUCCESS", "SUCCESS_WITH_WARNINGS"):
            entry["successes"] += 1
        elif status == "FAILED":
            entry["failures"] += 1
        elif status == "BLOCKED_EXTERNAL":
            entry["blocked_external"] += 1
        if ex.get("finished_at") and (
            entry["last_attempt_at"] is None or ex["finished_at"] > entry["last_attempt_at"]
        ):
            entry["last_attempt_at"] = ex["finished_at"]
        if ex.get("last_success_at") and (
            entry["last_success_at"] is None or ex["last_success_at"] > entry["last_success_at"]
        ):
            entry["last_success_at"] = ex["last_success_at"]
        if ex.get("error_message"):
            entry["last_error"] = ex.get("error_message")
        for fld in ("records_discovered", "records_accepted", "records_rejected", "duplicates"):
            entry[fld] += int(ex.get(fld) or 0)

    manifest_json = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "dataset": REPO_ID,
        "total_active_jobs": len(manifest_rows),
        "total_published_records": len(manifest_rows),
        "country_counts": country_counts,
        "category_counts": category_counts,
        "source_counts": source_counts,
        "career_family_counts": family_counts,
        "source_health": source_health,
        "sources_attempted": sum(v["attempts"] for v in source_health.values()),
        "sources_succeeded": sum(v["successes"] for v in source_health.values()),
        "sources_failed": sum(v["failures"] for v in source_health.values()),
        "sources_blocked": sum(v["blocked_external"] for v in source_health.values()),
        "source_executions": len(executions),
        "partitions": partitions_count,
        "schema_version": "1.1",
    }
    text = json.dumps(manifest_json, ensure_ascii=False, indent=2)
    if out_root is not None:
        (Path(out_root) / "manifest.json").write_text(text, encoding="utf-8")
    (Path.cwd() / "sync_manifest.json").write_text(text, encoding="utf-8")
    return manifest_json


def generate_stub_records():
    return [
        {
            "job_id": "1",
            "title": "Backend Engineer",
            "company": "Acme Corp",
            "country": "US",
            "category": "engineering",
            "location": "Remote",
            "remote": True,
            "salary_min": 120000,
            "salary_max": 160000,
            "posted_at": "2026-11-01",
            "closing_date": "2026-12-31",
            "apply_url": "https://example.com/jobs/1",
            "description_text": "<p>Build APIs.</p>",
        },
        {
            "job_id": "2",
            "title": "Data Analyst",
            "company": "Globex",
            "country": "US",
            "category": "data",
            "location": "New York",
            "remote": False,
            "salary_min": 90000,
            "salary_max": 110000,
            "posted_at": "2026-10-15",
            "closing_date": None,
            "apply_url": "https://example.com/jobs/2",
            "description_text": "<div>Analyze data.</div>",
        },
    ]


SHARD_PAGE_SIZE = 400
SHARD_MAX_PAGES = 10
SHARD_DESCRIPTION_MAX_CHARS = 50_000

# Anything above 1M (IDR/VND/COP/KRW/JPY/PKR/INR totals, bad scrapes or
# quarterly multiples) is dropped: the published index has no currency
# column, so unconverted values cannot be ranked against USD salaries.
SALARY_MAX_REASONABLE = 1_000_000.0


def sanitize_salary_bounds(salary_min, salary_max, currency=None):
    """Null out impossible or unconverted salary values and order the pair."""
    def _valid(value):
        try:
            number = float(value)
        except (TypeError, ValueError):
            return None
        if not math.isfinite(number) or number <= 0 or number > SALARY_MAX_REASONABLE:
            return None
        return number

    low = _valid(salary_min)
    high = _valid(salary_max)
    if low is not None and high is not None and low > high:
        low, high = high, low
    return low, high


def _normalize_url(value):
    text = str(value or "").strip().lower()
    if not text:
        return ""
    if "://" not in text:
        text = "https://" + text
    try:
        parts = urlsplit(text)
        host = (parts.hostname or "").removeprefix("www.")
        path = parts.path.rstrip("/")
        return urlunsplit(("https", host, path, parts.query, ""))
    except Exception:
        return text.rstrip("/")


def _dedup_key(record):
    jid = str(record.get("job_id") or "").strip()
    if jid:
        return "id:" + jid
    url = _normalize_url(
        record.get("apply_url") or record.get("job_url")
        or record.get("url") or record.get("source_url")
    )
    if url:
        return "url:" + url
    content_hash = str(record.get("content_hash") or "").strip()
    if content_hash:
        return "hash:" + content_hash
    return None


def _record_richness(record):
    desc = str(record.get("description_text") or record.get("description") or "")
    url = str(
        record.get("apply_url") or record.get("job_url")
        or record.get("url") or record.get("source_url") or ""
    )
    return (len(desc), 1 if url else 0)


def deduplicate_records(records):
    """Keep one record per job_id, normalized URL, or content hash."""
    deduped = []
    seen = {}
    for record in records:
        key = _dedup_key(record)
        if key is None:
            deduped.append(record)
            continue
        idx = seen.get(key)
        if idx is None:
            seen[key] = len(deduped)
            deduped.append(record)
        elif _record_richness(record) > _record_richness(deduped[idx]):
            deduped[idx] = record
    return deduped


def _json_array_value(value):
    if isinstance(value, list):
        return value
    if value is None or value == "":
        return []
    text = str(value).strip()
    if not text:
        return []
    if text.startswith("["):
        try:
            parsed = json.loads(text)
            return parsed if isinstance(parsed, list) else []
        except Exception:
            return []
    return [s.strip() for s in text.split(",") if s.strip()]


def _json_array_text(value):
    return json.dumps(
        _json_array_value(value), ensure_ascii=False, separators=(",", ":"), default=str
    )


def _enrich_record(record, taxonomy, fetch_sources, classify_remote, fallback_re):
    r = dict(record)
    r["eligibility"] = str(r.get("eligibility") or "UNCLEAR").strip() or "UNCLEAR"
    r["eligibility_evidence"] = _json_array_text(r.get("eligibility_evidence"))
    blockers = _json_array_value(r.get("eligibility_blockers"))
    r["eligibility_blockers"] = json.dumps(
        [str(b) for b in blockers if b is not None],
        ensure_ascii=False,
        separators=(",", ":"),
    )
    import career_taxonomy

    career_taxonomy.classify_record(r, taxonomy)

    raw_desc = r.get("description_text") or r.get("description") or ""
    cleaned = jd_cleaner.clean_description(raw_desc)
    r["description_text"] = cleaned["text"]
    # sections_json is large; jd_parser rebuilds it from description_text.
    r.pop("sections_json", None)
    r["description_hash"] = cleaned["description_hash"]
    r["is_truncated"] = cleaned["is_truncated"]
    # description_text is the canonical field now. Drop the raw duplicate.
    r.pop("description", None)
    del raw_desc
    r["source_name"] = jd_cleaner.derive_source_name(
        r.get("apply_url") or r.get("job_url") or r.get("url") or r.get("source_url"),
        r.get("source_name") or r.get("source"),
    )

    if not r.get("job_id"):
        base = (r.get("apply_url") or "") + "|" + (r.get("title") or "")
        r["job_id"] = hashlib.md5(base.encode()).hexdigest()
    original_country = r.get("country")
    if not original_country and fetch_sources is not None:
        try:
            inferred = fetch_sources.infer_country_from_location(r.get("location"))
        except Exception:
            inferred = None
        if inferred:
            r["country"] = inferred

    worldwide = False
    remote_scope = "UNCLEAR"
    try:
        elig = classify_remote(
            r.get("description_text") or r.get("description"),
            r.get("work_mode") or ("remote" if r.get("remote") else None),
        )
        worldwide = bool(getattr(elig, "worldwide", False))
        if elig.arrangement.value in ("fully_remote", "flexible") and worldwide:
            remote_scope = "WORLDWIDE"
        elif elig.arrangement.value in ("fully_remote", "flexible"):
            remote_scope = "COUNTRY" if getattr(elig, "allowed_countries", None) else "UNCLEAR"
        else:
            remote_scope = "ONSITE"
    except Exception:
        _txt = (r.get("description_text") or r.get("description") or "").lower()
        worldwide = bool(fallback_re.search(_txt))
        remote_scope = "WORLDWIDE" if worldwide else "UNCLEAR"
    r["remote_scope"] = remote_scope

    if not original_country and not r.get("country"):
        r["country"] = "GLOBAL_REMOTE" if (r.get("remote") and worldwide) else "UNKNOWN"
    return r


def _enrich_chunk(chunk):
    import career_taxonomy
    import re as _re
    from remote_eligibility import classify_remote
    try:
        import fetch_sources
    except Exception:
        fetch_sources = None

    taxonomy = career_taxonomy.load_taxonomy()
    fallback_re = _re.compile(
        r"worldwide|work from anywhere|anywhere in the world|global remote|"
        r"remote anywhere|location independent"
    )
    return [
        _enrich_record(r, taxonomy, fetch_sources, classify_remote, fallback_re)
        for r in chunk
    ]


def _shard_filename(category: str, page: int) -> str:
    suffix = "" if page == 0 else f"_p{page}"
    return f"{category}{suffix}.json.gz"


def _json_list(value):
    if isinstance(value, list):
        return value
    if value is None or value == "":
        return []
    text = str(value).strip()
    if not text:
        return []
    if text.startswith("["):
        try:
            parsed = json.loads(text)
            return [str(x) for x in parsed] if isinstance(parsed, list) else []
        except Exception:
            return []
    return [s.strip() for s in text.split(",") if s.strip()]


def _build_listings(rows) -> list:
    cols = [
        "id", "title", "company", "country", "category", "location_text",
        "remote", "salary_min", "salary_max", "posted_at", "closing_at",
        "job_url", "description", "region", "skills_tags", "remote_scope",
        "source_name", "parse_status", "parse_confidence", "min_years_exp",
        "work_mode", "visa_sponsorship", "required_skills_json",
        "preferred_skills_json", "domain_tags_json", "freshness_days",
        "is_truncated", "eligibility", "eligibility_evidence", "eligibility_blockers",
    ]
    listings = []
    for row in rows:
        item = dict(zip(cols, row))
        item["source"] = "huggingface"
        salary_min, salary_max = sanitize_salary_bounds(item.get("salary_min"), item.get("salary_max"))
        item["salary_min"] = salary_min
        item["salary_max"] = salary_max
        remote_flag = bool(item.pop("remote", False))
        raw_mode = str(item.get("work_mode") or "").strip().lower().replace("_", "").replace("-", "")
        item["work_mode"] = (
            raw_mode if raw_mode in {"remote", "hybrid", "onsite"}
            else ("remote" if remote_flag else "unknown")
        )
        item.setdefault("employment_type", "full-time")
        item["eligibility"] = str(item.get("eligibility") or "UNCLEAR").strip() or "UNCLEAR"
        item["eligibility_evidence"] = _json_array_value(item.get("eligibility_evidence"))
        item["eligibility_blockers"] = [
            str(b) for b in _json_array_value(item.get("eligibility_blockers")) if b is not None
        ]
        skills = [s for s in str(item.pop("skills_tags", "") or "").split(",") if s]
        item["skills"] = skills
        item.setdefault("salary_currency", None)
        item.setdefault("remote_scope", "UNCLEAR")
        if not item.get("remote_scope"):
            item["remote_scope"] = "UNCLEAR"
        source_name = str(item.get("source_name") or "").strip()
        if (
            not source_name
            or "huggingface" in source_name.lower()
            or source_name.lower() in {"hf_catalog", "stapply"}
        ):
            source_name = jd_cleaner.derive_source_name(item.get("job_url"))
        item["source_name"] = source_name
        item["parse_status"] = str(item.get("parse_status") or "unparsed")
        try:
            item["parse_confidence"] = float(item.get("parse_confidence") or 0.0)
        except Exception:
            item["parse_confidence"] = 0.0
        try:
            item["min_years_exp"] = int(item["min_years_exp"]) if item.get("min_years_exp") is not None else None
        except Exception:
            item["min_years_exp"] = None
        item["visa_sponsorship"] = str(item.get("visa_sponsorship") or "unknown")
        item["required_skills_json"] = _json_list(item.get("required_skills_json"))
        item["preferred_skills_json"] = _json_list(item.get("preferred_skills_json"))
        item["domain_tags_json"] = _json_list(item.get("domain_tags_json"))
        try:
            item["freshness_days"] = int(item.get("freshness_days") or 0)
        except Exception:
            item["freshness_days"] = 0
        item["is_truncated"] = bool(item.get("is_truncated"))
        listings.append(item)
    return listings


def write_edge_shard(
    con,
    *,
    country: str,
    category: str,
    out_root: Path,
    where_sql: str,
    params: list,
    max_rows: int = SHARD_PAGE_SIZE,
    max_pages: int = SHARD_MAX_PAGES,
    namespaces: list = None,
) -> Path:
    """Write paginated gzipped JSON shards for instant Android CDN hydration.

    Page 0 keeps the legacy path (``shards/<cc>/<cat>.json.gz``) so older
    clients continue to work, and is duplicated under the newer
    ``shards/countries/<cc>/<cat>.json.gz`` layout. Later pages use the
    ``<cat>_p<N>.json.gz`` suffix that the Android client already requests.
    """
    if namespaces is None:
        # Legacy country layout (Android <= 0.3) plus the newer countries/ tree.
        namespaces = [str(country), f"countries/{country}"]

    total = con.execute(
        f"SELECT COUNT(*) FROM active_with_desc WHERE {where_sql}",
        params,
    ).fetchone()[0]
    page_count = min(max_pages, (total + max_rows - 1) // max_rows) if total else 1

    try:
        shard_names = {d[0] for d in con.execute("SELECT * FROM active_with_desc LIMIT 0").description}
    except Exception:
        shard_names = set()

    def field_expr(name, default_sql, cast="VARCHAR", coalesce_sql=None):
        if name not in shard_names:
            return f"{default_sql} AS {name}"
        expr = f"CAST({name} AS {cast})"
        if coalesce_sql is not None:
            expr = f"COALESCE({expr}, {coalesce_sql})"
        return f"{expr} AS {name}"

    jd_shard_select = ", ".join([
        field_expr("source_name", "'Direct employer'", coalesce_sql="'Direct employer'"),
        field_expr("parse_status", "'unparsed'", coalesce_sql="'unparsed'"),
        field_expr("parse_confidence", "0.0", cast="DOUBLE", coalesce_sql="0.0"),
        field_expr("min_years_exp", "NULL", cast="INTEGER"),
        field_expr("work_mode", "'unknown'", coalesce_sql="'unknown'"),
        field_expr("visa_sponsorship", "'unknown'", coalesce_sql="'unknown'"),
        field_expr("required_skills_json", "'[]'", coalesce_sql="'[]'"),
        field_expr("preferred_skills_json", "'[]'", coalesce_sql="'[]'"),
        field_expr("domain_tags_json", "'[]'", coalesce_sql="'[]'"),
        field_expr("freshness_days", "0", cast="INTEGER", coalesce_sql="0"),
        field_expr("is_truncated", "FALSE", cast="BOOLEAN", coalesce_sql="FALSE"),
        field_expr("eligibility", "'UNCLEAR'", coalesce_sql="'UNCLEAR'"),
        field_expr("eligibility_evidence", "'[]'", coalesce_sql="'[]'"),
        field_expr("eligibility_blockers", "'[]'", coalesce_sql="'[]'"),
    ])

    primary = None
    for page in range(page_count):
        rows = con.execute(
            f"""
            SELECT job_id, title, company, country, category, location, remote,
                   salary_min, salary_max, CAST(posted_at AS VARCHAR) AS posted_at,
                   CAST(closing_date AS VARCHAR) AS closing_date, apply_url,
                   LEFT(COALESCE(description_text, ''), {SHARD_DESCRIPTION_MAX_CHARS}) AS description,
                   COALESCE(region, '') AS region,
                   COALESCE(skills_tags, '') AS skills_tags,
                   COALESCE(remote_scope, 'UNCLEAR') AS remote_scope,
                   {jd_shard_select}
            FROM active_with_desc
            WHERE {where_sql}
            ORDER BY posted_at DESC NULLS LAST, job_id ASC
            LIMIT ? OFFSET ?
            """,
            [*params, max_rows, page * max_rows],
        ).fetchall()
        listings = _build_listings(rows)

        for namespace in namespaces:
            shard_dir = out_root / "shards" / namespace
            shard_dir.mkdir(parents=True, exist_ok=True)
            shard_path = shard_dir / _shard_filename(category, page)
            with gzip.open(shard_path, "wt", encoding="utf-8") as gz:
                json.dump(
                    {
                        "listings": listings,
                        "total": total,
                        "page_size": max_rows,
                        "page": page,
                    },
                    gz,
                    separators=(",", ":"),
                    ensure_ascii=False,
                )
            if primary is None:
                primary = shard_path

    return primary


def _is_parsed_current(parse_status, required_skills_json, parser_version=None):
    """True when a published row is already parsed with the current parser."""
    status = str(parse_status or "").strip().lower()
    if status not in ("parsed", "partial"):
        return False
    skills = required_skills_json
    if isinstance(skills, str):
        raw = skills.strip()
        if not raw or raw in ("[]", "null", "None"):
            return False
        try:
            skills = json.loads(raw)
        except Exception:
            # A corrupt skills string must be parsed again, not trusted.
            return False
    if not isinstance(skills, list) or not skills:
        return False
    current_version = getattr(jd_parser, "PARSER_VERSION", None)
    if current_version is not None:
        # A missing version stamp is stale when a current version exists.
        if not str(parser_version or "").strip():
            return False
        if str(parser_version).strip() != str(current_version).strip():
            return False
    return True


def _published_completeness(con, token):
    """Return {job_id: (has_apply_url, has_description, is_parsed_current)}.

    ``is_parsed_current`` is true only when the published row is already parsed
    (or partially parsed with skills) using the current parser version.
    """
    from huggingface_hub import snapshot_download
    local = snapshot_download(
        repo_id=REPO_ID, repo_type="dataset", token=token,
        allow_patterns=["*/index.parquet", "*/descriptions.parquet"],
    )
    root = Path(local)
    idx_glob = str(root / "*" / "*" / "index.parquet")
    desc_glob = str(root / "*" / "*" / "descriptions.parquet")
    idx_cols = [d[0] for d in con.execute(
        "SELECT * FROM read_parquet(?, union_by_name=true) LIMIT 0", [idx_glob]
    ).description]
    has_parse_status = "parse_status" in idx_cols
    has_required = "required_skills_json" in idx_cols
    version_col = None
    for candidate in idx_cols:
        normalized = candidate.lower().replace("-", "_")
        if normalized in ("parser_version", "jd_parser_version", "parser_version_id"):
            version_col = candidate
            break
    parse_status_expr = (
        "MAX(COALESCE(CAST(parse_status AS VARCHAR), '')) AS parse_status"
        if has_parse_status else "'' AS parse_status"
    )
    required_expr = (
        "MAX(COALESCE(CAST(required_skills_json AS VARCHAR), '')) AS required_skills_json"
        if has_required else "'' AS required_skills_json"
    )
    version_expr = (
        "MAX(COALESCE(CAST(" + version_col + " AS VARCHAR), '')) AS parser_version"
        if version_col else "'' AS parser_version"
    )
    rows = con.execute(
        """
        WITH idx AS (
            SELECT CAST(job_id AS VARCHAR) AS job_id,
                   MAX(CASE WHEN COALESCE(TRIM(CAST(apply_url AS VARCHAR)), '') <> ''
                            THEN 1 ELSE 0 END) AS has_url,
                   """ + parse_status_expr + """,
                   """ + required_expr + """,
                   """ + version_expr + """
            FROM read_parquet(?, union_by_name=true) GROUP BY 1
        ),
        descs AS (
            SELECT CAST(job_id AS VARCHAR) AS job_id,
                   MAX(CASE WHEN COALESCE(TRIM(CAST(description_text AS VARCHAR)), '') <> ''
                            THEN 1 ELSE 0 END) AS has_desc
            FROM read_parquet(?, union_by_name=true) GROUP BY 1
        )
        SELECT i.job_id, i.has_url, COALESCE(d.has_desc, 0),
               i.parse_status, i.required_skills_json, i.parser_version
        FROM idx i LEFT JOIN descs d USING (job_id)
        """,
        [idx_glob, desc_glob],
    ).fetchall()
    state = {}
    for jid, url, desc, parse_status, required_skills_json, parser_version in rows:
        state[str(jid)] = (
            bool(url),
            bool(desc),
            _is_parsed_current(parse_status, required_skills_json, parser_version),
        )
    return state


def _index_select_columns(con, path):
    """Select INDEX_COLS from an older partition that may lack newer extras."""
    names = [d[0] for d in con.execute(
        "SELECT * FROM read_parquet(?) LIMIT 0", [path]
    ).description]
    parts = []
    for col in BASE_INDEX_COLS:
        if col == "posted_at":
            parts.append("TRY_CAST(posted_at AS DATE) AS posted_at")
        elif col == "closing_date":
            parts.append("TRY_CAST(closing_date AS DATE) AS closing_date")
        elif col in ("salary_min", "salary_max"):
            parts.append(
                f"CASE WHEN isfinite(TRY_CAST({col} AS DOUBLE)) "
                f"AND TRY_CAST({col} AS DOUBLE) > 0 "
                f"AND TRY_CAST({col} AS DOUBLE) <= 1000000 "
                f"THEN TRY_CAST({col} AS DOUBLE) ELSE NULL END AS {col}"
            )
        else:
            parts.append(col)
    parts.append("COALESCE(skills_tags, '') AS skills_tags" if "skills_tags" in names else "'' AS skills_tags")
    parts.append("COALESCE(region, '') AS region" if "region" in names else "'' AS region")
    parts.append("COALESCE(remote_scope, 'UNCLEAR') AS remote_scope" if "remote_scope" in names else "'UNCLEAR' AS remote_scope")
    for col in PROVENANCE_COLS:
        if col in names:
            parts.append(f"COALESCE(CAST({col} AS VARCHAR), '') AS {col}")
        elif col in ("source_id", "career_family"):
            parts.append(f"'unknown' AS {col}")
        else:
            parts.append(f"'' AS {col}")
    if "parse_status" in names:
        parts.append("COALESCE(NULLIF(CAST(parse_status AS VARCHAR), ''), 'unparsed') AS parse_status")
    else:
        parts.append("'unparsed' AS parse_status")
    if "parse_confidence" in names:
        parts.append("COALESCE(TRY_CAST(parse_confidence AS DOUBLE), 0.0) AS parse_confidence")
    else:
        parts.append("CAST(0.0 AS DOUBLE) AS parse_confidence")
    if "min_years_exp" in names:
        parts.append("TRY_CAST(min_years_exp AS INTEGER) AS min_years_exp")
    else:
        parts.append("CAST(NULL AS INTEGER) AS min_years_exp")
    for col, default in (
        ("work_mode", "'unknown'"),
        ("visa_sponsorship", "'unknown'"),
        ("required_skills_json", "'[]'"),
        ("preferred_skills_json", "'[]'"),
        ("domain_tags_json", "'[]'"),
        ("eligibility", "'UNCLEAR'"),
        ("eligibility_evidence", "'[]'"),
        ("eligibility_blockers", "'[]'"),
    ):
        if col in names:
            parts.append(f"COALESCE(NULLIF(CAST({col} AS VARCHAR), ''), {default}) AS {col}")
        else:
            parts.append(f"{default} AS {col}")
    if "freshness_days" in names:
        parts.append("COALESCE(TRY_CAST(freshness_days AS INTEGER), 0) AS freshness_days")
    else:
        parts.append("CAST(0 AS INTEGER) AS freshness_days")
    if "is_truncated" in names:
        parts.append("COALESCE(TRY_CAST(is_truncated AS BOOLEAN), FALSE) AS is_truncated")
    else:
        parts.append("FALSE AS is_truncated")
    return ", ".join(parts)


def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument("--region", default=None)
    parser.add_argument("--chunk", type=int, default=0)
    parser.add_argument("--chunks", type=int, default=1)
    parser.add_argument("--input", nargs="+", default=None)
    parser.add_argument("--input-dir", default=None)
    parser.add_argument("--output-dir", default=None)
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--source-manifest",
        action="append",
        default=None,
        help="Path(s) to fetch stage source_manifest*.json files",
    )
    parser.add_argument("--quarantine", default=None, help="Path to write quarantined (dropped) records JSONL")
    parser.add_argument("--health-json", default=None, help="Path to write ingestion health JSON summary")
    parser.add_argument("--jd-cache", default=None, help="Description-hash cache SQLite file for the JD parser")
    parser.add_argument("--skip-jd-parse", action="store_true", help="Skip the 3-engine JD parser (debug only)")
    parser.add_argument("--no-optional-jd-engines", action="store_true", help="Disable optional GLiNER/ojd_daps engines")
    args = parser.parse_args(argv)
    try:
        signal.signal(signal.SIGTERM, _handle_sigterm)
    except Exception:
        pass

    source_manifests: list[dict] = []
    if args.input or args.input_dir:
        files = []
        if args.input:
            for p in args.input:
                files.append(Path(p))
        if args.input_dir:
            d = Path(args.input_dir)
            files.extend(sorted(d.glob("*.jsonl")))
            for mp in sorted(d.glob("source_manifest*.json")):
                try:
                    source_manifests.append(json.loads(mp.read_text(encoding="utf-8")))
                except Exception:
                    pass
        for mp in args.source_manifest or []:
            try:
                source_manifests.append(json.loads(Path(mp).read_text(encoding="utf-8")))
            except Exception:
                pass
        records = []
        for f in files:
            records.extend(load_records(f))
    elif args.region:
        import fetch_sources
        records = fetch_sources.fetch_region(args.region, chunk=args.chunk, chunks=args.chunks)
    else:
        records = generate_stub_records()

    if not records:
        print("No records to sync.", flush=True)
        write_sync_manifest([], source_manifests, 0, None)
        return

    # Delta sync: skip jobs that the published _manifest.parquet already holds,
    # so unchanged rows never reach HTML stripping or classification.
    if not args.dry_run and os.environ.get("HF_TOKEN"):
        try:
            from huggingface_hub import hf_hub_download
            manifest_path = hf_hub_download(
                repo_id=REPO_ID, filename="_manifest.parquet",
                repo_type="dataset", token=os.environ.get("HF_TOKEN"),
            )
            con_delta = duckdb.connect()
            mcols = [d[0] for d in con_delta.execute(
                "SELECT * FROM read_parquet(?) LIMIT 0", [manifest_path]
            ).description]
            version_col = None
            for candidate in mcols:
                normalized = candidate.lower().replace("-", "_")
                if normalized in ("parser_version", "jd_parser_version", "parser_version_id"):
                    version_col = candidate
                    break
            # Published completeness state: {job_id: (has_apply_url, has_description,
            # is_parsed_current)}. New manifests carry parse fields; old ones fall
            # back to the published dataset.
            if (
                "has_apply_url" in mcols
                and "has_description" in mcols
                and ("parse_status" in mcols or "required_skills_json" in mcols)
            ):
                select_cols = ["job_id", "has_apply_url", "has_description"]
                if "parse_status" in mcols:
                    select_cols.append("parse_status")
                if "required_skills_json" in mcols:
                    select_cols.append("required_skills_json")
                if version_col is not None:
                    select_cols.append(version_col)
                state_rows = con_delta.execute(
                    "SELECT " + ", ".join(select_cols) + " FROM read_parquet(?)",
                    [manifest_path],
                ).fetchall()
                published_state = {}
                for row in state_rows:
                    data = dict(zip(select_cols, row))
                    published_state[str(data["job_id"])] = (
                        bool(data["has_apply_url"]),
                        bool(data["has_description"]),
                        _is_parsed_current(
                            data.get("parse_status"),
                            data.get("required_skills_json"),
                            data.get(version_col) if version_col else None,
                        ),
                    )
            elif "has_apply_url" in mcols and "has_description" in mcols:
                # Legacy manifest without parse fields: keep completeness only,
                # but read the published dataset for parse state when possible.
                try:
                    published_state = _published_completeness(
                        con_delta, os.environ.get("HF_TOKEN")
                    )
                except Exception:
                    state_rows = con_delta.execute(
                        "SELECT job_id, has_apply_url, has_description FROM read_parquet(?)",
                        [manifest_path],
                    ).fetchall()
                    published_state = {
                        str(jid): (bool(url), bool(desc), False)
                        for jid, url, desc in state_rows
                    }
            else:
                # Legacy manifest: read the published dataset to learn which
                # rows are missing apply_url / description and backfill them.
                print(
                    "Manifest has no completeness flags; reading published dataset state",
                    flush=True,
                )
                published_state = _published_completeness(
                    con_delta, os.environ.get("HF_TOKEN")
                )

            before = len(records)
            kept = []
            queued_reparse = 0
            skipped_current = 0
            for r in records:
                jid = str(r.get("job_id"))
                if jid not in published_state:
                    kept.append(r)
                    continue
                has_url, has_desc, is_current = published_state[jid]
                # Already complete and parsed with the current parser: skip.
                if has_url and has_desc and is_current:
                    skipped_current += 1
                    continue
                url = str(
                    r.get("apply_url") or r.get("job_url") or r.get("url")
                    or r.get("source_url") or ""
                ).strip()
                desc = str(
                    r.get("description_text") or r.get("description") or ""
                ).strip()
                # Re-process when the fetched record can fill a gap, or when the
                # published row is stale/unparsed and needs re-parsing.
                if (not has_url and url) or (not has_desc and desc) or not is_current:
                    queued_reparse += 1
                    kept.append(r)
            records = kept
            print(
                f"Manifest: skipped {skipped_current} already-published current rows; "
                f"queued {queued_reparse} previously published rows for re-parse",
                flush=True,
            )
            if not records:
                print("No new jobs to sync.", flush=True)
                return
        except Exception:
            pass
        # Drop the delta-filter aliases and the manifest connection. The
        # `kept` list holds every pre-dedup record; keeping it alive would pin
        # several GB after `records` is capped and later freed.
        try:
            con_delta.close()
        except Exception:
            pass
        kept = None
        published_state = None
        state_rows = None
        con_delta = None
        gc.collect()
        _log(f"Delta filter released rss_mb={_rss_mb():.1f}")

    global _CURRENT_STAGE, _ACTIVE_JD_CACHE, _JD_CACHE_PATH
    _JD_CACHE_PATH = args.jd_cache

    _CURRENT_STAGE = "dedup"
    before_dedup = len(records)
    records = deduplicate_records(records)
    _log(f"Dedup: dropped={before_dedup - len(records)} remaining={len(records)}")

    # Cap the backlog so each run stays within runner memory. Older rows wait
    # for the next scheduled run. 0 means no cap.
    try:
        max_new_jobs = int(os.environ.get("SYNC_MAX_NEW_JOBS", "120000"))
    except ValueError:
        max_new_jobs = 120000
    if max_new_jobs > 0 and len(records) > max_new_jobs:
        _CURRENT_STAGE = "backlog cap"

        _gcc_backlog_countries = {"QA", "AE", "SA", "KW", "BH", "OM"}

        def _recency_key(r):
            posted = str(r.get("posted_at") or "")
            fresh = r.get("freshness_days")
            try:
                fresh_val = int(fresh) if fresh is not None else 10**9
            except (TypeError, ValueError):
                fresh_val = 10**9
            # Keep GCC rows ahead of generic global backfill inside the cap.
            gcc_rank = 1 if str(r.get("country") or "").upper() in _gcc_backlog_countries else 0
            return (gcc_rank, posted, -fresh_val)

        records.sort(key=_recency_key, reverse=True)
        deferred = len(records) - max_new_jobs
        del records[max_new_jobs:]
        _log(
            f"Backlog cap: SYNC_MAX_NEW_JOBS={max_new_jobs} "
            f"deferred={deferred} processing={len(records)} newest first"
        )
        # Return the pages of the trimmed records to the OS before JD parse.
        _trim_heap()
        _log(f"Backlog cap released memory rss_mb={_rss_mb():.1f}")

    _log(f"Post-manifest processing: start rows={len(records)}")
    stage_t0 = time.monotonic()
    _CURRENT_STAGE = "classify"
    _log(f"Stage dedup/classify: start rows={len(records)}")
    import classify_jobs
    records = classify_jobs.classify_records(records)
    _log(
        f"Stage dedup/classify: done rows={len(records)} "
        f"elapsed={time.monotonic() - stage_t0:.1f}s rss_mb={_rss_mb():.1f}"
    )
    _check_stop("classify")

    stage_t0 = time.monotonic()
    _CURRENT_STAGE = "salary sanitize"
    _log(f"Stage salary sanitize: start rows={len(records)}")
    for i, r in enumerate(records, 1):
        _check_stop("salary sanitize")
        if r.get("skills_tags") is None:
            r["skills_tags"] = ""
        r["salary_min"], r["salary_max"] = sanitize_salary_bounds(
            r.get("salary_min"), r.get("salary_max"), r.get("salary_currency"),
        )
    _log(f"Stage salary sanitize: done rows={len(records)} elapsed={time.monotonic() - stage_t0:.1f}s")

    # Fused pre-parse pass: career_taxonomy, jd_cleaner and
    # country/remote_scope run together per chunk in worker processes.
    stage_t0 = time.monotonic()
    _CURRENT_STAGE = "pre-parse enrichment"
    workers = min(2, os.cpu_count() or 2)
    total_rows = len(records)
    _log(
        f"Stage career_taxonomy+jd_cleaner+country/remote_scope: start "
        f"rows={total_rows} workers={workers if total_rows >= PARALLEL_MIN_ROWS else 1} "
        f"rss_mb={_rss_mb():.1f}"
    )
    if total_rows < PARALLEL_MIN_ROWS or workers <= 1:
        import career_taxonomy
        import re as _re
        from remote_eligibility import classify_remote
        try:
            import fetch_sources
        except Exception:
            fetch_sources = None
        taxonomy = career_taxonomy.load_taxonomy()
        fallback_re = _re.compile(
            r"worldwide|work from anywhere|anywhere in the world|global remote|"
            r"remote anywhere|location independent"
        )
        for i in range(total_rows):
            _check_stop("pre-parse enrichment")
            records[i] = _enrich_record(
                records[i], taxonomy, fetch_sources, classify_remote, fallback_re
            )
            if (i + 1) % PROGRESS_EVERY == 0:
                _log(
                    f"pre-parse progress: {i + 1}/{total_rows} "
                    f"elapsed={time.monotonic() - stage_t0:.1f}s"
                )
    else:
        # spawn workers do not inherit the parent's record memory via fork().
        chunk_ranges = [
            (i, min(i + PARALLEL_CHUNK_SIZE, total_rows))
            for i in range(0, total_rows, PARALLEL_CHUNK_SIZE)
        ]
        next_idx = 0
        processed = 0
        done = set()
        future = None
        executor = ProcessPoolExecutor(
            max_workers=workers,
            mp_context=multiprocessing.get_context("spawn"),
        )
        try:
            pending = {}
            while next_idx < len(chunk_ranges) or pending:
                while next_idx < len(chunk_ranges) and len(pending) < workers:
                    start, end = chunk_ranges[next_idx]
                    chunk = records[start:end]
                    # Release parent refs to raw dicts while workers run.
                    records[start:end] = [None] * (end - start)
                    future = executor.submit(_enrich_chunk, chunk)
                    del chunk
                    pending[future] = next_idx
                    future = None
                    next_idx += 1
                done, _ = wait(pending, return_when=FIRST_COMPLETED)
                for future in done:
                    idx = pending.pop(future)
                    start, end = chunk_ranges[idx]
                    result_chunk = future.result()
                    records[start:end] = result_chunk
                    processed += len(result_chunk)
                    del result_chunk
                    _log(
                        f"pre-parse progress: {processed}/{total_rows} chunks={idx + 1}/{len(chunk_ranges)} "
                        f"elapsed={time.monotonic() - stage_t0:.1f}s rss_mb={_rss_mb():.1f}"
                    )
                future = None
                done.clear()
                _check_stop("pre-parse enrichment")
        except BaseException:
            executor.shutdown(wait=False, cancel_futures=True)
            raise
        else:
            executor.shutdown(wait=True)
        finally:
            pending.clear()
            done.clear()
            future = None
            executor = None
            del chunk_ranges, pending, done, future, executor
    _log(
        f"Stage career_taxonomy+jd_cleaner+country/remote_scope: done "
        f"rows={len(records)} elapsed={time.monotonic() - stage_t0:.1f}s "
        f"rss_mb={_rss_mb():.1f}"
    )

    # 3-engine JD parsing with a description-hash cache. Runs only on the
    # requirements and preferred sections; writes clean structured fields.
    gc.collect()
    _log(f"Stage jd_parser: cache load start rss_mb={_rss_mb():.1f}")
    cache_t0 = time.monotonic()
    jd_cache = jd_parser.load_cache(args.jd_cache, compact=True, log=_log)
    _log(
        f"Stage jd_parser: cache load done entries={len(jd_cache)} "
        f"elapsed={time.monotonic() - cache_t0:.1f}s rss_mb={_rss_mb():.1f}"
    )
    _ACTIVE_JD_CACHE = jd_cache
    parsed_count = 0
    parse_t0 = time.monotonic()
    jd_engine = None
    try:
        if not args.skip_jd_parse:
            gc.collect()
            _log(
                f"Stage jd_parser: init start rss_mb={_rss_mb():.1f} "
                f"rows={len(records)}"
            )
            _CURRENT_STAGE = "jd_parser init"
            init_t0 = time.monotonic()
            jd_engine = jd_parser.ThreeEngineJDParser(
                use_optional_engines=not args.no_optional_jd_engines,
            )
            _log(
                f"Stage jd_parser: init done elapsed={time.monotonic() - init_t0:.1f}s "
                f"rss_mb={_rss_mb():.1f} engines_run={jd_engine.engines_run}"
            )
            _CURRENT_STAGE = "JD parse"
            today = date.today()
            total = len(records)
            # GCC rows run first so they receive the limited 3-engine neural
            # budget (GLiNER + ojd_daps + esco_matcher) before global backfill.
            gcc_parse_countries = {"QA", "AE", "SA", "KW", "BH", "OM"}
            parse_order = sorted(
                range(len(records)),
                key=lambda idx: (
                    0 if str(records[idx].get("country") or "").upper() in gcc_parse_countries else 1,
                    idx,
                ),
            )
            gcc_first = sum(
                1 for idx in parse_order
                if str(records[idx].get("country") or "").upper() in gcc_parse_countries
            )
            _log(f"JD parse: start rows={total} gcc_priority_rows={gcc_first}")
            last_cache_save = time.monotonic()
            for i, idx in enumerate(parse_order, 1):
                r = records[idx]
                if _STOP_REQUESTED:
                    _log(f"JD parse: SIGTERM stop at {i - 1}/{total}; saving cache")
                    break
                try:
                    parsed = jd_parser.parse_record(
                        r, parser=jd_engine, cache=jd_cache, now=today,
                    )
                    for _heavy in ("sections", "requirements_required", "requirements_preferred"):
                        parsed.pop(_heavy, None)
                    r.update(parsed)
                    parsed_count += 1
                except Exception as exc:
                    print(f"Warning: JD parse failed for {r.get('job_id')}: {exc}", flush=True)
                    r.setdefault("parse_status", "unparsed")
                    r.setdefault("parse_confidence", 0.0)
                    r.setdefault("required_skills_json", "[]")
                    r.setdefault("preferred_skills_json", "[]")
                    r.setdefault("domain_tags_json", "[]")
                    r.setdefault("min_years_exp", None)
                    r.setdefault("work_mode", "unknown")
                    r.setdefault("visa_sponsorship", "unknown")
                    r.setdefault("freshness_days", 0)
                if (
                    i % CACHE_SAVE_EVERY == 0
                    or time.monotonic() - last_cache_save >= CACHE_SAVE_SECONDS
                ):
                    jd_parser.save_cache(args.jd_cache, jd_cache)
                    last_cache_save = time.monotonic()
                    _log(f"JD cache saved: rows={parsed_count}")
                if i % PROGRESS_EVERY == 0:
                    _log(
                        f"JD parse progress: {i}/{total} parsed={parsed_count} "
                        f"elapsed={time.monotonic() - parse_t0:.1f}s "
                        f"neural_jobs_run={jd_engine.neural_jobs_run}/{jd_engine.max_neural_jobs}"
                    )
            print(
                f"JD parser: engines_run={jd_engine.engines_run} "
                f"neural_jobs_run={jd_engine.neural_jobs_run}/{jd_engine.max_neural_jobs} "
                f"spans={jd_engine.engine_span_counts} "
                f"accepted={jd_engine.engine_accepted_counts}",
                flush=True,
            )
    finally:
        jd_parser.save_cache(args.jd_cache, jd_cache)
        _log(f"JD cache saved: rows={parsed_count} elapsed={time.monotonic() - parse_t0:.1f}s")
        # Close the SQLite cache handle before DuckDB/Parquet work so the
        # runner gets this memory back and does not OOM during shard building.
        close = getattr(jd_cache, "close", None)
        if close is not None:
            try:
                close()
            except Exception:
                pass
        else:
            try:
                jd_cache.clear()
            except Exception:
                pass
        _ACTIVE_JD_CACHE = None
        del jd_cache
        # Release the GLiNER model and the ojd worker before DuckDB starts.
        if jd_engine is not None:
            for _eng in getattr(jd_engine, "engines", []):
                try:
                    _close_engine = getattr(_eng, "close", None)
                    if _close_engine is not None:
                        _close_engine()
                except Exception:
                    pass
                try:
                    if getattr(_eng, "model", None) is not None:
                        _eng.model = None
                except Exception:
                    pass
        jd_engine = None
        try:
            del parse_order
        except Exception:
            pass
        try:
            del r
        except Exception:
            pass
        try:
            del parsed
        except Exception:
            pass
        gc.collect()
        _trim_heap()
        _log(
            f"JD cache released rss_mb={_rss_mb():.1f} "
            f"peak_mb={_peak_rss_mb():.1f}"
        )
    if _STOP_REQUESTED:
        _log("SIGTERM: stopped; saved JD cache and exiting without publishing")
        sys.exit(0)

    if args.output_dir:
        out_root = Path(args.output_dir)
    else:
        out_root = Path(tempfile.mkdtemp(prefix="hf_jobs_"))
    out_root.mkdir(parents=True, exist_ok=True)

    # Tell Hugging Face datasets-server to index only index.parquet as the
    # train split. Without this README, the mixed schemas (index.parquet,
    # descriptions.parquet, shards/*.json.gz) make the viewer fail to infer
    # the split.
    (out_root / "README.md").write_text(
        "---\n"
        "configs:\n"
        "  - config_name: default\n"
        "    data_files:\n"
        "      - split: train\n"
        "        path: \"*/*/index.parquet\"\n"
        "---\n"
        "\n"
        "# ApplyAllAI Jobs\n"
        "\n"
        "Partitioned job catalog. Each ``country/category/index.parquet`` file\n"
        "holds the indexed rows consumed by the datasets-server search endpoint.\n",
        encoding="utf-8",
    )

    tmp_json = Path(tempfile.mktemp(suffix=".jsonl"))
    write_jsonl(records, tmp_json)
    # Release the Python record list before DuckDB loads the same rows.
    records = None
    _trim_heap()
    _log(
        f"JSONL written; records freed rss_mb={_rss_mb():.1f} "
        f"peak_mb={_peak_rss_mb():.1f}"
    )

    # Use an on-disk DuckDB database with a hard memory limit and spill space.
    # The default in-memory connection claimed up to 80% of runner RAM on top
    # of the Python heap, which killed the runner during shard building.
    duckdb_work_dir = Path(tempfile.mkdtemp(prefix="hf_jobs_duckdb_"))
    (duckdb_work_dir / "spill").mkdir(parents=True, exist_ok=True)
    con = duckdb.connect(str(duckdb_work_dir / "work.duckdb"))
    con.execute(f"SET memory_limit = '{DUCKDB_MEMORY_LIMIT}'")
    con.execute(f"SET threads = {max(1, DUCKDB_THREADS)}")
    con.execute(f"SET temp_directory = '{duckdb_work_dir / 'spill'}'")
    con.execute("SET preserve_insertion_order = false")
    _log(
        f"DuckDB ready rss_mb={_rss_mb():.1f} peak_mb={_peak_rss_mb():.1f} "
        f"memory_limit={DUCKDB_MEMORY_LIMIT} threads={max(1, DUCKDB_THREADS)}"
    )
    con.execute(
        "CREATE TABLE raw AS SELECT * FROM read_json_auto(?, sample_size=-1, maximum_object_size=33554432)",
        [str(tmp_json)],
    )
    raw_names = [d[0] for d in con.execute("SELECT * FROM raw LIMIT 0").description]
    if "remote_scope" not in raw_names:
        con.execute("ALTER TABLE raw ADD COLUMN remote_scope VARCHAR DEFAULT 'UNCLEAR'")
    con.execute("UPDATE raw SET remote_scope = COALESCE(NULLIF(CAST(remote_scope AS VARCHAR), ''), 'UNCLEAR')")
    for col in PROVENANCE_COLS:
        if col not in raw_names:
            con.execute(f"ALTER TABLE raw ADD COLUMN {col} VARCHAR DEFAULT ''")
    raw_defaults = {
        "parse_status": "VARCHAR DEFAULT 'unparsed'",
        "parse_confidence": "DOUBLE DEFAULT 0.0",
        "min_years_exp": "INTEGER DEFAULT NULL",
        "work_mode": "VARCHAR DEFAULT 'unknown'",
        "visa_sponsorship": "VARCHAR DEFAULT 'unknown'",
        "required_skills_json": "VARCHAR DEFAULT '[]'",
        "preferred_skills_json": "VARCHAR DEFAULT '[]'",
        "domain_tags_json": "VARCHAR DEFAULT '[]'",
        "eligibility": "VARCHAR DEFAULT 'UNCLEAR'",
        "eligibility_evidence": "VARCHAR DEFAULT '[]'",
        "eligibility_blockers": "VARCHAR DEFAULT '[]'",
        "freshness_days": "INTEGER DEFAULT 0",
        "sections_json": "VARCHAR DEFAULT '{}'",
        "requirements_detail_json": "VARCHAR DEFAULT '[]'",
        "is_truncated": "BOOLEAN DEFAULT FALSE",
        "description_hash": "VARCHAR DEFAULT ''",
    }
    for col, ddl in raw_defaults.items():
        if col not in raw_names:
            con.execute(f"ALTER TABLE raw ADD COLUMN {col} {ddl}")
    con.execute(
        """
        CREATE TABLE raw_typed AS
        SELECT
            CAST(job_id AS VARCHAR) AS job_id,
            CAST(title AS VARCHAR) AS title,
            CAST(company AS VARCHAR) AS company,
            CAST(country AS VARCHAR) AS country,
            CAST(category AS VARCHAR) AS category,
            CAST(location AS VARCHAR) AS location,
            CAST(remote AS BOOLEAN) AS remote,
            CASE WHEN isfinite(TRY_CAST(salary_min AS DOUBLE))
                 AND TRY_CAST(salary_min AS DOUBLE) > 0
                 AND TRY_CAST(salary_min AS DOUBLE) <= 1000000
                 THEN TRY_CAST(salary_min AS DOUBLE) ELSE NULL END AS salary_min,
            CASE WHEN isfinite(TRY_CAST(salary_max AS DOUBLE))
                 AND TRY_CAST(salary_max AS DOUBLE) > 0
                 AND TRY_CAST(salary_max AS DOUBLE) <= 1000000
                 THEN TRY_CAST(salary_max AS DOUBLE) ELSE NULL END AS salary_max,
            CAST(posted_at AS DATE) AS posted_at,
            CAST(closing_date AS DATE) AS closing_date,
            CAST(apply_url AS VARCHAR) AS apply_url,
            CAST(description_text AS VARCHAR) AS description_text,
            CAST(skills_tags AS VARCHAR) AS skills_tags,
            CAST(remote_scope AS VARCHAR) AS remote_scope,
            COALESCE(NULLIF(CAST(parse_status AS VARCHAR), ''), 'unparsed') AS parse_status,
            COALESCE(TRY_CAST(parse_confidence AS DOUBLE), 0.0) AS parse_confidence,
            TRY_CAST(min_years_exp AS INTEGER) AS min_years_exp,
            COALESCE(NULLIF(CAST(work_mode AS VARCHAR), ''), 'unknown') AS work_mode,
            COALESCE(NULLIF(CAST(visa_sponsorship AS VARCHAR), ''), 'unknown') AS visa_sponsorship,
            COALESCE(NULLIF(CAST(required_skills_json AS VARCHAR), ''), '[]') AS required_skills_json,
            COALESCE(NULLIF(CAST(preferred_skills_json AS VARCHAR), ''), '[]') AS preferred_skills_json,
            COALESCE(NULLIF(CAST(domain_tags_json AS VARCHAR), ''), '[]') AS domain_tags_json,
            COALESCE(NULLIF(CAST(eligibility AS VARCHAR), ''), 'UNCLEAR') AS eligibility,
            COALESCE(NULLIF(CAST(eligibility_evidence AS VARCHAR), ''), '[]') AS eligibility_evidence,
            COALESCE(NULLIF(CAST(eligibility_blockers AS VARCHAR), ''), '[]') AS eligibility_blockers,
            COALESCE(TRY_CAST(freshness_days AS INTEGER), 0) AS freshness_days,
            COALESCE(NULLIF(CAST(sections_json AS VARCHAR), ''), '{}') AS sections_json,
            COALESCE(NULLIF(CAST(requirements_detail_json AS VARCHAR), ''), '[]') AS requirements_detail_json,
            COALESCE(TRY_CAST(is_truncated AS BOOLEAN), FALSE) AS is_truncated,
            COALESCE(CAST(description_hash AS VARCHAR), '') AS description_hash,
            COALESCE(CAST(source_id AS VARCHAR), '') AS source_id,
            COALESCE(CAST(source_name AS VARCHAR), '') AS source_name,
            COALESCE(CAST(source_url AS VARCHAR), '') AS source_url,
            COALESCE(CAST(source_job_id AS VARCHAR), '') AS source_job_id,
            COALESCE(CAST(first_seen_at AS VARCHAR), '') AS first_seen_at,
            COALESCE(CAST(last_seen_at AS VARCHAR), '') AS last_seen_at,
            COALESCE(CAST(ingested_at AS VARCHAR), '') AS ingested_at,
            COALESCE(CAST(country_code AS VARCHAR), '') AS country_code,
            COALESCE(CAST(career_family AS VARCHAR), '') AS career_family,
            COALESCE(CAST(content_hash AS VARCHAR), '') AS content_hash,
            COALESCE(CAST(deduplication_key AS VARCHAR), '') AS deduplication_key
        FROM raw
        """
    )
    con.execute("DROP TABLE raw")
    con.execute("ALTER TABLE raw_typed RENAME TO raw")
    con.execute(
        """
        UPDATE raw SET
            salary_min = CASE
                WHEN salary_min IS NOT NULL AND salary_max IS NOT NULL AND salary_min > salary_max
                THEN salary_max ELSE salary_min END,
            salary_max = CASE
                WHEN salary_min IS NOT NULL AND salary_max IS NOT NULL AND salary_min > salary_max
                THEN salary_min ELSE salary_max END
        """
    )

    con.execute(
        """
        CREATE TABLE canon_deduped AS
        SELECT * EXCLUDE (rn) FROM (
            SELECT *,
                ROW_NUMBER() OVER (
                    PARTITION BY md5(lower(trim(coalesce(company, '')) || '|' || trim(coalesce(title, '')) || '|' || trim(coalesce(country, ''))))
                    ORDER BY posted_at DESC NULLS LAST
                ) AS rn
            FROM raw
        ) WHERE rn = 1
        """
    )

    # Global job_id deduplication: collapse duplicate job_id rows across
    # partitions, keeping the newest posted_at.
    con.execute(
        """
        CREATE TABLE deduped AS
        SELECT * EXCLUDE (rn) FROM (
            SELECT *,
                ROW_NUMBER() OVER (
                    PARTITION BY job_id
                    ORDER BY posted_at DESC NULLS LAST
                ) AS rn
            FROM canon_deduped
        ) WHERE rn = 1
        """
    )

    # Content-hash dedup: collapse rows sharing a content hash.
    con.execute(
        """
        CREATE TABLE deduped_ch AS
        SELECT * EXCLUDE (rn) FROM (
            SELECT *,
                ROW_NUMBER() OVER (
                    PARTITION BY CASE WHEN content_hash IS NULL OR TRIM(content_hash) = '' THEN job_id ELSE content_hash END
                    ORDER BY posted_at DESC NULLS LAST
                ) AS rn
            FROM deduped
        ) WHERE rn = 1
        """
    )
    con.execute("DROP TABLE deduped")
    con.execute("ALTER TABLE deduped_ch RENAME TO deduped")
    con.execute("DROP TABLE IF EXISTS canon_deduped")

    con.execute("CREATE TABLE region_map (country VARCHAR, region VARCHAR)")
    if COUNTRY_TO_REGION:
        con.executemany("INSERT INTO region_map VALUES (?, ?)", list(COUNTRY_TO_REGION.items()))

    con.execute(
        """
        CREATE TABLE active AS
        SELECT d.job_id, d.title, d.company, d.country, d.category, d.location, d.remote,
               d.salary_min, d.salary_max, d.posted_at, d.closing_date, d.apply_url,
               d.description_text, d.skills_tags,
               COALESCE(m.region, 'global_remote') AS region,
               COALESCE(d.remote_scope, 'UNCLEAR') AS remote_scope,
               d.parse_status, d.parse_confidence, d.min_years_exp, d.work_mode,
               d.visa_sponsorship, d.required_skills_json, d.preferred_skills_json,
               d.domain_tags_json, d.eligibility, d.eligibility_evidence,
               d.eligibility_blockers, d.freshness_days,
               d.sections_json, d.requirements_detail_json, d.is_truncated, d.description_hash,
               COALESCE(NULLIF(d.source_id, ''), 'unknown') AS source_id,
               d.source_name, d.source_url, d.source_job_id,
               d.first_seen_at, d.last_seen_at, d.ingested_at, d.country_code,
               COALESCE(NULLIF(d.career_family, ''), 'unknown') AS career_family,
               d.content_hash, d.deduplication_key
        FROM deduped d
        LEFT JOIN region_map m ON d.country = m.country
        WHERE NOT (
            (d.closing_date IS NOT NULL AND d.closing_date < CURRENT_DATE)
            OR (d.closing_date IS NULL AND d.posted_at IS NOT NULL AND d.posted_at < CURRENT_DATE - INTERVAL '30 days')
        )
        """
    )

    # Quarantine records dropped during dedup / expiry filtering.
    quarantined_count = 0
    quarantined_by_source: dict = {}
    try:
        quarantine_path = Path(args.quarantine) if getattr(args, "quarantine", None) else (out_root / "quarantine.jsonl")
        quarantine_path.parent.mkdir(parents=True, exist_ok=True)
        quarantined: list[dict] = []
        try:
            cols = [d[0] for d in con.execute("SELECT * FROM raw LIMIT 0").description]
            rows = con.execute("SELECT * FROM raw WHERE job_id NOT IN (SELECT job_id FROM deduped)").fetchall()
            for r in rows:
                rec = dict(zip(cols, r))
                rec["_quarantine_reason"] = "deduplicated"
                rec["_quarantined_at"] = datetime.now(timezone.utc).isoformat()
                quarantined.append(rec)
        except Exception:
            pass
        try:
            cols = [d[0] for d in con.execute("SELECT * FROM deduped LIMIT 0").description]
            rows = con.execute("SELECT * FROM deduped WHERE job_id NOT IN (SELECT job_id FROM active)").fetchall()
            for r in rows:
                rec = dict(zip(cols, r))
                rec["_quarantine_reason"] = "expired_or_filtered"
                rec["_quarantined_at"] = datetime.now(timezone.utc).isoformat()
                quarantined.append(rec)
        except Exception:
            pass
        for rec in quarantined:
            sid = str(rec.get("source_id") or "unknown")
            quarantined_by_source[sid] = quarantined_by_source.get(sid, 0) + 1
        if str(quarantine_path).endswith(".gz"):
            import gzip as _gzip
            _fh = _gzip.open(quarantine_path, "wt", encoding="utf-8")
        else:
            _fh = quarantine_path.open("w", encoding="utf-8")
        with _fh as f:
            for rec in quarantined:
                f.write(json.dumps(rec, default=str, ensure_ascii=False) + "\n")
        quarantined_count = len(quarantined)
        print(f"Wrote {quarantined_count} quarantined records to {quarantine_path}", flush=True)
    except Exception as exc:
        print(f"Warning: quarantine write failed: {exc}", flush=True)

    # raw, canon_deduped and deduped are no longer needed; free their space.
    for _stale in ("raw", "canon_deduped", "deduped"):
        try:
            con.execute(f"DROP TABLE IF EXISTS {_stale}")
        except Exception:
            pass
    _trim_heap()
    _log(
        f"Prep tables dropped rss_mb={_rss_mb():.1f} peak_mb={_peak_rss_mb():.1f}"
    )

    partitions = con.execute(
        "SELECT DISTINCT country, category FROM active ORDER BY country, category"
    ).fetchall()

    INDEX_COLS = (
        "job_id, title, company, country, category, location, remote, salary_min, "
        "salary_max, posted_at, closing_date, apply_url, skills_tags, region, "
        "remote_scope, source_id, source_name, source_url, source_job_id, "
        "first_seen_at, last_seen_at, ingested_at, country_code, career_family, "
        "content_hash, deduplication_key, parse_status, parse_confidence, "
        "min_years_exp, work_mode, visa_sponsorship, required_skills_json, "
        "preferred_skills_json, domain_tags_json, eligibility, eligibility_evidence, "
        "eligibility_blockers, freshness_days, is_truncated"
    )

    def index_select(path):
        """Select INDEX_COLS from an older partition that may lack the extras."""
        return _index_select_columns(con, path)

    def desc_select(path):
        """Select description columns from an older file that may lack extras."""
        names = [d[0] for d in con.execute("SELECT * FROM read_parquet(?) LIMIT 0", [path]).description]
        parts = ["COALESCE(CAST(job_id AS VARCHAR), '') AS job_id"]
        parts.append(
            "COALESCE(CAST(description_text AS VARCHAR), '') AS description_text"
            if "description_text" in names else "'' AS description_text"
        )
        for col, default in (("sections_json", "'{}'"), ("requirements_detail_json", "'[]'")):
            if col in names:
                parts.append(f"COALESCE(NULLIF(CAST({col} AS VARCHAR), ''), {default}) AS {col}")
            else:
                parts.append(f"{default} AS {col}")
        if "is_truncated" in names:
            parts.append("COALESCE(TRY_CAST(is_truncated AS BOOLEAN), FALSE) AS is_truncated")
        else:
            parts.append("FALSE AS is_truncated")
        if "description_hash" in names:
            parts.append("COALESCE(CAST(description_hash AS VARCHAR), '') AS description_hash")
        else:
            parts.append("'' AS description_hash")
        return ", ".join(parts)

    token = os.environ.get("HF_TOKEN") if not args.dry_run else None

    repo_files = []
    if token:
        try:
            repo_files = HfApi(token=token).list_repo_files(REPO_ID, repo_type="dataset")
        except Exception as exc:
            print(f"Warning: unable to list repo files: {exc}", flush=True)

    download_cache = {}
    download_lock = threading.Lock()

    def try_download(rel):
        if not token:
            return None
        with download_lock:
            if rel in download_cache:
                return download_cache[rel]
        path = None
        for attempt in range(2):
            try:
                from huggingface_hub import hf_hub_download
                path = hf_hub_download(
                    repo_id=REPO_ID, filename=rel, repo_type="dataset", token=token
                )
                break
            except Exception:
                path = None
                if attempt == 0:
                    time.sleep(0.5)
        with download_lock:
            download_cache[rel] = path
        return path

    # Prefetch existing partition files in parallel. This removes the serial
    # per-file HF metadata calls from the partition loop. Results are memoized
    # in download_cache and reused by every later pass.
    prefetch_rels = sorted({
        name for name in repo_files
        if name.count("/") == 2
        and name.rsplit("/", 1)[1] in ("index.parquet", "descriptions.parquet")
    })
    if prefetch_rels:
        prefetch_t0 = time.monotonic()
        _log(f"Prefetch published partition files start files={len(prefetch_rels)}")
        prefetch_done = 0
        prefetch_missing = 0
        with ThreadPoolExecutor(max_workers=PREFETCH_WORKERS) as pool:
            rel_iter = iter(prefetch_rels)
            pending = set()

            def submit_next():
                nxt = next(rel_iter, None)
                if nxt is not None:
                    pending.add(pool.submit(try_download, nxt))

            for _ in range(PREFETCH_WINDOW):
                submit_next()
            while pending:
                fut = next(as_completed(pending))
                pending.remove(fut)
                try:
                    if fut.result() is None:
                        prefetch_missing += 1
                except Exception:
                    prefetch_missing += 1
                prefetch_done += 1
                if prefetch_done % 100 == 0 or prefetch_done == len(prefetch_rels):
                    _log(
                        f"Prefetch published partition files progress "
                        f"{prefetch_done}/{len(prefetch_rels)} "
                        f"missing={prefetch_missing} "
                        f"elapsed={time.monotonic() - prefetch_t0:.1f}s"
                    )
                submit_next()
        _log(
            f"Prefetch published partition files done files={len(prefetch_rels)} "
            f"missing={prefetch_missing} "
            f"elapsed={time.monotonic() - prefetch_t0:.1f}s"
        )

    CANON = "md5(lower(trim(coalesce(company, '')) || '|' || trim(coalesce(title, '')) || '|' || trim(coalesce(country, ''))))"

    any_changed = False
    partition_sources = []
    manifest_rows = []
    shard_t0 = time.monotonic()
    _log(
        f"Partition merge start partitions={len(partitions)} "
        f"rss_mb={_rss_mb():.1f} peak_mb={_peak_rss_mb():.1f}"
    )
    for _pi, (country, category) in enumerate(partitions, 1):
        folder = out_root / str(country) / str(category)
        folder.mkdir(parents=True, exist_ok=True)
        index_path = folder / "index.parquet"
        desc_path = folder / "descriptions.parquet"

        existing_index = try_download(f"{country}/{category}/index.parquet")
        existing_desc = try_download(f"{country}/{category}/descriptions.parquet")

        # existing signature for no-op detection
        existing_sig = set()
        if existing_index:
            try:
                rows = con.execute("SELECT job_id, posted_at FROM read_parquet(?)", [existing_index]).fetchall()
                existing_sig = set((str(r[0]), str(r[1])) for r in rows)
            except Exception:
                existing_sig = set()

        # merged_index with _prio
        if existing_index:
            try:
                con.execute(f"CREATE OR REPLACE TABLE merged_index AS SELECT {index_select(existing_index)}, 0 AS _prio FROM read_parquet(?)", [existing_index])
            except Exception:
                con.execute(f"CREATE OR REPLACE TABLE merged_index AS SELECT {INDEX_COLS}, 0 AS _prio FROM active WHERE 1=0")
        else:
            con.execute(f"CREATE OR REPLACE TABLE merged_index AS SELECT {INDEX_COLS}, 0 AS _prio FROM active WHERE 1=0")
        con.execute(
            f"INSERT INTO merged_index ({INDEX_COLS}, _prio) SELECT {INDEX_COLS}, 1 FROM active WHERE country = ? AND category = ?",
            [country, category],
        )
        # Existing partitions may still hold legacy outliers; drop them and
        # keep the salary pair ordered before dedup and publish.
        con.execute(
            """
            UPDATE merged_index SET
                salary_min = CASE
                    WHEN salary_min IS NOT NULL AND salary_max IS NOT NULL AND salary_min > salary_max
                    THEN salary_max ELSE salary_min END,
                salary_max = CASE
                    WHEN salary_min IS NOT NULL AND salary_max IS NOT NULL AND salary_min > salary_max
                    THEN salary_min ELSE salary_max END
            """
        )
        # canonical dedup
        con.execute(
            f"""
            CREATE OR REPLACE TABLE merged_index_dedup AS
            SELECT {INDEX_COLS} FROM (
                SELECT *,
                    ROW_NUMBER() OVER (
                        PARTITION BY {CANON}
                        ORDER BY posted_at DESC NULLS LAST, _prio DESC
                    ) AS _rn
                FROM merged_index
            ) WHERE _rn = 1
            """
        )
        # global job_id dedup across partitions
        con.execute(
            f"""
            CREATE OR REPLACE TABLE merged_index_dedup AS
            SELECT {INDEX_COLS} FROM (
                SELECT *,
                    ROW_NUMBER() OVER (
                        PARTITION BY job_id
                        ORDER BY posted_at DESC NULLS LAST
                    ) AS _rn
                FROM merged_index_dedup
            ) WHERE _rn = 1
            """
        )
        # prune expired
        con.execute(
            """
            DELETE FROM merged_index_dedup
            WHERE (TRY_CAST(closing_date AS DATE) IS NOT NULL AND TRY_CAST(closing_date AS DATE) < CURRENT_DATE)
               OR (TRY_CAST(closing_date AS DATE) IS NULL AND TRY_CAST(posted_at AS DATE) IS NOT NULL AND TRY_CAST(posted_at AS DATE) < CURRENT_DATE - INTERVAL '30 days')
            """
        )

        # new signature
        new_rows = con.execute("SELECT job_id, posted_at FROM merged_index_dedup").fetchall()
        new_sig = set((str(r[0]), str(r[1])) for r in new_rows)

        changed = existing_index is None or new_sig != existing_sig
        if changed:
            any_changed = True

            con.execute(
                f"""
                COPY (
                    SELECT
                        TRY_CAST(job_id AS VARCHAR) AS job_id,
                        TRY_CAST(title AS VARCHAR) AS title,
                        TRY_CAST(company AS VARCHAR) AS company,
                        TRY_CAST(country AS VARCHAR) AS country,
                        TRY_CAST(category AS VARCHAR) AS category,
                        TRY_CAST(location AS VARCHAR) AS location,
                        TRY_CAST(remote AS BOOLEAN) AS remote,
                        CASE WHEN isfinite(TRY_CAST(salary_min AS DOUBLE))
                             THEN TRY_CAST(salary_min AS BIGINT) ELSE NULL END AS salary_min,
                        CASE WHEN isfinite(TRY_CAST(salary_max AS DOUBLE))
                             THEN TRY_CAST(salary_max AS BIGINT) ELSE NULL END AS salary_max,
                        TRY_CAST(posted_at AS VARCHAR) AS posted_at,
                        TRY_CAST(closing_date AS VARCHAR) AS closing_date,
                        TRY_CAST(apply_url AS VARCHAR) AS apply_url,
                        TRY_CAST(skills_tags AS VARCHAR) AS skills_tags,
                        TRY_CAST(region AS VARCHAR) AS region,
                        TRY_CAST(remote_scope AS VARCHAR) AS remote_scope,
                        TRY_CAST(source_id AS VARCHAR) AS source_id,
                        TRY_CAST(source_name AS VARCHAR) AS source_name,
                        TRY_CAST(source_url AS VARCHAR) AS source_url,
                        TRY_CAST(source_job_id AS VARCHAR) AS source_job_id,
                        TRY_CAST(first_seen_at AS VARCHAR) AS first_seen_at,
                        TRY_CAST(last_seen_at AS VARCHAR) AS last_seen_at,
                        TRY_CAST(ingested_at AS VARCHAR) AS ingested_at,
                        TRY_CAST(country_code AS VARCHAR) AS country_code,
                        TRY_CAST(career_family AS VARCHAR) AS career_family,
                        TRY_CAST(content_hash AS VARCHAR) AS content_hash,
                        TRY_CAST(deduplication_key AS VARCHAR) AS deduplication_key,
                        TRY_CAST(parse_status AS VARCHAR) AS parse_status,
                        TRY_CAST(parse_confidence AS DOUBLE) AS parse_confidence,
                        TRY_CAST(min_years_exp AS INTEGER) AS min_years_exp,
                        TRY_CAST(work_mode AS VARCHAR) AS work_mode,
                        TRY_CAST(visa_sponsorship AS VARCHAR) AS visa_sponsorship,
                        TRY_CAST(required_skills_json AS VARCHAR) AS required_skills_json,
                        TRY_CAST(preferred_skills_json AS VARCHAR) AS preferred_skills_json,
                        TRY_CAST(domain_tags_json AS VARCHAR) AS domain_tags_json,
                        TRY_CAST(eligibility AS VARCHAR) AS eligibility,
                        TRY_CAST(eligibility_evidence AS VARCHAR) AS eligibility_evidence,
                        TRY_CAST(eligibility_blockers AS VARCHAR) AS eligibility_blockers,
                        TRY_CAST(freshness_days AS INTEGER) AS freshness_days,
                        TRY_CAST(is_truncated AS BOOLEAN) AS is_truncated
                    FROM merged_index_dedup
                    ORDER BY country, category, posted_at DESC NULLS LAST
                ) TO ? (FORMAT PARQUET, COMPRESSION ZSTD, ROW_GROUP_SIZE 10000)
                """,
                [str(index_path)],
            )

            # descriptions merge (prefer new); keep new JD columns intact.
            desc_cols = "job_id, description_text, sections_json, requirements_detail_json, is_truncated, description_hash"
            con.execute(
                f"CREATE OR REPLACE TABLE merged_desc AS SELECT {desc_cols}, 0 AS _prio FROM active WHERE 1=0"
            )
            if existing_desc:
                try:
                    con.execute(
                        f"INSERT INTO merged_desc ({desc_cols}, _prio) SELECT {desc_select(existing_desc)}, 0 FROM read_parquet(?)",
                        [existing_desc],
                    )
                except Exception:
                    pass
            con.execute(
                f"INSERT INTO merged_desc ({desc_cols}, _prio) SELECT {desc_cols}, 1 FROM active WHERE country = ? AND category = ?",
                [country, category],
            )
            con.execute(
                f"""
                CREATE OR REPLACE TABLE merged_desc_dedup AS
                SELECT {desc_cols} FROM (
                    SELECT {desc_cols},
                           ROW_NUMBER() OVER (PARTITION BY job_id ORDER BY _prio DESC, (description_text IS NULL) ASC) AS _rn
                    FROM merged_desc
                ) WHERE _rn = 1
                """
            )
            # keep descriptions 1:1 with merged_index_dedup
            con.execute(
                """
                DELETE FROM merged_desc_dedup
                WHERE job_id NOT IN (SELECT job_id FROM merged_index_dedup)
                """
            )
            con.execute(
                "CREATE OR REPLACE TABLE shard_desc AS "
                f"SELECT {desc_cols} FROM merged_desc_dedup"
            )

            con.execute(
                f"""
                COPY (
                    SELECT {desc_cols}
                    FROM merged_desc_dedup
                ) TO ? (FORMAT PARQUET, COMPRESSION ZSTD)
                """,
                [str(desc_path)],
            )
        else:
            # Unchanged partition: reuse the already-published description file.
            if existing_desc:
                con.execute(
                    f"CREATE OR REPLACE TABLE shard_desc AS "
                    f"SELECT {desc_select(existing_desc)} FROM read_parquet(?)",
                    [existing_desc],
                )
            else:
                con.execute(
                    "CREATE OR REPLACE TABLE shard_desc AS "
                    "SELECT CAST(NULL AS VARCHAR) AS job_id, "
                    "CAST(NULL AS VARCHAR) AS description_text, "
                    "CAST('{}' AS VARCHAR) AS sections_json, "
                    "CAST('[]' AS VARCHAR) AS requirements_detail_json, "
                    "CAST(FALSE AS BOOLEAN) AS is_truncated, "
                    "CAST('' AS VARCHAR) AS description_hash WHERE 1=0"
                )

        _mid_cols = {r[0] for r in con.execute("DESCRIBE merged_index_dedup").fetchall()}
        _ps_expr = (
            "COALESCE(NULLIF(CAST(m.parse_status AS VARCHAR), ''), '')"
            if "parse_status" in _mid_cols
            else "''"
        )
        _rs_expr = (
            "COALESCE(NULLIF(CAST(m.required_skills_json AS VARCHAR), ''), '[]')"
            if "required_skills_json" in _mid_cols
            else "'[]'"
        )
        manifest_rows.extend(
            con.execute(
                "SELECT m.job_id, m.country, m.category, CAST(m.posted_at AS VARCHAR), "
                "COALESCE(NULLIF(m.source_id, ''), 'unknown'), "
                "COALESCE(NULLIF(m.career_family, ''), 'unknown'), "
                "COALESCE(TRIM(CAST(m.apply_url AS VARCHAR)), '') <> '', "
                "COALESCE(TRIM(CAST(d.description_text AS VARCHAR)), '') <> '', "
                + _ps_expr + ", "
                + _rs_expr + " "
                "FROM merged_index_dedup m "
                "LEFT JOIN shard_desc d ON m.job_id = d.job_id"
            ).fetchall()
        )

        # Edge shards are cheap (max 10 x 400 rows) and must exist in both the
        # legacy and the new directory layout, even when Parquet is unchanged.
        con.execute(
            f"""
            CREATE OR REPLACE TABLE active_with_desc AS
            SELECT m.*,
                   LEFT(COALESCE(CAST(d.description_text AS VARCHAR), ''), {SHARD_DESCRIPTION_MAX_CHARS}) AS description_text
            FROM merged_index_dedup m
            LEFT JOIN shard_desc d ON m.job_id = d.job_id
            """
        )
        write_edge_shard(
            con, country=country, category=category, out_root=out_root,
            where_sql="country = ? AND category = ?", params=[country, category],
        )

        partition_sources.append((
            country,
            category,
            index_path if changed else existing_index,
            desc_path if changed else existing_desc,
        ))
        # Drop per-partition work tables so DuckDB can release their memory.
        for _tmp_table in (
            "merged_index", "merged_index_dedup", "merged_desc",
            "merged_desc_dedup", "shard_desc", "active_with_desc",
        ):
            try:
                con.execute(f"DROP TABLE IF EXISTS {_tmp_table}")
            except Exception:
                pass
        if _pi % 50 == 0 or _pi == len(partitions):
            _log(
                f"Partition merge progress {_pi}/{len(partitions)} "
                f"changed={any_changed} "
                f"elapsed={time.monotonic() - shard_t0:.1f}s "
                f"rss_mb={_rss_mb():.1f} peak_mb={_peak_rss_mb():.1f}"
            )

    # A country's "all" shard must cover every category, not only the ones that
    # received new rows in this run. The repo listing from the prefetch step
    # tells us which untouched partitions exist; they are reused from
    # download_cache for the touched countries.
    processed = {(c, cat): (idx, desc) for (c, cat, idx, desc) in partition_sources}

    def country_sources(cc):
        sources = []
        seen_categories = set()
        for (c, cat), (idx, desc) in processed.items():
            if c == cc and idx:
                sources.append((idx, desc))
                seen_categories.add(cat)
        for name in repo_files:
            parts = name.split("/")
            if len(parts) != 3 or parts[0] != cc or parts[2] != "index.parquet":
                continue
            category = parts[1]
            if category in seen_categories:
                continue
            index = try_download(name)
            if not index:
                continue
            descriptions = try_download(f"{cc}/{category}/descriptions.parquet")
            sources.append((index, descriptions))
            seen_categories.add(category)
        return sources

    # Build country-wide "all" shards (page 0 + _pN) from the union of all
    # categories per country, using newly written and already-published files.
    countries_written = sorted({c for (c, _cat) in partitions})
    _log(
        f"Country shards start countries={len(countries_written)} "
        f"rss_mb={_rss_mb():.1f} peak_mb={_peak_rss_mb():.1f}"
    )
    for cc in countries_written:
        sources = country_sources(cc)
        if not sources:
            continue
        idx_paths = [str(s[0]) for s in sources]
        desc_paths = [str(s[1]) for s in sources if s[1]]
        try:
            if desc_paths:
                con.execute(
                    f"""
                    CREATE OR REPLACE TABLE active_with_desc AS
                    SELECT i.*,
                           LEFT(COALESCE(CAST(d.description_text AS VARCHAR), ''), {SHARD_DESCRIPTION_MAX_CHARS}) AS description_text
                    FROM read_parquet(?, union_by_name=true) i
                    LEFT JOIN read_parquet(?, union_by_name=true) d ON i.job_id = d.job_id
                    QUALIFY ROW_NUMBER() OVER (PARTITION BY i.job_id ORDER BY i.posted_at DESC NULLS LAST) = 1
                    """,
                    [idx_paths, desc_paths],
                )
            else:
                con.execute(
                    """
                    CREATE OR REPLACE TABLE active_with_desc AS
                    SELECT i.*, CAST(NULL AS VARCHAR) AS description_text
                    FROM read_parquet(?, union_by_name=true) i
                    QUALIFY ROW_NUMBER() OVER (PARTITION BY i.job_id ORDER BY i.posted_at DESC NULLS LAST) = 1
                    """,
                    [idx_paths],
                )
            write_edge_shard(
                con, country=cc, category="all", out_root=out_root,
                where_sql="country = ?", params=[cc],
            )
        except Exception as exc:
            print(f"Warning: failed to build {cc}/all shards: {exc}", flush=True)
    _log(
        f"Country shards done countries={len(countries_written)} "
        f"rss_mb={_rss_mb():.1f} peak_mb={_peak_rss_mb():.1f}"
    )

    # Region shards: shards/regions/<REGION>/<cat>[_pN].json.gz
    try:
        regions_cfg = json.loads(
            (ROOT / "data" / "regions.json").read_text(encoding="utf-8")
        )
    except Exception as exc:
        print(f"Warning: unable to read regions.json: {exc}", flush=True)
        regions_cfg = {}
    region_map = regions_cfg.get("regions", {}) if isinstance(regions_cfg, dict) else {}

    for region_name, region_cfg in region_map.items():
        countries = set((region_cfg or {}).get("countries") or [])
        if not countries:
            continue
        sources = []
        for cc in sorted(countries):
            sources.extend(country_sources(cc))
        if not sources:
            continue
        idx_paths = [str(s[0]) for s in sources]
        desc_paths = [str(s[1]) for s in sources if s[1]]
        try:
            if desc_paths:
                con.execute(
                    f"""
                    CREATE OR REPLACE TABLE active_with_desc AS
                    SELECT i.*,
                           LEFT(COALESCE(CAST(d.description_text AS VARCHAR), ''), {SHARD_DESCRIPTION_MAX_CHARS}) AS description_text
                    FROM read_parquet(?, union_by_name=true) i
                    LEFT JOIN read_parquet(?, union_by_name=true) d ON i.job_id = d.job_id
                    QUALIFY ROW_NUMBER() OVER (PARTITION BY i.job_id ORDER BY i.posted_at DESC NULLS LAST) = 1
                    """,
                    [idx_paths, desc_paths],
                )
            else:
                con.execute(
                    """
                    CREATE OR REPLACE TABLE active_with_desc AS
                    SELECT i.*, CAST(NULL AS VARCHAR) AS description_text
                    FROM read_parquet(?, union_by_name=true) i
                    QUALIFY ROW_NUMBER() OVER (PARTITION BY i.job_id ORDER BY i.posted_at DESC NULLS LAST) = 1
                    """,
                    [idx_paths],
                )
            categories = [
                row[0]
                for row in con.execute(
                    "SELECT DISTINCT category FROM active_with_desc "
                    "WHERE category IS NOT NULL AND category <> '' ORDER BY category"
                ).fetchall()
            ]
            region_namespaces = [f"regions/{region_name}"]
            for category in categories:
                write_edge_shard(
                    con, country=region_name, category=category,
                    out_root=out_root, where_sql="category = ?", params=[category],
                    namespaces=region_namespaces,
                )
            write_edge_shard(
                con, country=region_name, category="all",
                out_root=out_root, where_sql="TRUE", params=[],
                namespaces=region_namespaces,
            )
        except Exception as exc:
            print(f"Warning: failed to build region {region_name} shards: {exc}", flush=True)
        _log(
            f"Region shards {region_name} done "
            f"rss_mb={_rss_mb():.1f} peak_mb={_peak_rss_mb():.1f}"
        )

    # GLOBAL_REMOTE shards: shards/GLOBAL_REMOTE/<cat>[_pN].json.gz
    # Contains only jobs whose documented geographic eligibility is genuinely
    # worldwide (country == GLOBAL_REMOTE).  Country-restricted remote jobs are
    # deliberately excluded so worldwide mode does not leak them.
    _log(f"Building GLOBAL_REMOTE shards start rss_mb={_rss_mb():.1f}")
    try:
        sources = country_sources("GLOBAL_REMOTE")
        if sources:
            idx_paths = [str(s[0]) for s in sources]
            desc_paths = [str(s[1]) for s in sources if s[1]]
            if desc_paths:
                con.execute(
                    f"""
                    CREATE OR REPLACE TABLE active_with_desc AS
                    SELECT i.*,
                           LEFT(COALESCE(CAST(d.description_text AS VARCHAR), ''), {SHARD_DESCRIPTION_MAX_CHARS}) AS description_text
                    FROM read_parquet(?, union_by_name=true) i
                    LEFT JOIN read_parquet(?, union_by_name=true) d ON i.job_id = d.job_id
                    QUALIFY ROW_NUMBER() OVER (PARTITION BY i.job_id ORDER BY i.posted_at DESC NULLS LAST) = 1
                    """,
                    [idx_paths, desc_paths],
                )
            else:
                con.execute(
                    """
                    CREATE OR REPLACE TABLE active_with_desc AS
                    SELECT i.*, CAST(NULL AS VARCHAR) AS description_text
                    FROM read_parquet(?, union_by_name=true) i
                    QUALIFY ROW_NUMBER() OVER (PARTITION BY i.job_id ORDER BY i.posted_at DESC NULLS LAST) = 1
                    """,
                    [idx_paths],
                )
            categories = [
                row[0]
                for row in con.execute(
                    "SELECT DISTINCT category FROM active_with_desc "
                    "WHERE category IS NOT NULL AND category <> '' ORDER BY category"
                ).fetchall()
            ]
            gr_namespaces = ["GLOBAL_REMOTE"]
            for category in categories:
                write_edge_shard(
                    con, country="GLOBAL_REMOTE", category=category,
                    out_root=out_root,
                    where_sql="country = ? AND category = ?",
                    params=["GLOBAL_REMOTE", category],
                    namespaces=gr_namespaces,
                )
            write_edge_shard(
                con, country="GLOBAL_REMOTE", category="all",
                out_root=out_root,
                where_sql="country = ?",
                params=["GLOBAL_REMOTE"],
                namespaces=gr_namespaces,
            )
            _log(f"Built GLOBAL_REMOTE shards rss_mb={_rss_mb():.1f}")
    except Exception as exc:
        print(f"Warning: failed to build GLOBAL_REMOTE shards: {exc}", flush=True)

    try:
        tmp_json.unlink(missing_ok=True)
    except Exception:
        pass

    # _manifest.parquet lets the next run skip jobs that are already published.
    # Keep rows from untouched partitions (published but not re-fetched this run)
    # so the delta sync does not reprocess them next time.
    processed_keys = {(c, cat) for (c, cat, _i, _d) in partition_sources}
    for name in (repo_files or []):
        parts = name.split("/")
        if len(parts) != 3 or parts[2] != "index.parquet":
            continue
        cc, category = parts[0], parts[1]
        if (cc, category) in processed_keys:
            continue
        index_path = try_download(name)
        if not index_path:
            continue
        try:
            names = [d[0] for d in con.execute(
                "SELECT * FROM read_parquet(?) LIMIT 0", [index_path]
            ).description]
            src_expr = "COALESCE(source_id, 'unknown')" if "source_id" in names else "'unknown'"
            fam_expr = "COALESCE(career_family, 'unknown')" if "career_family" in names else "'unknown'"
            url_expr = "COALESCE(apply_url, '')" if "apply_url" in names else "''"
            desc_path = try_download(f"{cc}/{category}/descriptions.parquet")
            parse_status_expr = (
                "COALESCE(NULLIF(CAST(parse_status AS VARCHAR), ''), 'unparsed')"
                if "parse_status" in names else "'unparsed'"
            )
            required_skills_expr = (
                "COALESCE(NULLIF(CAST(required_skills_json AS VARCHAR), ''), '[]')"
                if "required_skills_json" in names else "'[]'"
            )
            if desc_path:
                rows = con.execute(
                    f"SELECT i.job_id, i.country, i.category, CAST(i.posted_at AS VARCHAR), "
                    f"{src_expr.replace('source_id','i.source_id') if False else src_expr}, "
                    f"{fam_expr.replace('career_family','i.career_family') if False else fam_expr}, "
                    f"COALESCE(TRIM(CAST({url_expr.replace('apply_url','i.apply_url') if False else url_expr} AS VARCHAR)), '') <> '', "
                    f"COALESCE(d.has_desc, FALSE), "
                    f"{parse_status_expr.replace('parse_status', 'i.parse_status') if False else parse_status_expr}, "
                    f"{required_skills_expr.replace('required_skills_json', 'i.required_skills_json') if False else required_skills_expr} "
                    f"FROM read_parquet(?) i "
                    f"LEFT JOIN (SELECT job_id, MAX(CASE WHEN COALESCE(TRIM(CAST(description_text AS VARCHAR)), '') <> '' THEN 1 ELSE 0 END) AS has_desc FROM read_parquet(?) GROUP BY 1) d "
                    f"ON CAST(i.job_id AS VARCHAR) = CAST(d.job_id AS VARCHAR)",
                    [index_path, desc_path],
                ).fetchall()
            else:
                rows = con.execute(
                    f"SELECT job_id, country, category, CAST(posted_at AS VARCHAR), "
                    f"{src_expr}, {fam_expr}, "
                    f"COALESCE(TRIM(CAST({url_expr} AS VARCHAR)), '') <> '', FALSE, "
                    f"{parse_status_expr}, {required_skills_expr} "
                    f"FROM read_parquet(?)",
                    [index_path],
                ).fetchall()
            manifest_rows.extend(rows)
        except Exception:
            pass
    # Dedupe manifest rows by job_id.
    for _row in manifest_rows:
        assert len(_row) == 10, f"manifest row has {len(_row)} columns: {_row}"
    _seen = set()
    _deduped = []
    for _row in manifest_rows:
        _jid = str(_row[0])
        if _jid in _seen:
            continue
        _seen.add(_jid)
        _deduped.append(_row)
    manifest_rows = _deduped
    try:
        con.execute(
            "CREATE TABLE manifest (job_id VARCHAR, country VARCHAR, category VARCHAR, "
            "posted_at VARCHAR, source_id VARCHAR, career_family VARCHAR, "
            "has_apply_url BOOLEAN, has_description BOOLEAN, "
            "parse_status VARCHAR, required_skills_json VARCHAR)"
        )
        if manifest_rows:
            con.executemany(
                "INSERT INTO manifest VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", manifest_rows
            )
        con.execute(
            "COPY (SELECT * FROM manifest) TO ? (FORMAT PARQUET, COMPRESSION ZSTD)",
            [str(out_root / "_manifest.parquet")],
        )
        write_sync_manifest(manifest_rows, source_manifests, len(partitions), out_root)
    except Exception as exc:
        print(f"Warning: failed to write _manifest.parquet: {exc}", flush=True)

    total = con.execute("SELECT COUNT(*) FROM active").fetchone()[0]
    print(f"Prepared {total} active jobs into {out_root} ({len(partitions)} partitions)", flush=True)

    # Emit a health JSON summary.
    try:
        health_path = Path(args.health_json) if getattr(args, "health_json", None) else (out_root / "health.json")
        health_path.parent.mkdir(parents=True, exist_ok=True)
        health_summary = {
            "generated_at": datetime.now(timezone.utc).isoformat(),
            "dataset": REPO_ID,
            "records_active": int(total),
            "records_quarantined": int(quarantined_count),
            "quarantined_by_source": quarantined_by_source,
            "partitions": len(partitions),
            "dry_run": bool(args.dry_run),
        }
        health_path.write_text(json.dumps(health_summary, indent=2, ensure_ascii=False), encoding="utf-8")
        print(f"Wrote health summary to {health_path}", flush=True)
    except Exception as exc:
        print(f"Warning: health JSON write failed: {exc}", flush=True)

    if args.dry_run:
        print("Dry run: skipping Hugging Face upload.", flush=True)
        try:
            con.close()
        except Exception:
            pass
        shutil.rmtree(duckdb_work_dir, ignore_errors=True)
        return

    if not any_changed:
        # Edge shards are cheap and can change layout (the countries/ and
        # regions/ trees) even when no Parquet partition changed. Refresh them
        # anyway; upload_folder only commits files whose bytes changed, so an
        # unchanged run is effectively a no-op.
        print("No Parquet partitions changed; refreshing published edge shards only.", flush=True)

    token = os.environ.get("HF_TOKEN")
    if not token:
        if any_changed:
            raise RuntimeError("HF_TOKEN environment variable is required")
        print("HF_TOKEN not set; skipping edge-shard refresh.", flush=True)
        return

    _log(f"HF upload start rss_mb={_rss_mb():.1f} folder={out_root}")
    api = HfApi(token=token)
    _log("HF create_repo start")
    api.create_repo(REPO_ID, repo_type="dataset", private=False, exist_ok=True)
    _log("HF create_repo done")
    api.upload_folder(
        folder_path=str(out_root),
        repo_id=REPO_ID,
        repo_type="dataset",
        commit_message="Sync active jobs",
    )
    _log(f"HF upload done rss_mb={_rss_mb():.1f}")
    print(f"Uploaded partitioned dataset from {out_root}", flush=True)
    # Release unpacked shard/parquet files now that they have been pushed.
    try:
        shutil.rmtree(out_root, ignore_errors=True)
    except Exception:
        pass
    try:
        con.close()
    except Exception:
        pass
    shutil.rmtree(duckdb_work_dir, ignore_errors=True)


if __name__ == "__main__":
    main()
