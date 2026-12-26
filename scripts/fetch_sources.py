#!/usr/bin/env python3
"""Fetch normalized job records from multiple sources for a region."""

import argparse
import asyncio
import contextvars
import csv
import hashlib
import inspect
import io
import json
import os
import re
import sys
import time
import xml.etree.ElementTree as ET
from datetime import datetime, date, timedelta, timezone
from pathlib import Path
from typing import Any, Dict, List

import httpx
from bs4 import BeautifulSoup
from urllib.parse import parse_qsl, quote_plus, urlencode, urljoin, urlparse, urlunparse

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import career_taxonomy  # noqa: E402
import source_runtime  # noqa: E402
import html_text  # noqa: E402
from source_runtime import (  # noqa: E402
    BLOCKED_EXTERNAL,
    DISABLED,
    EMPTY_VALID,
    FAILED,
    SKIPPED_CONFIGURATION,
    SKIPPED_RATE_LIMIT,
    SUCCESS,
    SUCCESS_WITH_WARNINGS,
    SourceRun,
    request_with_retry,
)

REGIONS_PATH = ROOT / "data" / "regions.json"
SLUGS_PATH = ROOT / "data" / "company_slugs.json"
DISCOVERED_PATH = ROOT / "data" / "discovered_boards.json"
VERIFIED_BOARDS_PATH = ROOT / "data" / "verified_boards.json"
COUNTRY_REGISTRY_PATH = ROOT / "data" / "country_registry.json"
STAPPLY_URL = "https://storage.stapply.ai/jobs/v1/all.parquet"

ATS_CONCURRENCY = 20
SUPPORTED_ATS_TYPES = {
    "greenhouse", "lever", "ashby", "smartrecruiters", "workable",
    "workday", "personio", "recruitee", "bamboohr",
}
VERIFICATION_MAX_AGE_DAYS = int(os.environ.get("VERIFICATION_MAX_AGE_DAYS", "14"))
CURRENT_SOURCE_RUN: contextvars.ContextVar = contextvars.ContextVar("current_source_run", default=None)

COUNTRY_NAME_TO_ISO = {
    "united states": "US", "usa": "US", "u.s.": "US", "united kingdom": "GB", "uk": "GB",
    "canada": "CA", "australia": "AU", "india": "IN", "germany": "DE", "austria": "AT",
    "switzerland": "CH", "france": "FR", "spain": "ES", "italy": "IT", "netherlands": "NL",
    "belgium": "BE", "ireland": "IE", "poland": "PL", "portugal": "PT", "sweden": "SE",
    "norway": "NO", "denmark": "DK", "finland": "FI", "brazil": "BR", "mexico": "MX",
    "japan": "JP", "china": "CN", "singapore": "SG", "south korea": "KR",
    "qatar": "QA", "doha": "QA",
    "united arab emirates": "AE", "uae": "AE", "dubai": "AE", "abu dhabi": "AE",
    "saudi arabia": "SA", "ksa": "SA", "riyadh": "SA", "jeddah": "SA",
    "bahrain": "BH", "manama": "BH", "kuwait": "KW", "oman": "OM", "muscat": "OM",
    "jordan": "JO", "pakistan": "PK", "islamabad": "PK", "lahore": "PK", "karachi": "PK",
    "south africa": "ZA", "nigeria": "NG", "kenya": "KE", "egypt": "EG", "turkey": "TR",
    "remote": "GLOBAL_REMOTE", "anywhere": "GLOBAL_REMOTE", "worldwide": "GLOBAL_REMOTE",
    "global": "GLOBAL_REMOTE", "global remote": "GLOBAL_REMOTE", "global_remote": "GLOBAL_REMOTE",
}


_STRIP_PARAMS = {
    "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
    "gh_src", "ref", "source",
}


def clean_apply_url(url: str) -> str:
    s = (url or "").strip()
    if not s:
        return ""
    try:
        p = urlparse(s)
        qs = [(k, v) for k, v in parse_qsl(p.query) if k.lower() not in _STRIP_PARAMS]
        return urlunparse((p.scheme, p.netloc, p.path.rstrip("/"), p.params, urlencode(qs), ""))
    except Exception:
        return s


def infer_country_from_location(location):
    if not location:
        return None
    low = str(location).lower()
    for name, iso in sorted(COUNTRY_NAME_TO_ISO.items(), key=lambda kv: -len(kv[0])):
        if re.search(rf"\b{re.escape(name)}\b", low):
            return iso
    return None


def normalize_country(value):
    if value is None:
        return None
    if isinstance(value, str):
        v = value.strip()
        if not v:
            return None
        if len(v) == 2 and v.isalpha():
            return v.upper()
        low = v.lower()
        if low in COUNTRY_NAME_TO_ISO:
            return COUNTRY_NAME_TO_ISO[low]
        return infer_country_from_location(v)
    if isinstance(value, dict):
        for key in ("iso", "code", "country_code", "alpha2", "iso2"):
            if value.get(key):
                return str(value[key]).upper()
        for key in ("name", "country", "country_name"):
            if value.get(key):
                return normalize_country(value.get(key))
    if isinstance(value, list) and value:
        return normalize_country(value[0])
    return None


def normalize_date(value):
    if value is None:
        return None
    if isinstance(value, (datetime, date)):
        return value.date().isoformat() if isinstance(value, datetime) else value.isoformat()
    if isinstance(value, (int, float)):
        try:
            return datetime.utcfromtimestamp(value / (1000 if value > 10**12 else 1)).date().isoformat()
        except Exception:
            return None
    s = str(value).strip()
    if not s:
        return None
    # handle ISO already
    try:
        from dateutil import parser as dparser
        return dparser.parse(s).date().isoformat()
    except Exception:
        pass
    for fmt in ("%Y-%m-%d", "%Y/%m/%d", "%d-%m-%Y", "%m/%d/%Y", "%B %d, %Y", "%b %d, %Y"):
        try:
            return datetime.strptime(s, fmt).date().isoformat()
        except ValueError:
            continue
    return None


def to_bool(value):
    if isinstance(value, bool):
        return value
    if value is None:
        return False
    s = str(value).strip().lower()
    return s in ("true", "1", "yes", "remote", "anywhere")


def to_float(value):
    if value is None:
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


QUOTE_PAIRS = {"\"": "\"", "'": "'", "“": "”", "‘": "’"}


def clean_text(value: Any) -> str:
    """Trim, drop wrapping quotes and collapse whitespace."""
    if not isinstance(value, str):
        return "" if value is None else str(value).strip()
    s = " ".join(value.split())
    while len(s) >= 2 and s[0] in QUOTE_PAIRS and s[-1] == QUOTE_PAIRS[s[0]]:
        s = " ".join(s[1:-1].split())
    return s


def clean_company(name: str, apply_url: str = "") -> str:
    s = clean_text(name)
    if not s or s.lower() in {"unknown", "unspecified", "confidential", "n/a"}:
        try:
            host = urlparse(apply_url).netloc.lower().removeprefix("www.")
            if host:
                return host.split(".")[0].capitalize()
        except Exception:
            pass
        return ""
    return s


def resolve_country(raw_country: Any, location: str, remote: bool, apply_url: str = "", country_hint: str | None = None) -> str:
    cc = normalize_country(raw_country)
    loc_low = (location or "").lower()
    if cc == "GL" and not ("greenland" in loc_low or "nuuk" in loc_low or ".gl/" in (apply_url or "").lower()):
        cc = None
    if not cc:
        cc = infer_country_from_location(location)
    if not cc and country_hint:
        cc = normalize_country(country_hint) or str(country_hint).strip().upper()
    if not cc:
        return "GLOBAL_REMOTE" if remote else "UNKNOWN"
    return cc


def normalize_job_id(value: Any) -> str:
    """Normalize an upstream job identifier without inventing one."""
    if value is None:
        return ""
    return re.sub(r"\s+", "", str(value).strip())


PUBLISHED_INDEX_FIELDS = [
    "job_id", "title", "company", "country", "category", "location", "remote",
    "salary_min", "salary_max", "posted_at", "closing_date", "apply_url",
    "skills_tags", "region", "remote_scope", "source_id", "source_name",
    "source_url", "source_job_id", "country_code", "career_family",
]


def _normalize_hash_value(value):
    if value is None:
        return ""
    if isinstance(value, str):
        return re.sub(r"\s+", " ", value.strip())
    return value


def compute_content_hash(*args, **kwargs) -> str:
    # Backwards-compatible: compute_content_hash(company, title, country, location, description)
    if len(args) == 1 and isinstance(args[0], dict):
        rec = dict(args[0])
    elif kwargs.get("record") is not None:
        rec = dict(kwargs.pop("record"))
    elif args or any(k in kwargs for k in ("company", "title", "country")):
        company = args[0] if len(args) > 0 else kwargs.get("company", "")
        title = args[1] if len(args) > 1 else kwargs.get("title", "")
        country = args[2] if len(args) > 2 else kwargs.get("country", "")
        location = args[3] if len(args) > 3 else kwargs.get("location", "")
        description = args[4] if len(args) > 4 else kwargs.get("description", kwargs.get("description_text", ""))
        rec = {
            "company": company,
            "title": title,
            "country": country,
            "location": location,
            "description_text": description,
        }
    else:
        rec = dict(kwargs)

    # Map legacy 'description' to description_text for coverage, but published
    # index fields are the canonical payload.
    if "description" in rec and "description_text" not in rec:
        rec["description_text"] = rec.pop("description")

    payload_obj = {}
    for field in PUBLISHED_INDEX_FIELDS:
        if field in rec:
            payload_obj[field] = _normalize_hash_value(rec.get(field))
    # Keep description coverage for shard-level change detection as an extra.
    if "description_text" in rec:
        payload_obj["description_text"] = _normalize_hash_value(rec.get("description_text"))[:2000]
    # If no published fields were present (legacy callers), fall back to the
    # original five-field payload so the hash stays populated.
    if not payload_obj:
        payload_obj = {
            "company": _normalize_hash_value(rec.get("company", "")),
            "title": _normalize_hash_value(rec.get("title", "")),
            "country": _normalize_hash_value(rec.get("country", "")),
            "location": _normalize_hash_value(rec.get("location", "")),
            "description_text": _normalize_hash_value(rec.get("description_text", rec.get("description", "")))[:2000],
        }
    serialized = json.dumps(payload_obj, sort_keys=True, separators=(",", ":"), default=str)
    return hashlib.sha256(serialized.encode("utf-8")).hexdigest()


def compute_dedup_key(source: str, source_job_id: str, apply_url: str, content_hash: str) -> str:
    if source_job_id:
        return hashlib.sha256(f"{source}:{source_job_id}".encode("utf-8")).hexdigest()[:32]
    if apply_url:
        return hashlib.sha256(apply_url.encode("utf-8")).hexdigest()[:32]
    return content_hash[:32]


def normalize_record(rec: Dict[str, Any], source: str) -> Dict[str, Any]:
    apply_url = clean_apply_url(
        rec.get("apply_url") or rec.get("url") or rec.get("absolute_url") or rec.get("hostedUrl") or rec.get("jobUrl") or ""
    )
    title = clean_text(rec.get("title") or rec.get("job_title") or "")
    raw_job_id = normalize_job_id(rec.get("job_id") or rec.get("id") or rec.get("global_id") or rec.get("uuid"))
    job_id = raw_job_id or hashlib.md5(f"{apply_url}|{title}".encode()).hexdigest()
    location = clean_text(rec.get("location") or rec.get("location_name") or "")
    remote = to_bool(rec.get("remote") if rec.get("remote") is not None else rec.get("is_remote"))
    raw_country = rec.get("country") or rec.get("country_iso") or rec.get("country_code") or rec.get("location_country")
    country = resolve_country(raw_country, location, remote, apply_url, rec.get("country_hint"))
    source_job_id = str(rec.get("source_job_id") or raw_job_id or job_id)
    company = clean_company(rec.get("company") or rec.get("company_name") or rec.get("employer") or "", apply_url)
    description = rec.get("description") or rec.get("description_text") or rec.get("descriptionPlain") or ""
    try:
        description = html_text.html_to_markdown(description)
    except Exception:
        description = " ".join(str(description).split())
    now = datetime.now(timezone.utc).isoformat()
    first_seen = rec.get("first_seen_at") or normalize_date(rec.get("posted_at") or rec.get("date") or rec.get("published_at")) or now
    record = {
        "job_id": str(job_id),
        "source_job_id": source_job_id,
        "title": title,
        "company": company,
        "country": country,
        "country_code": country,
        "category": rec.get("category") or rec.get("job_category") or "",
        "career_family": rec.get("career_family") or "",
        "location": location,
        "remote": remote,
        "work_mode": "remote" if remote else (rec.get("work_mode") or "unknown"),
        "description_text": description,
        "salary_min": to_float(rec.get("salary_min")),
        "salary_max": to_float(rec.get("salary_max")),
        "salary_currency": rec.get("salary_currency") or rec.get("currency"),
        "posted_at": normalize_date(rec.get("posted_at") or rec.get("date") or rec.get("published_at") or rec.get("created_at") or rec.get("releasedDate")),
        "closing_date": normalize_date(rec.get("closing_date") or rec.get("application_deadline") or rec.get("deadline")),
        "apply_url": apply_url,
        "source_url": apply_url,
        "source": source,
        "source_id": source,
        "source_name": rec.get("source_name") or source,
        "first_seen_at": first_seen,
        "last_seen_at": now,
        "ingested_at": now,
        "collected_at": now,
        "content_hash": None,
        "deduplication_key": None,
        "visa_sponsorship_status": "unknown",
        "work_authorization_evidence": [],
    }
    _content_hash = compute_content_hash(record)
    record["content_hash"] = _content_hash
    record["deduplication_key"] = compute_dedup_key(source, source_job_id, apply_url, _content_hash)
    return record


def load_regions():
    return json.loads(REGIONS_PATH.read_text(encoding="utf-8"))


def _extract_slug_entries(values):
    entries = []
    for v in values:
        if isinstance(v, dict) and v.get("slug"):
            entries.append((str(v["slug"]).strip(), v.get("country_hint")))
        elif isinstance(v, str) and v.strip():
            entries.append((v.strip(), None))
    return entries


SLUG_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$")
WORKDAY_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,99}\|wd\d+\|[A-Za-z0-9][A-Za-z0-9._-]{0,99}$")

_LAST_SLUG_LOAD_INFO: dict[str, Any] = {}


def validate_ats(ats: Any) -> bool:
    return str(ats or "").strip().lower() in SUPPORTED_ATS_TYPES


def validate_slug(ats: str, slug: Any) -> bool:
    value = str(slug or "").strip()
    if not value:
        return False
    if ats == "workday":
        return bool(WORKDAY_RE.match(value))
    return bool(SLUG_RE.match(value))


def _parse_iso_datetime(value: Any) -> datetime | None:
    if not value:
        return None
    s = str(value).strip()
    if not s:
        return None
    try:
        if re.fullmatch(r"\d{4}-\d{2}-\d{2}", s):
            return datetime.fromisoformat(s).replace(tzinfo=timezone.utc)
        dt = datetime.fromisoformat(s.replace("Z", "+00:00"))
        return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)
    except ValueError:
        return None


def evaluate_verification_file(
    path: Path | str | None = None,
    *,
    now: datetime | None = None,
    max_age_days: int | None = None,
) -> dict[str, Any]:
    """Classify ``verified_boards.json`` into an explicit verification state.

    States: MISSING, INVALID_JSON, INVALID_SCHEMA, STALE, VALID_EMPTY,
    VALID_POPULATED.  Only VALID_POPULATED produces approved boards.
    """
    target = Path(path) if path else VERIFIED_BOARDS_PATH
    max_age = VERIFICATION_MAX_AGE_DAYS if max_age_days is None else max_age_days
    current = now or datetime.now(timezone.utc)
    info: dict[str, Any] = {
        "path": str(target),
        "status": "MISSING",
        "approved": [],
        "rejected": [],
        "raw_count": 0,
        "approved_count": 0,
        "rejected_count": 0,
        "reference_timestamp": None,
        "age_days": None,
        "message": "",
    }
    if not target.exists():
        info["message"] = "verification file does not exist"
        return info
    try:
        raw = json.loads(target.read_text(encoding="utf-8"))
    except (json.JSONDecodeError, UnicodeDecodeError, ValueError) as exc:
        info["status"] = "INVALID_JSON"
        info["message"] = f"verification file cannot be parsed: {exc}"
        return info
    except Exception as exc:  # unreadable file
        info["status"] = "INVALID_SCHEMA"
        info["message"] = f"verification file cannot be read: {exc}"
        return info

    generated_raw = None
    if isinstance(raw, dict):
        boards = raw.get("boards")
        generated_raw = raw.get("generated") or raw.get("generated_at")
    elif isinstance(raw, list):
        boards = raw
    else:
        boards = None
    if not isinstance(boards, list):
        info["status"] = "INVALID_SCHEMA"
        info["message"] = "verification file has no valid 'boards' list"
        return info
    info["raw_count"] = len(boards)

    approved: list[dict[str, Any]] = []
    rejected: list[dict[str, Any]] = []
    seen: set[tuple[str, str]] = set()
    latest_verified: datetime | None = None
    for index, item in enumerate(boards):
        if isinstance(item, str):
            item = {"ats": item.split(":", 1)[0] if ":" in item else "", "slug": item.split(":", 1)[1] if ":" in item else ""}
        if not isinstance(item, dict):
            rejected.append({"index": index, "reason": "malformed_entry"})
            continue
        ats = str(item.get("ats") or "").strip().lower()
        slug = str(item.get("slug") or "").strip()
        if not ats or not slug:
            rejected.append({"index": index, "ats": ats, "slug": slug, "reason": "missing_required_field"})
            continue
        if not validate_ats(ats):
            rejected.append({"index": index, "ats": ats, "slug": slug, "reason": "unsupported_ats"})
            continue
        if not validate_slug(ats, slug):
            rejected.append({"index": index, "ats": ats, "slug": slug, "reason": "malformed_slug"})
            continue
        if item.get("verified") is False:
            rejected.append({"index": index, "ats": ats, "slug": slug, "reason": "marked_unverified"})
            continue
        verified_at = item.get("verified_at") or item.get("last_verified_at")
        evidence = bool(item.get("verified") is True or verified_at or item.get("url"))
        if not evidence:
            rejected.append({"index": index, "ats": ats, "slug": slug, "reason": "no_verification_evidence"})
            continue
        key = (ats, slug.lower())
        if key in seen:
            rejected.append({"index": index, "ats": ats, "slug": slug, "reason": "duplicate_slug"})
            continue
        seen.add(key)
        dt = _parse_iso_datetime(verified_at)
        if dt and (latest_verified is None or dt > latest_verified):
            latest_verified = dt
        approved.append({"ats": ats, "slug": slug, "country_hint": item.get("country_hint")})

    reference = _parse_iso_datetime(generated_raw) or latest_verified
    info["approved"] = approved
    info["rejected"] = rejected
    info["approved_count"] = len(approved)
    info["rejected_count"] = len(rejected)
    if reference is None:
        info["status"] = "STALE"
        info["message"] = "verification file has no valid timestamp"
        return info
    if reference.tzinfo is None:
        reference = reference.replace(tzinfo=timezone.utc)
    age_days = (current - reference).total_seconds() / 86400.0
    info["reference_timestamp"] = reference.isoformat()
    info["age_days"] = round(age_days, 2)
    if age_days > max_age:
        info["status"] = "STALE"
        info["message"] = f"verification file is stale ({age_days:.1f} days old, max {max_age})"
        return info
    if not boards:
        info["status"] = "VALID_EMPTY"
        info["message"] = "verification file is valid and approves zero boards"
        return info
    if not approved:
        info["status"] = "INVALID_SCHEMA"
        info["message"] = "verification file contains no valid approved boards"
        return info
    info["status"] = "VALID_POPULATED"
    info["message"] = f"verification file is valid with {len(approved)} approved boards"
    return info


def load_slugs():
    """Return production board slugs with fail-closed verification handling.

    Approved boards come only from a valid, fresh ``verified_boards.json``
    (plus curated seeds in ``company_slugs.json`` when verification is
    VALID_POPULATED).  The other verification states never silently become a
    production board list:

    * MISSING / INVALID_JSON / INVALID_SCHEMA / STALE -> fail closed (zero
      boards) unless ``APPLYALLAI_ALLOW_DISCOVERED_FALLBACK=1`` explicitly
      enables the controlled fallback to discovered candidates.
    * VALID_EMPTY -> zero production boards, always.  Discovered candidates are
      never used as a replacement for a valid empty approval list.
    * VALID_POPULATED -> curated seeds + verified approved boards.

    Returns ``{ats: [(slug, country_hint), ...]}``.
    """
    global _LAST_SLUG_LOAD_INFO

    def _add_entries(target, ats, entries, stats):
        if not isinstance(entries, list):
            return
        bucket = target.setdefault(ats, [])
        seen = {item[0].lower() for item in bucket if isinstance(item, tuple) and item}
        for value in entries:
            hint = None
            slug_value = None
            if isinstance(value, dict):
                slug_value = value.get("slug")
                hint = value.get("country_hint")
            elif isinstance(value, str):
                slug_value = value
            slug_value = str(slug_value or "").strip()
            if not slug_value or not validate_ats(ats) or not validate_slug(ats, slug_value):
                stats["skipped_invalid"] += 1
                continue
            key = slug_value.lower()
            if key in seen:
                stats["skipped_duplicate"] += 1
                continue
            bucket.append((slug_value, hint))
            seen.add(key)
            stats["accepted"] += 1

    verification = evaluate_verification_file()
    verified_status = verification["status"]
    fallback_env = str(os.environ.get("APPLYALLAI_ALLOW_DISCOVERED_FALLBACK", "")).strip().lower()
    fallback_allowed = fallback_env in ("1", "true", "yes")

    normalised: dict[str, list] = {}
    seed_stats = {"accepted": 0, "skipped_duplicate": 0, "skipped_invalid": 0}
    discovered_stats = {"accepted": 0, "skipped_duplicate": 0, "skipped_invalid": 0}
    approved_stats = {"accepted": 0, "skipped_duplicate": 0, "skipped_invalid": 0}

    used_discovered_fallback = False
    if verified_status == "VALID_POPULATED":
        try:
            merged = json.loads(SLUGS_PATH.read_text(encoding="utf-8"))
        except Exception as exc:
            print(f"[slugs] unable to read {SLUGS_PATH}: {exc}")
            merged = {}
        if isinstance(merged, dict):
            for ats, values in merged.items():
                if validate_ats(ats):
                    _add_entries(normalised, str(ats).lower(), values if isinstance(values, list) else [], seed_stats)
                else:
                    print(f"[slugs] WARNING: skipping unsupported ATS type in curated seeds: {ats}")
        for entry in verification["approved"]:
            _add_entries(
                normalised,
                entry["ats"],
                [{"slug": entry["slug"], "country_hint": entry.get("country_hint")}],
                approved_stats,
            )
        print(
            "[slugs] verified boards loaded: "
            f"status={verified_status} approved={approved_stats['accepted']} duplicates={approved_stats['skipped_duplicate']} "
            f"invalid={approved_stats['skipped_invalid'] + verification['rejected_count']} "
            f"curated={seed_stats['accepted']}"
        )
    elif verified_status == "VALID_EMPTY":
        print(
            "[slugs] WARNING: verification file is valid but approves zero boards; "
            "production fetching will use zero ATS boards (discovered fallback refused)"
        )
    else:
        print(f"[slugs] WARNING: verification file is {verified_status}: {verification['message']}")
        if fallback_allowed and verified_status in ("MISSING", "INVALID_JSON", "INVALID_SCHEMA", "STALE"):
            used_discovered_fallback = True
            try:
                discovered = json.loads(DISCOVERED_PATH.read_text(encoding="utf-8"))
            except FileNotFoundError:
                discovered = {}
            except Exception as exc:
                print(f"[slugs] unable to read {DISCOVERED_PATH}: {exc}")
                discovered = {}
            if isinstance(discovered, dict):
                for ats, values in discovered.items():
                    if validate_ats(ats):
                        _add_entries(normalised, str(ats).lower(), values if isinstance(values, list) else [], discovered_stats)
            print(
                "[slugs] controlled fallback enabled by APPLYALLAI_ALLOW_DISCOVERED_FALLBACK: "
                f"discovered accepted={discovered_stats['accepted']}"
            )
        else:
            print("[slugs] fail closed: production ATS fetching will use zero boards")

    _LAST_SLUG_LOAD_INFO = {
        "verification_status": verified_status,
        "verification_message": verification["message"],
        "approved_count": verification["approved_count"],
        "rejected_count": verification["rejected_count"],
        "rejected_sample": verification["rejected"][:20],
        "curated_accepted": seed_stats["accepted"],
        "used_discovered_fallback": used_discovered_fallback,
        "discovered_fallback_allowed": fallback_allowed,
        "total_slugs": sum(len(v) for v in normalised.values()),
        "reference_timestamp": verification.get("reference_timestamp"),
        "age_days": verification.get("age_days"),
    }
    total = sum(len(v) for v in normalised.values())
    print(f"[slugs] total production slugs: {total} across {len(normalised)} ATS types")
    return normalised


def get_last_slug_info() -> dict[str, Any]:
    return dict(_LAST_SLUG_LOAD_INFO)


# ---------- Structured source helper ----------
def _finish_source(
    source_id: str,
    category: str,
    records: List[Dict[str, Any]],
    *,
    error: Any = None,
    http_status: int | None = None,
    country: str | None = None,
    region: str | None = None,
    discovered: int | None = None,
    rejected: int = 0,
    skipped: int = 0,
    warnings: List[str] | None = None,
    status: str | None = None,
    message: str | None = None,
) -> List[Dict[str, Any]]:
    """Record one structured source execution and return its records."""
    run = SourceRun(source_id, category=category, country=country, region=region)
    for w in warnings or []:
        run.warning(w)
    if rejected:
        run.reject(rejected)
    if skipped:
        run.skip(skipped)
    if http_status is not None:
        run.http(http_status)
    if status is not None:
        run._status = status
        if message:
            run._error_message = message
    if error is not None:
        if isinstance(error, BaseException):
            run.fail(error, http_status=http_status)
        else:
            run.fail(str(error))
    return run.finish(records, discovered=discovered)


def _http_status_from_exception(exc: BaseException) -> int | None:
    status = getattr(exc, "status_code", None)
    if isinstance(status, int):
        return status
    response = getattr(exc, "response", None)
    status = getattr(response, "status_code", None)
    if isinstance(status, int):
        return status
    match = re.search(r"HTTP[^0-9]{0,30}(\d{3})", str(exc))
    if match:
        return int(match.group(1))
    return None


# ---------- Stapply ----------
STAPPLY_COLUMNS = [
    "global_id", "title", "company", "location", "country_iso", "is_remote",
    "salary_min", "salary_max", "description", "posted_at",
    "application_deadline", "apply_url", "url",
]
STAPPLY_DESCRIPTION_MAX_CHARS = 50_000
_HTML_TAG_RE = re.compile(r"<[^>]+>")


def _clean_stapply_description(value: Any, max_chars: int = STAPPLY_DESCRIPTION_MAX_CHARS) -> str:
    """Strip markup and cap Stapply descriptions before writing fetched JSONL."""
    if value is None:
        return ""
    try:
        text = html_text.html_to_markdown(value, max_chars=max_chars)
    except Exception:
        text = str(value)
        if "<" in text and ">" in text:
            text = _HTML_TAG_RE.sub(" ", text)
        text = " ".join(text.split())
    return text[:max_chars]


def build_stapply_query(
    *,
    chunks: int = 1,
    chunk: int = 0,
    country_codes: List[str] | None = None,
    lookback_days: int = 3,
    available_columns: List[str] | None = None,
    source_url: str = STAPPLY_URL,
) -> tuple[str, list[Any]]:
    """Build a DuckDB-safe, deterministic Stapply sharding query.

    DuckDB does not allow window functions in a WHERE clause.  Sharding is done
    in a CTE with ``ROW_NUMBER() OVER (ORDER BY ...)`` and filtered in the
    outer query.  Ordering by the stable job key makes chunks deterministic,
    mutually exclusive and complete for a given snapshot.
    """
    chunks = int(chunks or 1)
    chunk = int(chunk or 0)
    if chunks < 1:
        raise ValueError("chunks must be >= 1")
    if chunk < 0 or chunk >= chunks:
        raise ValueError(f"chunk {chunk} is out of range for chunks={chunks}")
    cols = list(available_columns) if available_columns is not None else list(STAPPLY_COLUMNS)
    present = set(cols)
    select_parts = []
    for col in STAPPLY_COLUMNS:
        if col in present:
            select_parts.append(f'"{col}"')
        else:
            select_parts.append(f'CAST(NULL AS VARCHAR) AS "{col}"')
    base = f"SELECT {', '.join(select_parts)} FROM read_parquet('{source_url}') "
    conditions: list[str] = []
    params: list[Any] = []
    if country_codes:
        placeholders = ",".join(["?"] * len(country_codes))
        conditions.append(f"upper(country_iso) IN ({placeholders})")
        params.extend([str(c).upper() for c in country_codes])
    if lookback_days and lookback_days > 0:
        conditions.append(f"CAST(posted_at AS DATE) >= CURRENT_DATE - INTERVAL '{int(lookback_days)} days'")
    if conditions:
        base += " WHERE " + " AND ".join(conditions)
    if chunks > 1:
        query = (
            "WITH _filtered AS (" + base + "), "
            "_numbered AS (SELECT *, ROW_NUMBER() OVER ("
            "ORDER BY COALESCE(CAST(global_id AS VARCHAR), ''), "
            "COALESCE(CAST(apply_url AS VARCHAR), ''), COALESCE(CAST(url AS VARCHAR), ''), "
            "COALESCE(CAST(title AS VARCHAR), ''), COALESCE(CAST(company AS VARCHAR), '')"
            ") - 1 AS _rn FROM _filtered) "
            "SELECT * EXCLUDE (_rn) FROM _numbered WHERE _rn % ? = ?"
        )
        params = params + [chunks, chunk]
    else:
        query = base
    return query, params


def _shard_stapply_rows(records: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
    seen: set[str] = set()
    out: List[Dict[str, Any]] = []
    for rec in records:
        key = rec.get("deduplication_key") or rec.get("job_id")
        if key in seen:
            continue
        seen.add(key)
        out.append(rec)
    return out


def fetch_stapply(region_countries=None, chunk=0, chunks=1, lookback_days=3, country_filter=None, career_family="all", _attempt=1, _max_attempts=3):
    """Fetch the Stapply public parquet snapshot for one deterministic chunk."""
    run = SourceRun(
        "stapply",
        category="global_snapshot_parquet",
        country=country_filter,
        region="global_snapshot",
        metadata={"chunk": chunk, "chunks": chunks, "lookback_days": lookback_days, "career_family": career_family},
    )
    try:
        import duckdb
        chunks = int(chunks or 1)
        chunk = int(chunk or 0)
        if chunks < 1 or chunk < 0 or chunk >= chunks:
            run.fail(f"invalid chunk parameters chunk={chunk} chunks={chunks}")
            return run.finish([], discovered=0)
        try:
            family = career_taxonomy.normalize_family(career_family)
        except ValueError:
            family = "all"
        cutoff_date = None
        if lookback_days and int(lookback_days) > 0:
            cutoff_date = (
                datetime.now(timezone.utc).date() - timedelta(days=int(lookback_days))
            ).isoformat()
        con = duckdb.connect()
        con.execute("INSTALL httpfs; LOAD httpfs;")
        schema_rows = con.execute(
            f"DESCRIBE SELECT * FROM read_parquet('{STAPPLY_URL}')"
        ).fetchall()
        available = [str(row[0]) for row in schema_rows]
        missing_core = [c for c in ("global_id", "title") if c not in available]
        if not any(c in available for c in ("apply_url", "url")):
            missing_core.append("apply_url|url")
        if missing_core:
            run.fail(f"schema change: missing required columns {missing_core}")
            run._error_type = "schema_changed"
            return run.finish([], discovered=0)
        missing_optional = [c for c in STAPPLY_COLUMNS if c not in available]
        if missing_optional:
            run.warning(f"missing optional columns: {missing_optional}")
        country_codes = [country_filter] if country_filter else list(region_countries or [])
        query, params = build_stapply_query(
            chunks=chunks,
            chunk=chunk,
            country_codes=country_codes or None,
            lookback_days=lookback_days,
            available_columns=available,
            source_url=STAPPLY_URL,
        )
        res = con.execute(query, params)
        cols = [d[0] for d in res.description]
        out: List[Dict[str, Any]] = []
        seen: set[str] = set()
        discovered = accepted = rejected = duplicates = 0
        rejected_stale = rejected_family = 0
        while True:
            rows = res.fetchmany(5000)
            if not rows:
                break
            for row in rows:
                discovered += 1
                try:
                    rec = dict(zip(cols, row))
                    if not rec.get("title") or not str(rec.get("title")).strip():
                        run.reject()
                        rejected += 1
                        continue
                    if cutoff_date is not None:
                        dates = [
                            normalize_date(rec.get(field))
                            for field in ("posted_at", "updated_at", "source_updated_at")
                            if rec.get(field)
                        ]
                        dates = [d for d in dates if d]
                        if not dates or max(dates) < cutoff_date:
                            run.reject()
                            rejected += 1
                            rejected_stale += 1
                            continue
                    rec["description"] = _clean_stapply_description(rec.get("description"))
                    if not rec.get("country_iso"):
                        rec["country"] = "GLOBAL_REMOTE" if to_bool(rec.get("is_remote")) else None
                    else:
                        rec["country"] = rec.get("country_iso")
                    rec["remote"] = rec.get("is_remote")
                    rec["closing_date"] = rec.get("application_deadline")
                    rec["apply_url"] = rec.get("apply_url") or rec.get("url")
                    normalized = normalize_record(rec, "stapply")
                    if family != "all":
                        normalized = career_taxonomy.classify_record(normalized)
                        if normalized.get("career_family") != family:
                            run.reject()
                            rejected += 1
                            rejected_family += 1
                            continue
                    key = normalized.get("deduplication_key") or normalized.get("job_id")
                    if key in seen:
                        run.duplicate()
                        duplicates += 1
                        continue
                    seen.add(key)
                    out.append(normalized)
                    accepted += 1
                except Exception as rec_exc:  # malformed record: reject, do not abort chunk
                    run.reject()
                    rejected += 1
                    run.warning(f"malformed record rejected: {type(rec_exc).__name__}")
        run.http(200)
        result = run.finish(out, discovered=discovered)
        execution = source_runtime.get_executions()[-1]
        print(
            f"[stapply] chunk {chunk}/{chunks} status={execution['status']} "
            f"discovered={discovered} accepted={accepted} rejected={rejected} "
            f"rejected_stale={rejected_stale} rejected_family={rejected_family} duplicates={duplicates}",
            flush=True,
        )
        return result
    except Exception as e:
        status = _http_status_from_exception(e)
        if _attempt < _max_attempts:
            wait = min(2 ** (_attempt - 1), 8)
            print(
                f"[stapply] chunk {chunk}/{chunks} attempt {_attempt}/{_max_attempts} failed: "
                f"{type(e).__name__}: {str(e)[:200]}; retrying in {wait}s"
            )
            time.sleep(wait)
            return fetch_stapply(
                region_countries,
                chunk=chunk,
                chunks=chunks,
                lookback_days=lookback_days,
                country_filter=country_filter,
                career_family=career_family,
                _attempt=_attempt + 1,
                _max_attempts=_max_attempts,
            )
        run.fail(e, http_status=status)
        result = run.finish([], discovered=0)
        execution = source_runtime.get_executions()[-1]
        print(
            f"[stapply] chunk {chunk}/{chunks} status={execution['status']} error={execution['error_message']}"
        )
        return result


# ---------- ATS APIs ----------
def _note_ats_error(exc: BaseException) -> None:
    """Record an ATS board failure on the active source run."""
    run = CURRENT_SOURCE_RUN.get()
    if run is None:
        return
    status = _http_status_from_exception(exc)
    if status in (301, 302, 303, 307, 308):
        # Dead/redirected board: skip quietly instead of counting as an error.
        run.skip()
        return
    if status in (404, 410):
        key = str(status)
        run.skip()
    elif status == 403:
        key = "403"
        run.warning("http_403_access_denied")
        run.metadata["blocked"] = True
    elif status == 429:
        key = "429"
        run.warning("http_429_rate_limited")
        run.metadata["rate_limited"] = True
    elif status and status >= 500:
        key = "5xx"
        run.warning(f"http_{status}_server_error")
    elif "timeout" in f"{type(exc).__name__} {exc}".lower():
        key = "timeout"
        run.warning("timeout")
    else:
        key = "other"
        run.warning(f"error:{type(exc).__name__}")
    errors = run.metadata.setdefault("board_errors", {})
    errors[key] = errors.get(key, 0) + 1


async def _get(client, url, **kwargs):
    try:
        r = await client.get(url, timeout=30, **kwargs)
        r.raise_for_status()
        return r.json()
    except Exception as e:
        _note_ats_error(e)
        status = _http_status_from_exception(e)
        if status not in (301, 302, 303, 307, 308):
            print(f"[ats] {url} -> {e}")
        return None


async def fetch_greenhouse(entries):
    out = []
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://boards-api.greenhouse.io/v1/boards/{slug}/jobs?content=true")
            if not data:
                continue
            for j in data.get("jobs", []):
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": None,
                    "country_hint": hint,
                    "location": (j.get("location") or {}).get("name"),
                    "remote": "remote" in str(j.get("location", {}).get("name", "")).lower(),
                    "description_text": j.get("content"),
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("updated_at"),
                    "closing_date": None,
                    "apply_url": j.get("absolute_url"),
                }
                out.append(normalize_record(rec, "greenhouse"))
    return out


async def fetch_lever(entries):
    out = []
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://api.lever.co/v0/postings/{slug}?mode=json")
            if not data:
                continue
            items = data if isinstance(data, list) else data.get("data", [])
            for j in items:
                cats = j.get("categories") or {}
                created = j.get("createdAt")
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("text"),
                    "company": slug,
                    "country": None,
                    "country_hint": hint,
                    "location": cats.get("location"),
                    "remote": "remote" in str(cats.get("location", "")).lower(),
                    "description_text": j.get("descriptionPlain") or j.get("description"),
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": created,
                    "closing_date": None,
                    "apply_url": j.get("hostedUrl") or j.get("applyUrl"),
                }
                out.append(normalize_record(rec, "lever"))
    return out


async def fetch_ashby(entries):
    out = []
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://api.ashbyhq.com/posting-api/job-board/{slug}")
            if not data:
                continue
            for j in data.get("jobs", []) or []:
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": None,
                    "country_hint": hint,
                    "location": j.get("location"),
                    "remote": j.get("isRemote", False),
                    "description_text": j.get("descriptionHtml") or j.get("description"),
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("publishedDate"),
                    "closing_date": None,
                    "apply_url": j.get("jobUrl") or j.get("applyUrl"),
                }
                out.append(normalize_record(rec, "ashby"))
    return out


async def fetch_workable(entries):
    out = []
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://apply.workable.com/api/v3/accounts/{slug}/jobs")
            if not data:
                continue
            for j in data.get("jobs", []) or []:
                loc = j.get("location") or {}
                rec = {
                    "job_id": j.get("id") or j.get("shortcode"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": loc.get("country"),
                    "country_hint": hint,
                    "location": loc.get("location_str") or loc.get("city"),
                    "remote": to_bool(j.get("remote") or loc.get("remote")),
                    "description_text": j.get("description"),
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("published") or j.get("created_at"),
                    "closing_date": None,
                    "apply_url": j.get("url") or j.get("application_url"),
                }
                out.append(normalize_record(rec, "workable"))
    return out


SMARTRECRUITERS_DETAIL_CONCURRENCY = 8
SMARTRECRUITERS_DETAIL_TIMEOUT = 15


def _smartrecruiters_posting_url(
    company: str,
    job_id: Any,
    apply_url: Any = None,
    posting_url: Any = None,
) -> str:
    """Public posting URL: applyUrl/postingUrl from the detail payload, else the board URL."""
    for candidate in (apply_url, posting_url):
        cleaned = clean_apply_url(str(candidate or "").strip())
        if cleaned:
            return cleaned
    if company and job_id:
        return clean_apply_url(f"https://jobs.smartrecruiters.com/{company}/{job_id}")
    return ""


def _smartrecruiters_detail_url(slug: str, job: Dict[str, Any]) -> str:
    job_id = job.get("id")
    if not job_id:
        return ""
    return f"https://api.smartrecruiters.com/v1/companies/{slug}/postings/{job_id}"


def _smartrecruiters_description(detail: Dict[str, Any]) -> str:
    """Join the jobAd sections into Markdown so jd_cleaner can split requirements."""
    sections = (detail.get("jobAd") or {}).get("sections") or {}
    ordered = ("companyDescription", "jobDescription", "qualifications", "additionalInformation")
    keys = [key for key in ordered if key in sections]
    keys.extend(key for key in sections if key not in ordered)
    parts: List[str] = []
    for key in keys:
        section = sections.get(key)
        if isinstance(section, dict):
            title = str(section.get("title") or "").strip()
            text = str(section.get("text") or "").strip()
        else:
            title, text = "", str(section or "").strip()
        if not text:
            continue
        parts.append(f"## {title}\n{text}" if title else text)
    return "\n\n".join(parts)


async def _smartrecruiters_detail(
    client,
    url: str,
    sem: asyncio.Semaphore,
) -> Dict[str, Any] | None:
    """Fetch one posting detail with retry/timeout; a failure stays local to that job."""
    if not url:
        return None
    async with sem:
        try:
            r = await request_with_retry(
                client, "GET", url, timeout=SMARTRECRUITERS_DETAIL_TIMEOUT, max_attempts=2,
            )
            r.raise_for_status()
            data = r.json()
            return data if isinstance(data, dict) else None
        except Exception:
            return None


async def fetch_smartrecruiters(entries):
    out = []
    sem = asyncio.Semaphore(SMARTRECRUITERS_DETAIL_CONCURRENCY)
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://api.smartrecruiters.com/v1/companies/{slug}/postings")
            if not data:
                continue
            postings = data.get("content", []) or []
            details = await asyncio.gather(
                *(
                    _smartrecruiters_detail(client, _smartrecruiters_detail_url(slug, j), sem)
                    for j in postings
                ),
                return_exceptions=True,
            )
            for j, detail in zip(postings, details):
                d = detail if isinstance(detail, dict) else {}
                loc = d.get("location") or j.get("location") or {}
                company = (d.get("company") or {}).get("identifier") or (j.get("company") or {}).get("identifier") or slug
                job_id = d.get("id") or j.get("id")
                apply_url = _smartrecruiters_posting_url(
                    company,
                    job_id,
                    d.get("applyUrl"),
                    d.get("postingUrl"),
                )
                description = _smartrecruiters_description(d) or _smartrecruiters_description(j)
                rec = {
                    "job_id": job_id,
                    "title": d.get("name") or j.get("name"),
                    "company": slug,
                    "country": loc.get("country"),
                    "country_hint": hint,
                    "location": loc.get("city"),
                    "remote": to_bool(d.get("remote") if d.get("remote") is not None else j.get("remote")),
                    "description_text": description,
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": d.get("releasedDate") or j.get("releasedDate"),
                    "closing_date": None,
                    "apply_url": apply_url,
                }
                out.append(normalize_record(rec, "smartrecruiters"))
    return out


async def _gather_board_tasks(tasks, label):
    """Gather per-board coroutines, isolating failures to a single board."""
    results = await asyncio.gather(*tasks, return_exceptions=True)
    out = []
    for result in results:
        if isinstance(result, list):
            out.extend(result)
        elif isinstance(result, Exception):
            print(f"[{label}] {result}")
    return out


async def fetch_workday(entries):
    """Fetch Workday boards. Entries are ``tenant|wd|site`` strings."""
    out = []
    if not entries:
        return out
    sem = asyncio.Semaphore(ATS_CONCURRENCY)
    async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
        async def one(entry):
            raw_entry, hint = entry if isinstance(entry, tuple) else (entry, None)
            try:
                tenant, wd, site = str(raw_entry).split("|")
            except ValueError:
                return []
            if not tenant or not wd or not site:
                return []
            url = f"https://{tenant}.{wd}.myworkdayjobs.com/wday/cxs/{tenant}/{site}/jobs"
            async with sem:
                try:
                    r = await client.post(
                        url,
                        json={"limit": 20, "offset": 0},
                        timeout=30,
                    )
                    r.raise_for_status()
                    data = r.json()
                except Exception as exc:
                    print(f"[workday] {tenant}/{site} -> {exc}")
                    return []
            rows = []
            base = f"https://{tenant}.{wd}.myworkdayjobs.com/{site}"
            for j in data.get("jobPostings", []) or []:
                external_path = j.get("externalPath") or ""
                location = j.get("locationsText") or ""
                rec = {
                    "job_id": j.get("jobReqId") or j.get("id") or external_path,
                    "title": j.get("title"),
                    "company": tenant,
                    "country": None,
                    "country_hint": hint,
                    "location": location,
                    "remote": "remote" in str(location).lower(),
                    "description_text": "",
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("postedOn"),
                    "closing_date": None,
                    "apply_url": f"{base}{external_path}" if external_path else url,
                }
                rows.append(normalize_record(rec, "workday"))
            return rows

        out.extend(await _gather_board_tasks([one(e) for e in entries], "workday"))
    return out


async def fetch_personio(slugs):
    """Fetch Personio XML feeds (one <position> per job)."""
    out = []
    if not slugs:
        return out
    sem = asyncio.Semaphore(ATS_CONCURRENCY)
    async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
        async def one(entry):
            slug, hint = entry if isinstance(entry, tuple) else (entry, None)
            url = f"https://{slug}.jobs.personio.de/xml"
            async with sem:
                try:
                    r = await client.get(url, timeout=30)
                    r.raise_for_status()
                    root = ET.fromstring(r.content)
                except Exception as exc:
                    print(f"[personio] {slug} -> {exc}")
                    return []
            rows = []
            for pos in root.findall(".//position"):
                job_id = pos.findtext("id")
                title = pos.findtext("name") or pos.findtext("title")
                if not title:
                    continue
                office = pos.findtext("office") or ""
                rec = {
                    "job_id": job_id,
                    "title": title,
                    "company": slug,
                    "country": None,
                    "country_hint": hint,
                    "location": office,
                    "remote": "remote" in office.lower(),
                    "description_text": "",
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": pos.findtext("createdAt"),
                    "closing_date": None,
                    "apply_url": (
                        f"https://{slug}.jobs.personio.de/job/{job_id}"
                        if job_id
                        else f"https://{slug}.jobs.personio.de/"
                    ),
                }
                rows.append(normalize_record(rec, "personio"))
            return rows

        out.extend(await _gather_board_tasks([one(s) for s in slugs], "personio"))
    return out


async def fetch_recruitee(slugs):
    """Fetch Recruitee public offers API."""
    out = []
    if not slugs:
        return out
    sem = asyncio.Semaphore(ATS_CONCURRENCY)
    async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
        async def one(entry):
            slug, hint = entry if isinstance(entry, tuple) else (entry, None)
            async with sem:
                data = await _get(client, f"https://{slug}.recruitee.com/api/offers/")
            if not isinstance(data, dict):
                return []
            rows = []
            for j in data.get("offers", []) or []:
                location = j.get("location") or j.get("city") or ""
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": j.get("country_code") or j.get("country"),
                    "country_hint": hint,
                    "location": location,
                    "remote": to_bool(j.get("remote")) or "remote" in str(location).lower(),
                    "description_text": j.get("description") or j.get("requirements") or "",
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("published_at") or j.get("created_at"),
                    "closing_date": j.get("closing_at"),
                    "apply_url": j.get("careers_url") or j.get("careers_apply_url") or j.get("url"),
                }
                rows.append(normalize_record(rec, "recruitee"))
            return rows

        out.extend(await _gather_board_tasks([one(s) for s in slugs], "recruitee"))
    return out


async def fetch_bamboohr(slugs):
    """Fetch BambooHR public careers lists."""
    out = []
    if not slugs:
        return out
    sem = asyncio.Semaphore(ATS_CONCURRENCY)
    async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
        async def one(entry):
            slug, hint = entry if isinstance(entry, tuple) else (entry, None)
            async with sem:
                data = await _get(client, f"https://{slug}.bamboohr.com/careers/list")
            if not isinstance(data, dict):
                return []
            rows = []
            for j in data.get("result", []) or []:
                loc = j.get("location") or {}
                if isinstance(loc, dict):
                    parts = [loc.get("city"), loc.get("state"), loc.get("country")]
                    location = ", ".join(str(p) for p in parts if p)
                    country = loc.get("country")
                else:
                    location = str(loc)
                    country = None
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("jobOpeningName"),
                    "company": slug,
                    "country": country,
                    "country_hint": hint,
                    "location": location,
                    "remote": "remote" in location.lower(),
                    "description_text": j.get("jobDescription") or "",
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("datePosted"),
                    "closing_date": None,
                    "apply_url": j.get("jobOpeningShareUrl") or "",
                }
                rows.append(normalize_record(rec, "bamboohr"))
            return rows

        out.extend(await _gather_board_tasks([one(s) for s in slugs], "bamboohr"))
    return out


async def _run_ats_source(name: str, coro):
    """Run one ATS fetcher with a structured source result."""
    run = SourceRun(f"ats_{name}", category="employer_ats", metadata={})
    token = CURRENT_SOURCE_RUN.set(run)
    records: List[Dict[str, Any]] = []
    try:
        records = await coro
    except Exception as exc:  # fetch function itself failed
        run.fail(exc)
    finally:
        CURRENT_SOURCE_RUN.reset(token)
    records = records or []
    errors = run.metadata.get("board_errors") or {}
    if records:
        result = run.finish(records, discovered=len(records) + sum(errors.values()))
    else:
        if run._status is None and errors:
            if run.metadata.get("blocked"):
                run._status = BLOCKED_EXTERNAL
                run._error_type = "http_403_access_denied"
                run._error_message = "all ATS board requests blocked (403)"
            elif run.metadata.get("rate_limited"):
                run._status = SKIPPED_RATE_LIMIT
                run._error_type = "http_429_rate_limited"
                run._error_message = "ATS board requests rate limited (429)"
            elif any(k not in ("404", "410") for k in errors):
                run._status = FAILED
                run._error_type = "board_errors"
                run._error_message = f"ATS board errors: {errors}"
        result = run.finish([], discovered=sum(errors.values()))
    execution = source_runtime.get_executions()[-1]
    print(
        f"[ats:{name}] status={execution['status']} accepted={execution['records_accepted']} "
        f"skipped={execution['skipped']} errors={errors}"
    )
    return result


async def fetch_ats_all(slugs, chunk=0, chunks=1):
    """Fetch every ATS board, sliced across ``chunks`` so the global-snapshot
    matrix can poll thousands of boards in parallel without timing out."""
    def sliced(values):
        items = list(values or [])
        if chunks and chunks > 1:
            return items[chunk::chunks]
        return items

    specs = [
        ("greenhouse", fetch_greenhouse(sliced(slugs.get("greenhouse", [])))),
        ("lever", fetch_lever(sliced(slugs.get("lever", [])))),
        ("ashby", fetch_ashby(sliced(slugs.get("ashby", [])))),
        ("workable", fetch_workable(sliced(slugs.get("workable", [])))),
        ("smartrecruiters", fetch_smartrecruiters(sliced(slugs.get("smartrecruiters", [])))),
        ("workday", fetch_workday(sliced(slugs.get("workday", [])))),
        ("personio", fetch_personio(sliced(slugs.get("personio", [])))),
        ("recruitee", fetch_recruitee(sliced(slugs.get("recruitee", [])))),
        ("bamboohr", fetch_bamboohr(sliced(slugs.get("bamboohr", [])))),
    ]
    results = await asyncio.gather(
        *(_run_ats_source(name, coro) for name, coro in specs), return_exceptions=True
    )
    out: List[Dict[str, Any]] = []
    for result in results:
        if isinstance(result, list):
            out.extend(result)
        elif isinstance(result, Exception):
            print(f"[ats] {result}")
    return out


# ---------- JobSpy ----------
def fetch_jobspy(region_name, region_cfg, country_filter=None, search_terms=None):
    run = SourceRun("jobspy", category="public_job_board", region=region_name, country=country_filter)
    out: List[Dict[str, Any]] = []
    try:
        from jobspy import scrape_jobs
    except Exception as e:
        run.configure_missing(f"python-jobspy not installed: {e}")
        return run.finish([])
    import time as _t
    regions = load_regions()
    country_boards = regions.get("country_boards", {})
    default_boards = regions.get("default_country_boards", ["indeed", "linkedin"])
    delay = regions.get("jobspy_delay_seconds", 2)
    skip = set(regions.get("skip_jobspy_countries", []))
    if search_terms:
        search_term = str(search_terms[0])
    else:
        terms = ["software", "data", "finance", "sales", "engineer", "healthcare"]
        search_term = terms[int(_t.time() // 21600) % len(terms)]
    countries = list(region_cfg.get("countries", []))
    if country_filter:
        countries = [country_filter.upper()] if country_filter.upper() in {str(c).upper() for c in countries} else [country_filter.upper()]
    countries = [c for c in countries if c not in skip]
    if not countries:
        run._status = SKIPPED_CONFIGURATION
        run._error_message = "all requested countries are excluded from JobSpy by configuration"
        return run.finish([])
    country_names = regions.get("jobspy_country_indeed", {})
    attempts = 0
    errors: list[str] = []
    for country in countries:
        boards = country_boards.get(country, default_boards)
        boards = [b for b in boards if b in (region_cfg.get("jobspy_boards") or boards)]
        if not boards:
            boards = default_boards
        indeed_country = country_names.get(country)
        location_query = indeed_country or country
        for board in boards:
            attempts += 1
            try:
                kwargs = dict(
                    site_name=[board],
                    search_term=search_term,
                    location=location_query,
                    results_wanted=40,
                    hours_old=24,
                    country_indeed=indeed_country,
                )
                df = scrape_jobs(**{k: v for k, v in kwargs.items() if v is not None})
                if df is None or len(df) == 0:
                    continue
                for _, row in df.iterrows():
                    rec = {
                        "job_id": row.get("id") if "id" in df.columns else None,
                        "title": row.get("title"),
                        "company": row.get("company"),
                        "country": country,
                        "location": row.get("location"),
                        "remote": row.get("is_remote") if "is_remote" in df.columns else row.get("remote"),
                        "description_text": row.get("description"),
                        "salary_min": row.get("min_amount"),
                        "salary_max": row.get("max_amount"),
                        "posted_at": row.get("date_posted"),
                        "closing_date": None,
                        "apply_url": row.get("job_url"),
                    }
                    if row.get("currency") if "currency" in df.columns else None:
                        rec["salary_currency"] = row.get("currency")
                    out.append(normalize_record(rec, f"jobspy:{board}"))
                _t.sleep(delay)
            except Exception as e:
                errors.append(f"{board}/{country}: {type(e).__name__}")
                run.warning(f"{board}/{country} failed: {type(e).__name__}")
                print(f"[jobspy] {board}/{country} failed: {e}")
                continue
    if not out and errors and len(errors) >= attempts:
        run.fail(f"all {attempts} JobSpy board attempts failed: {errors[:3]}")
    run.http(200)
    return run.finish(out, discovered=len(out) + len(errors))


# ---------- Portals ----------
async def fetch_remotive(search_terms=None):
    out = []
    r = None
    try:
        params = {"search": str(search_terms[0])} if search_terms else None
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(client, "GET", "https://remotive.com/api/remote-jobs", params=params, timeout=30)
            r.raise_for_status()
            data = r.json()
        for j in data.get("jobs", []):
            rec = {
                "job_id": j.get("id"),
                "title": j.get("title"),
                "company": j.get("company_name"),
                "country": "GLOBAL_REMOTE",
                "location": j.get("candidate_required_location"),
                "remote": True,
                "description_text": j.get("description"),
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("publication_date"),
                "closing_date": None,
                "apply_url": j.get("url"),
            }
            out.append(normalize_record(rec, "remotive"))
    except Exception as e:
        print(f"[remotive] error: {e}")
        return _finish_source("remotive", "public_feed", out, error=e, http_status=getattr(r, "status_code", None))
    return _finish_source("remotive", "public_feed", out, http_status=getattr(r, "status_code", None))


async def fetch_arbeitnow(search_terms=None):
    out = []
    r = None
    try:
        params = {"search": str(search_terms[0])} if search_terms else None
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(client, "GET", "https://www.arbeitnow.com/api/job-board-api", params=params, timeout=30)
            r.raise_for_status()
            data = r.json()
        for j in data.get("data", []):
            rec = {
                "job_id": j.get("slug"),
                "title": j.get("title"),
                "company": j.get("company_name"),
                "country": "DE",
                "location": j.get("location"),
                "remote": j.get("remote", False),
                "description_text": j.get("description"),
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("created_at"),
                "closing_date": None,
                "apply_url": j.get("url"),
            }
            out.append(normalize_record(rec, "arbeitnow"))
    except Exception as e:
        print(f"[arbeitnow] error: {e}")
        return _finish_source("arbeitnow", "public_feed", out, error=e, http_status=getattr(r, "status_code", None))
    return _finish_source("arbeitnow", "public_feed", out, http_status=getattr(r, "status_code", None))


async def fetch_remoteok(search_terms=None):
    out = []
    r = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(client, "GET", "https://remoteok.com/api", timeout=30)
            r.raise_for_status()
            data = r.json()
        for j in data:
            if not isinstance(j, dict) or "id" not in j:
                continue
            rec = {
                "job_id": j.get("id"),
                "title": j.get("position"),
                "company": j.get("company"),
                "country": "GLOBAL_REMOTE",
                "location": j.get("location"),
                "remote": True,
                "description_text": j.get("description"),
                "salary_min": j.get("salary_min"),
                "salary_max": j.get("salary_max"),
                "posted_at": j.get("date"),
                "closing_date": None,
                "apply_url": j.get("url"),
            }
            out.append(normalize_record(rec, "remoteok"))
    except Exception as e:
        print(f"[remoteok] error: {e}")
        return _finish_source("remoteok", "public_feed", out, error=e, http_status=getattr(r, "status_code", None))
    return _finish_source("remoteok", "public_feed", out, http_status=getattr(r, "status_code", None))


async def fetch_weworkremotely_rss(search_terms=None):
    out = []
    r = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(client, "GET", "https://weworkremotely.com/remote-jobs.rss", timeout=30)
            r.raise_for_status()
            root = ET.fromstring(r.text)
        for item in root.findall(".//item"):
            title = item.findtext("title") or ""
            link = item.findtext("link") or ""
            desc = item.findtext("description") or ""
            pub = item.findtext("pubDate")
            rec = {
                "job_id": None,
                "title": title,
                "company": "",
                "country": "GLOBAL_REMOTE",
                "location": "Remote",
                "remote": True,
                "description_text": desc,
                "salary_min": None,
                "salary_max": None,
                "posted_at": pub,
                "closing_date": None,
                "apply_url": link,
            }
            out.append(normalize_record(rec, "weworkremotely"))
    except Exception as e:
        print(f"[weworkremotely] error: {e}")
        return _finish_source("weworkremotely", "public_feed", out, error=e, http_status=getattr(r, "status_code", None))
    return _finish_source("weworkremotely", "public_feed", out, http_status=getattr(r, "status_code", None))


async def fetch_reliefweb(search_terms=None):
    out = []
    appname = os.environ.get("RELIEFWEB_APPNAME") or "applyallai"
    r = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            for offset in range(0, 1000, 100):
                url = f"https://api.reliefweb.int/v2/jobs?appname={appname}&limit=100&offset={offset}"
                r = await request_with_retry(client, "GET", url, timeout=30)
                r.raise_for_status()
                data = r.json()
                page = data.get("data", []) or []
                if not page:
                    break
                for j in page:
                    f = j.get("fields", {}) or {}
                    countries = f.get("country") or []
                    country = None
                    if isinstance(countries, list) and countries:
                        c0 = countries[0] or {}
                        country = c0.get("iso2") or c0.get("name") or c0.get("iso3")
                    rec = {
                        "job_id": j.get("id"),
                        "title": f.get("title"),
                        "company": (f.get("source") or [{}])[0].get("name") if isinstance(f.get("source"), list) else f.get("source"),
                        "country": country,
                        "location": None,
                        "remote": False,
                        "description_text": f.get("body") or f.get("summary"),
                        "salary_min": None,
                        "salary_max": None,
                        "posted_at": (f.get("date") or {}).get("created"),
                        "closing_date": (f.get("date") or {}).get("closing"),
                        "apply_url": f.get("url"),
                    }
                    out.append(normalize_record(rec, "reliefweb"))
                if len(page) < 100:
                    break
    except Exception as e:
        print(f"[reliefweb] error: {e}")
        return _finish_source("reliefweb", "public_feed", out, error=e, http_status=getattr(r, "status_code", None))
    return _finish_source("reliefweb", "public_feed", out, http_status=getattr(r, "status_code", None))


async def fetch_usajobs(search_terms=None):
    """Fetch USAJOBS public API with pagination and keyword search.

    Requires USAJOBS_API_KEY and USAJOBS_USER_AGENT. Missing credentials are
    reported as SKIPPED_CONFIGURATION, never as a silent empty success.
    """
    out = []
    run = SourceRun("usajobs", category="government_api", country="US")
    key = os.environ.get("USAJOBS_API_KEY")
    user_agent = os.environ.get("USAJOBS_USER_AGENT")
    if not key or not user_agent:
        run.configure_missing("USAJOBS_API_KEY and USAJOBS_USER_AGENT are required")
        print("[usajobs] SKIPPED_CONFIGURATION: missing API credentials")
        return run.finish([])
    r = None
    try:
        headers = {
            "Authorization-Key": key,
            "User-Agent": user_agent,
            "Host": "data.usajobs.gov",
        }
        max_pages = 10  # safety cap (1000 results max at 100/page)
        async with httpx.AsyncClient(headers=headers, follow_redirects=True) as client:
            for page in range(1, max_pages + 1):
                params = {"ResultsPerPage": 100, "Page": page}
                if search_terms:
                    params["Keyword"] = str(search_terms[0])
                r = await request_with_retry(client, "GET", "https://data.usajobs.gov/api/Search", params=params, timeout=30)
                if r.status_code == 429:
                    print("[usajobs] rate limited (429); stopping pagination")
                    run.warning("http_429_rate_limited")
                    break
                r.raise_for_status()
                data = r.json() or {}
                sr = data.get("SearchResult", {}) or {}
                items = sr.get("SearchResultItems", []) or []
                if not items:
                    break
                for item in items:
                    d = item.get("MatchedObjectDescriptor", {}) or {}
                    locs = d.get("PositionLocation", []) or []
                    location = locs[0].get("LocationName") if locs else None
                    rem = (d.get("UserArea") or {}).get("Details", {}).get("TeleworkEligible")
                    rec = {
                        "job_id": d.get("PositionID"),
                        "title": d.get("PositionTitle"),
                        "company": d.get("OrganizationName"),
                        "country": "US",
                        "location": location,
                        "remote": bool(rem) if rem is not None else ("remote" in str(location or "").lower()),
                        "description_text": (d.get("UserArea") or {}).get("Details", {}).get("JobSummary"),
                        "salary_min": (d.get("PositionRemuneration") or [{}])[0].get("MinimumRange"),
                        "salary_max": (d.get("PositionRemuneration") or [{}])[0].get("MaximumRange"),
                        "posted_at": d.get("PublicationStartDate"),
                        "closing_date": d.get("ApplicationCloseDate"),
                        "apply_url": d.get("PositionURI"),
                    }
                    out.append(normalize_record(rec, "usajobs"))
                total = int(sr.get("SearchResultCountAll") or 0)
                if page * 100 >= total:
                    break
    except Exception as e:
        print(f"[usajobs] error: {e}")
        run.http(getattr(r, "status_code", None))
        run.fail(e, http_status=getattr(r, "status_code", None))
        return run.finish(out)
    run.http(getattr(r, "status_code", 200))
    return run.finish(out)


async def fetch_getonbrd(search_terms=None):
    out = []
    last_status = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            for cat in ("programming", "data-science-analytics", "design-ux", "sysadmin-devops-qa"):
                r = await request_with_retry(client, "GET", f"https://www.getonbrd.com/api/v0/categories/{cat}/jobs?per_page=100", timeout=30)
                last_status = r.status_code
                if r.status_code != 200:
                    continue
                for item in r.json().get("data", []):
                    attr = item.get("attributes", {})
                    countries = attr.get("countries") or []
                    rec = {
                        "job_id": f"getonbrd:{item.get('id')}",
                        "title": attr.get("title"),
                        "company": (attr.get("company") or {}).get("data", {}).get("attributes", {}).get("name", ""),
                        "country": countries[0] if countries else ("GLOBAL_REMOTE" if attr.get("remote") else "CL"),
                        "location": ", ".join(countries) or "LATAM",
                        "remote": bool(attr.get("remote")),
                        "description_text": attr.get("description", ""),
                        "salary_min": attr.get("min_salary"),
                        "salary_max": attr.get("max_salary"),
                        "posted_at": attr.get("published_at"),
                        "apply_url": (item.get("links") or {}).get("public_url", ""),
                    }
                    out.append(normalize_record(rec, "getonbrd"))
    except Exception as e:
        print(f"[getonbrd] error: {e}")
        return _finish_source("getonbrd", "public_feed", out, error=e, http_status=last_status)
    return _finish_source("getonbrd", "public_feed", out, http_status=last_status or 200)


async def fetch_portals(region_cfg, country_filter=None, search_terms=None):
    feeds = set(region_cfg.get("feeds", []))
    countries = {str(c).upper() for c in (region_cfg.get("countries", []) or [])}
    cf = (country_filter or "").strip().upper() or None
    out = []
    tasks = []
    if "remotive" in feeds:
        tasks.append(fetch_remotive(search_terms=search_terms))
    if "arbeitnow" in feeds:
        tasks.append(fetch_arbeitnow(search_terms=search_terms))
    if "remoteok" in feeds:
        tasks.append(fetch_remoteok(search_terms=search_terms))
    if "weworkremotely" in feeds:
        tasks.append(fetch_weworkremotely_rss(search_terms=search_terms))
    if "reliefweb" in feeds:
        tasks.append(fetch_reliefweb(search_terms=search_terms))
    if "getonbrd" in feeds:
        tasks.append(fetch_getonbrd(search_terms=search_terms))
    # USAJOBS must run in default US discovery paths (explicit feed or US region).
    # When a country filter excludes the US, do not request USAJOBS at all.
    usajobs_allowed = cf in (None, "US")
    if usajobs_allowed and ("usajobs" in feeds or "US" in countries):
        tasks.append(fetch_usajobs(search_terms=search_terms))
    results = await asyncio.gather(*tasks, return_exceptions=True)
    for r in results:
        if isinstance(r, list):
            out.extend(r)
        elif isinstance(r, Exception):
            print(f"[portals] unexpected exception: {r}")
    return out


# ---------- National / global public feeds ----------
async def fetch_arbeitsagentur(search_terms=None):
    """German Bundesagentur fuer Arbeit job board (public API key)."""
    out = []
    ref = None
    r = None
    try:
        headers = {
            "X-API-Key": "jobboerse-jobsuche",
            "User-Agent": "ApplyAllAI",
        }
        params = {"size": 100}
        if search_terms:
            params["was"] = str(search_terms[0])
        async with httpx.AsyncClient(headers=headers, follow_redirects=True) as client:
            r = await request_with_retry(
                client,
                "GET",
                "https://rest.arbeitsagentur.de/jobboerse/jobsuche-service/pc/v4/jobs",
                params=params,
                timeout=30,
            )
            r.raise_for_status()
            data = r.json()
        for j in data.get("stellenangebote", []) or []:
            if not isinstance(j, dict):
                continue
            ort = j.get("arbeitsort") or {}
            if not isinstance(ort, dict):
                ort = {}
            ref = j.get("refnr") or j.get("hashId")
            title = j.get("titel") or j.get("beruf")
            if not title:
                continue
            location = ort.get("ort") or ort.get("region") or ""
            apply_url = j.get("externeUrl")
            if not apply_url and ref:
                apply_url = f"https://www.arbeitsagentur.de/jobsuche/jobdetail/{ref}"
            rec = {
                "job_id": ref,
                "title": title,
                "company": j.get("arbeitgeber") or "",
                "country": "DE",
                "location": location,
                "remote": "remote" in str(location).lower()
                or "homeoffice" in str(j.get("arbeitszeit") or "").lower(),
                "description_text": j.get("stellenbeschreibung") or "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("aktuelleVeroeffentlichungsdatum")
                or j.get("veroeffentlichungsdatum"),
                "closing_date": None,
                "apply_url": apply_url or "",
            }
            out.append(normalize_record(rec, "arbeitsagentur"))
    except Exception as exc:
        print(f"[arbeitsagentur] error: {exc}")
        return _finish_source("arbeitsagentur", "government_api", out, error=exc, http_status=getattr(r, "status_code", None), country="DE")
    return _finish_source("arbeitsagentur", "government_api", out, http_status=getattr(r, "status_code", None), country="DE")


async def fetch_jobtech(search_terms=None):
    """Swedish JobTech Dev search API."""
    out = []
    r = None
    try:
        params = {"limit": 100}
        if search_terms:
            params["q"] = str(search_terms[0])
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(
                client,
                "GET",
                "https://jobsearch.api.jobtechdev.se/search",
                params=params,
                timeout=30,
            )
            r.raise_for_status()
            data = r.json()
        for h in data.get("hits", []) or []:
            addr = h.get("workplace_address") or {}
            if not isinstance(addr, dict):
                addr = {}
            country = addr.get("country_code")
            if not country:
                raw_country = str(addr.get("country") or "")
                if "sverige" in raw_country.lower() or "sweden" in raw_country.lower():
                    country = "SE"
                else:
                    country = raw_country or None
            if not country:
                country = "SE"
            desc = h.get("description") or {}
            application = h.get("application_details") or {}
            headline = h.get("headline")
            location = addr.get("municipality") or addr.get("region") or addr.get("country")
            rec = {
                "job_id": h.get("id"),
                "title": headline,
                "company": (h.get("employer") or {}).get("name"),
                "country": country,
                "location": location,
                "remote": "remote" in str(headline or "").lower()
                or "remote" in str(desc.get("text") or "").lower(),
                "description_text": desc.get("text") if isinstance(desc, dict) else "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": h.get("publication_date"),
                "closing_date": h.get("application_deadline"),
                "apply_url": application.get("url") or h.get("webpage_url"),
            }
            out.append(normalize_record(rec, "jobtech"))
    except Exception as exc:
        print(f"[jobtech] error: {exc}")
        return _finish_source("jobtech", "government_api", out, error=exc, http_status=getattr(r, "status_code", None), country="SE")
    return _finish_source("jobtech", "government_api", out, http_status=getattr(r, "status_code", None), country="SE")


async def fetch_mycareersfuture(search_terms=None):
    """Singapore MyCareersFuture public jobs API."""
    out = []
    r = None
    try:
        params = {"limit": 100}
        if search_terms:
            params["search"] = str(search_terms[0])
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(
                client,
                "GET",
                "https://api.mycareersfuture.gov.sg/v2/jobs",
                params=params,
                timeout=30,
            )
            r.raise_for_status()
            data = r.json()
        for j in data.get("results", []) or []:
            if not isinstance(j, dict):
                continue
            uuid = j.get("uuid") or j.get("id")
            company = j.get("postedCompany") or j.get("company") or {}
            if isinstance(company, dict):
                company_name = company.get("name")
            else:
                company_name = str(company)
            address = j.get("address") or {}
            if isinstance(address, dict):
                location = (
                    address.get("region")
                    or address.get("street")
                    or j.get("location")
                )
            else:
                location = str(address)
            meta = j.get("meta") or {}
            rec = {
                "job_id": uuid,
                "title": j.get("title"),
                "company": company_name,
                "country": "SG",
                "location": location,
                "remote": "remote" in str(location or "").lower(),
                "description_text": j.get("description") or "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("postedDate") or (meta.get("createdAt") if isinstance(meta, dict) else None),
                "closing_date": j.get("expiryDate"),
                "apply_url": j.get("applyUrl")
                or (f"https://www.mycareersfuture.gov.sg/job/{uuid}" if uuid else ""),
            }
            out.append(normalize_record(rec, "mycareersfuture"))
    except Exception as exc:
        print(f"[mycareersfuture] error: {exc}")
        return _finish_source("mycareersfuture", "government_api", out, error=exc, http_status=getattr(r, "status_code", None), country="SG")
    return _finish_source("mycareersfuture", "government_api", out, http_status=getattr(r, "status_code", None), country="SG")


def _join_locations(value):
    if isinstance(value, list):
        parts = []
        for item in value:
            if isinstance(item, dict):
                parts.append(item.get("name") or "")
            elif item:
                parts.append(str(item))
        return ", ".join(p for p in parts if p)
    if value:
        return str(value)
    return ""


async def fetch_himalayas(search_terms=None):
    """Himalayas remote jobs feed."""
    out = []
    r = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(client, "GET", "https://himalayas.app/jobs/api", timeout=30)
            r.raise_for_status()
            data = r.json()
        for j in data.get("jobs", []) or []:
            location = _join_locations(
                j.get("locationRestrictions") or j.get("locations")
            ) or "Remote"
            rec = {
                "job_id": j.get("guid") or j.get("id"),
                "title": j.get("title"),
                "company": j.get("companyName") or j.get("company"),
                "country": "GLOBAL_REMOTE",
                "location": location,
                "remote": True,
                "description_text": j.get("description") or j.get("excerpt") or "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("pubDate"),
                "closing_date": None,
                "apply_url": j.get("applicationLink") or j.get("url") or "",
            }
            out.append(normalize_record(rec, "himalayas"))
    except Exception as exc:
        print(f"[himalayas] error: {exc}")
        return _finish_source("himalayas", "public_feed", out, error=exc, http_status=getattr(r, "status_code", None))
    return _finish_source("himalayas", "public_feed", out, http_status=getattr(r, "status_code", None))


async def fetch_jobicy(search_terms=None):
    """Jobicy remote jobs feed."""
    out = []
    r = None
    try:
        params = {"count": 100}
        if search_terms:
            params["tag"] = str(search_terms[0])
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(
                client,
                "GET",
                "https://jobicy.com/api/v2/remote-jobs",
                params=params,
                timeout=30,
            )
            r.raise_for_status()
            data = r.json()
        for j in data.get("jobs", []) or []:
            rec = {
                "job_id": j.get("id"),
                "title": j.get("jobTitle"),
                "company": j.get("companyName"),
                "country": "GLOBAL_REMOTE",
                "location": j.get("jobGeo") or "Remote",
                "remote": True,
                "description_text": j.get("jobDescription") or "",
                "salary_min": j.get("annualSalaryMin"),
                "salary_max": j.get("annualSalaryMax"),
                "posted_at": j.get("pubDate"),
                "closing_date": None,
                "apply_url": j.get("url") or "",
            }
            out.append(normalize_record(rec, "jobicy"))
    except Exception as exc:
        print(f"[jobicy] error: {exc}")
        return _finish_source("jobicy", "public_feed", out, error=exc, http_status=getattr(r, "status_code", None))
    return _finish_source("jobicy", "public_feed", out, http_status=getattr(r, "status_code", None))


async def fetch_workingnomads(search_terms=None):
    """Working Nomads remote jobs feed."""
    out = []
    r = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(client, "GET", "https://workingnomads.com/api/external", timeout=30)
            r.raise_for_status()
            data = r.json()
        jobs = data if isinstance(data, list) else data.get("jobs", [])
        for j in jobs or []:
            if not isinstance(j, dict):
                continue
            rec = {
                "job_id": j.get("id"),
                "title": j.get("title"),
                "company": j.get("company_name") or j.get("company"),
                "country": "GLOBAL_REMOTE",
                "location": j.get("location") or "Remote",
                "remote": True,
                "description_text": j.get("description") or "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("pub_date") or j.get("published"),
                "closing_date": None,
                "apply_url": j.get("url") or "",
            }
            out.append(normalize_record(rec, "workingnomads"))
    except Exception as exc:
        print(f"[workingnomads] error: {exc}")
        return _finish_source("workingnomads", "public_feed", out, error=exc, http_status=getattr(r, "status_code", None))
    return _finish_source("workingnomads", "public_feed", out, http_status=getattr(r, "status_code", None))


async def fetch_themuse(search_terms=None):
    """The Muse public jobs API (paginated)."""
    out = []
    r = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            for page in range(1, 4):
                try:
                    r = await request_with_retry(
                        client,
                        "GET",
                        "https://www.themuse.com/api/public/jobs",
                        params={"page": page},
                        timeout=30,
                    )
                    r.raise_for_status()
                    data = r.json()
                except Exception as exc:
                    print(f"[themuse] page {page} -> {exc}")
                    if page == 1:
                        raise
                    break
                results = data.get("results", []) or []
                for j in results:
                    company = j.get("company") or {}
                    company_name = (
                        company.get("name") if isinstance(company, dict) else company
                    )
                    location = _join_locations(j.get("locations"))
                    refs = j.get("refs") or {}
                    rec = {
                        "job_id": j.get("id"),
                        "title": j.get("name"),
                        "company": company_name,
                        "country": None,
                        "location": location,
                        "remote": "remote" in location.lower(),
                        "description_text": j.get("contents") or "",
                        "salary_min": None,
                        "salary_max": None,
                        "posted_at": j.get("publication_date"),
                        "closing_date": None,
                        "apply_url": refs.get("landing_page") if isinstance(refs, dict) else None,
                    }
                    out.append(normalize_record(rec, "themuse"))
                if not results:
                    break
    except Exception as exc:
        print(f"[themuse] error: {exc}")
        return _finish_source("themuse", "public_feed", out, error=exc, http_status=getattr(r, "status_code", None))
    return _finish_source("themuse", "public_feed", out, http_status=getattr(r, "status_code", None))


async def fetch_jooble():
    """Jooble aggregator is disabled (zero-paid-API compliance)."""
    return _finish_source("jooble", "paid_api", [], status=DISABLED, message="disabled: paid third-party API")


async def fetch_adzuna():
    """Adzuna aggregator is disabled (zero-paid-API compliance)."""
    return _finish_source("adzuna", "paid_api", [], status=DISABLED, message="disabled: paid third-party API")


async def fetch_reed():
    """Reed.co.uk API is disabled (zero-paid-API compliance)."""
    return _finish_source("reed", "paid_api", [], status=DISABLED, message="disabled: paid third-party API")


# ---------- New legitimate public sources (Phase 3) ----------
async def fetch_mustakbil_rss(search_terms=None):
    """Mustakbil.com public Pakistan jobs RSS feed (no API key required)."""
    out: List[Dict[str, Any]] = []
    r = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(client, "GET", "https://rss.mustakbil.com/jobs-rss?c=162", timeout=30)
            r.raise_for_status()
            root = ET.fromstring(r.content)
        for item in root.findall(".//item"):
            title = (item.findtext("title") or "").strip()
            link = (item.findtext("link") or item.findtext("guid") or "").strip()
            company = (item.findtext("company") or "").strip()
            city = (item.findtext("city") or "").strip()
            country = (item.findtext("country") or "Pakistan").strip()
            category = (item.findtext("category") or "").strip()
            pub = item.findtext("pubDate") or item.findtext("pubdate")
            desc = item.findtext("description") or ""
            if not title:
                continue
            rec = {
                "job_id": link.rsplit("/", 1)[-1] if link else None,
                "title": title,
                "company": company,
                "country": "PK",
                "location": city or country or "Pakistan",
                "remote": "remote" in f"{title} {desc}".lower(),
                "description_text": desc,
                "salary_min": None,
                "salary_max": None,
                "posted_at": pub,
                "closing_date": None,
                "apply_url": link,
                "category": category,
                "source_name": "Mustakbil.com",
            }
            out.append(normalize_record(rec, "mustakbil"))
    except Exception as exc:
        print(f"[mustakbil] error: {exc}")
        return _finish_source("mustakbil", "regional_job_board", out, error=exc, http_status=getattr(r, "status_code", None), country="PK")
    return _finish_source("mustakbil", "regional_job_board", out, http_status=getattr(r, "status_code", None), country="PK")


async def fetch_nav_feed(search_terms=None):
    """Norway NAV / Arbeidsplassen public vacancy feed.

    Uses the publicly published experimental bearer token endpoint.  The feed
    has no upstream filter, so filtering happens downstream and this limitation
    is recorded.
    """
    out: List[Dict[str, Any]] = []
    token_raw = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            tok_resp = await request_with_retry(
                client, "GET", "https://pam-stilling-feed.nav.no/api/publicToken", timeout=30
            )
            tok_resp.raise_for_status()
            token_raw = tok_resp.text
            match = re.search(r"eyJ[A-Za-z0-9._-]+", token_raw or "")
            if not match:
                return _finish_source("nav", "government_feed", out, error="public token could not be parsed", http_status=tok_resp.status_code, country="NO")
            token = match.group(0)
            feed = await request_with_retry(
                client,
                "GET",
                "https://pam-stilling-feed.nav.no/api/v1/feed",
                headers={"Authorization": f"Bearer {token}"},
                timeout=60,
            )
            feed.raise_for_status()
            data = feed.json() or {}
        items = data.get("items") or []
        for item in items:
            entry = item.get("_feed_entry") or {}
            if str(entry.get("status") or "").upper() != "ACTIVE":
                continue
            uid = item.get("id") or entry.get("uuid")
            title = item.get("title") or entry.get("title")
            if not title:
                continue
            rec = {
                "job_id": uid,
                "title": title,
                "company": entry.get("businessName") or "",
                "country": "NO",
                "location": entry.get("municipal") or "Norway",
                "remote": "remote" in str(title).lower(),
                "description_text": item.get("content_text") or "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": item.get("date_modified"),
                "closing_date": None,
                "apply_url": f"https://arbeidsplassen.nav.no/stillinger/stilling/{uid}" if uid else "https://arbeidsplassen.nav.no",
                "source_name": "NAV Arbeidsplassen",
            }
            out.append(normalize_record(rec, "nav"))
    except Exception as exc:
        print(f"[nav] error: {exc}")
        return _finish_source("nav", "government_feed", out, error=exc, http_status=_http_status_from_exception(exc), country="NO", warnings=["feed has no upstream country/keyword filter; filtering is downstream"])
    return _finish_source("nav", "government_feed", out, http_status=200, country="NO", warnings=["feed has no upstream country/keyword filter; filtering is downstream"])


CANADA_JOB_BANK_DATASET = "ea639e28-c0fc-48bf-b5dd-b8899bd43072"
CANADA_JOB_BANK_API = f"https://open.canada.ca/data/api/3/action/package_show?id={CANADA_JOB_BANK_DATASET}"


def _find_canada_job_bank_resource(resources: list[dict[str, Any]]) -> dict[str, Any] | None:
    """Pick the newest English CSV resource from the Job Bank open dataset."""
    candidates = []
    for res in resources or []:
        name = str(res.get("name") or "").lower()
        url = str(res.get("url") or "")
        fmt = str(res.get("format") or "").upper()
        if fmt != "CSV" and not url.lower().endswith(".csv"):
            continue
        if "-en-" not in url.lower() and "(en)" not in name and "english" not in name:
            continue
        candidates.append(res)
    if not candidates:
        return None
    candidates.sort(key=lambda r: str(r.get("last_modified") or r.get("created") or ""), reverse=True)
    return candidates[0]


def parse_canada_job_bank_csv(raw_text: str, limit: int | None = None, lookback_days: int = 0) -> List[Dict[str, Any]]:
    """Parse the Job Bank open-data TSV/UTF-16 snapshot into normalized records."""
    rows = raw_text.splitlines()
    if not rows:
        return []
    header = [h.strip() for h in rows[0].split("\t")]
    idx = {name: i for i, name in enumerate(header)}
    out: List[Dict[str, Any]] = []
    cutoff = None
    if lookback_days and lookback_days > 0:
        cutoff = (datetime.now(timezone.utc) - __import__("datetime").timedelta(days=int(lookback_days))).date()
    for line in rows[1:]:
        if limit is not None and len(out) >= limit:
            break
        if not line.strip():
            continue
        cells = line.split("\t")

        def cell(name: str) -> str:
            i = idx.get(name)
            return cells[i].strip() if i is not None and i < len(cells) else ""

        title = cell("Job Title") or cell("Original Job Title")
        if not title or title.lower() == "na":
            continue
        snapshot_id = cell("WIC Job Location Snapshot ID")
        if not snapshot_id:
            continue
        posted = normalize_date(cell("First Posting Date"))
        if cutoff and posted:
            try:
                if datetime.fromisoformat(posted).date() < cutoff:
                    continue
            except ValueError:
                pass
        province = cell("Province/Territory")
        city = cell("City")
        location = ", ".join(p for p in (city if city != "NA" else "", province if province != "NA" else "", "Canada") if p)
        search_url = (
            "https://www.jobbank.gc.ca/jobsearch/jobsearch?searchstring="
            + quote_plus(title)
            + ("&location=" + quote_plus(province) if province and province != "NA" else "")
        )
        rec = {
            "job_id": snapshot_id,
            "title": title,
            "company": "",
            "country": "CA",
            "location": location,
            "remote": cell("Employment Term Telework").lower() in ("1", "yes", "true"),
            "description_text": " ".join(
                p for p in (cell("NOC21 Code Name"), cell("Employment Type"), cell("Employment Term")) if p and p != "NA"
            ),
            "salary_min": None,
            "salary_max": None,
            "salary_currency": "CAD",
            "posted_at": posted,
            "closing_date": None,
            "apply_url": search_url,
            "category": cell("NOC21 Code Name"),
            "source_name": "Canada Job Bank Open Data",
        }
        out.append(normalize_record(rec, "canada_jobbank"))
    return out


async def fetch_canada_jobbank(search_terms=None, limit: int | None = None):
    """Fetch the official Canada Job Bank monthly open dataset (OGL-Canada).

    The open dataset has no live API; it is the newest monthly English CSV
    snapshot.  It is tab-separated UTF-16 and includes job title, NOC, province,
    city, first posting date and salary where present.  It has no direct job
    URL, so apply_url points to the Job Bank search for the exact title and
    province.
    """
    out: List[Dict[str, Any]] = []
    max_rows = limit if limit is not None else int(os.environ.get("CANADA_JOBBANK_MAX_ROWS", "4000"))
    r = None
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            meta_resp = await request_with_retry(client, "GET", CANADA_JOB_BANK_API, timeout=60)
            meta_resp.raise_for_status()
            meta = meta_resp.json() or {}
            result = meta.get("result") or {}
            resource = _find_canada_job_bank_resource(result.get("resources") or [])
            if not resource or not resource.get("url"):
                return _finish_source("canada_jobbank", "open_dataset", out, error="no English CSV resource found", country="CA")
            r = await request_with_retry(client, "GET", resource["url"], timeout=180)
            r.raise_for_status()
            raw = r.content
        try:
            text = raw.decode("utf-16")
        except UnicodeDecodeError:
            text = raw.decode("utf-8", errors="replace")
        out = parse_canada_job_bank_csv(text, limit=max_rows, lookback_days=0)
        warnings = ["monthly open dataset (not real-time)", "no direct job URL; apply_url is Job Bank search"]
    except Exception as exc:
        print(f"[canada_jobbank] error: {exc}")
        return _finish_source("canada_jobbank", "open_dataset", out, error=exc, http_status=_http_status_from_exception(exc), country="CA")
    return _finish_source("canada_jobbank", "open_dataset", out, http_status=getattr(r, "status_code", 200), country="CA", warnings=warnings)


# ---------- Pakistan and Gulf sources (source-specific extraction) ----------

_GULF_CITY_TO_COUNTRY = {
    "dubai": "AE", "abu dhabi": "AE", "sharjah": "AE", "ajman": "AE",
    "ras al khaimah": "AE", "fujairah": "AE", "al ain": "AE",
    "riyadh": "SA", "jeddah": "SA", "dammam": "SA", "mecca": "SA",
    "medina": "SA", "khobar": "SA", "jubail": "SA", "taif": "SA",
    "doha": "QA",
    "kuwait city": "KW", "kuwait": "KW",
    "manama": "BH",
    "muscat": "OM", "salalah": "OM", "sohar": "OM",
}
_GULF_COUNTRY_NAMES = {
    "united arab emirates": "AE", "uae": "AE",
    "saudi arabia": "SA", "saudi": "SA",
    "qatar": "QA",
    "kuwait": "KW",
    "bahrain": "BH",
    "oman": "OM",
}


def _detect_gulf_country(text: str) -> str | None:
    low = (text or "").lower()
    # cities first (longer phrases first)
    for city in sorted(_GULF_CITY_TO_COUNTRY, key=len, reverse=True):
        if re.search(r"\b" + re.escape(city) + r"\b", low):
            return _GULF_CITY_TO_COUNTRY[city]
    for name in sorted(_GULF_COUNTRY_NAMES, key=len, reverse=True):
        if re.search(r"\b" + re.escape(name) + r"\b", low):
            return _GULF_COUNTRY_NAMES[name]
    return None


def _clean_text(value: Any) -> str:
    if value is None:
        return ""
    if isinstance(value, str):
        return re.sub(r"\s+", " ", value).strip()
    return str(value).strip()


def _resolve_url(base: str, href: str) -> str:
    href = _clean_text(href)
    if not href:
        return ""
    try:
        return urljoin(base, href)
    except Exception:
        return href


def _strip_tracking(url: str) -> str:
    if not url:
        return ""
    try:
        parsed = urlparse(url)
        query = [(k, v) for k, v in parse_qsl(parsed.query, keep_blank_values=True)
                 if not k.lower().startswith("utm_") and k.lower() not in ("ref", "source", "fbclid", "gclid")]
        return urlunparse(parsed._replace(query=urlencode(query)))
    except Exception:
        return url


def _is_job_url(url: str) -> bool:
    if not url:
        return False
    low = url.lower()
    if any(x in low for x in ("javascript:", "mailto:", "tel:", "#")):
        return False
    parsed = urlparse(low)
    path = parsed.path or ""
    # reject fragment-only
    if not parsed.netloc and not parsed.path:
        return False
    bad_fragments = ("/login", "/register", "/signup", "/signin", "/category", "/categories",
                     "/search", "/tag/", "/tags/", "/author/", "/authors/", "/about", "/contact",
                     "/privacy", "/terms", "/help", "/faq")
    if any(b in path for b in bad_fragments):
        return False
    # reject social/external navigation domains
    if any(d in parsed.netloc for d in ("facebook.com", "twitter.com", "linkedin.com", "instagram.com", "youtube.com")):
        return False
    # reject root/homepage urls
    if path in ("", "/", "/index.html", "/index.php"):
        return False
    return True


def _extract_jsonld_jobs(soup: BeautifulSoup, base_url: str) -> list[dict[str, Any]]:
    out = []
    for script in soup.find_all("script", type="application/ld+json"):
        try:
            data = json.loads(script.string or "")
        except Exception:
            # try to find JSON array/object inside
            try:
                data = json.loads((script.string or "").strip())
            except Exception:
                continue
        items = data if isinstance(data, list) else [data]
        # handle @graph
        expanded = []
        for it in items:
            if isinstance(it, dict) and "@graph" in it:
                expanded.extend(it["@graph"])
            else:
                expanded.append(it)
        for it in expanded:
            if not isinstance(it, dict):
                continue
            t = str(it.get("@type") or "")
            if "JobPosting" not in t:
                continue
            title = _clean_text(it.get("title") or it.get("name"))
            if not title:
                continue
            org = it.get("hiringOrganization") or {}
            if isinstance(org, list):
                org = org[0] if org else {}
            company = _clean_text((org or {}).get("name")) if isinstance(org, dict) else ""
            loc = it.get("jobLocation") or {}
            if isinstance(loc, list):
                loc = loc[0] if loc else {}
            addr = (loc or {}).get("address") if isinstance(loc, dict) else None
            if isinstance(addr, list):
                addr = addr[0] if addr else {}
            location = ""
            country = None
            if isinstance(addr, dict):
                location = _clean_text(", ".join(x for x in [
                    addr.get("addressLocality"), addr.get("addressRegion"), addr.get("addressCountry")
                ] if x))
                country = addr.get("addressCountry")
            if isinstance(country, dict):
                country = country.get("name") or country.get("@id")
            url = _clean_text(it.get("url") or it.get("sameAs") or "")
            apply_url = ""
            app = it.get("applicationContact") or {}
            # application url may be in directApply or url
            if it.get("directApply"):
                apply_url = _clean_text(it.get("url") or "")
            apply_url = apply_url or url
            url = _resolve_url(base_url, url)
            apply_url = _strip_tracking(_resolve_url(base_url, apply_url or url))
            desc = _clean_text(it.get("description") or "")
            posted = it.get("datePosted")
            closing = it.get("validThrough")
            salary = it.get("baseSalary") or {}
            sal_min = sal_max = None
            if isinstance(salary, dict):
                val = salary.get("value") or {}
                if isinstance(val, dict):
                    sal_min = val.get("minValue")
                    sal_max = val.get("maxValue")
                elif isinstance(val, (int, float, str)):
                    sal_min = val
            remote = False
            jt = str(it.get("jobLocationType") or "").lower()
            if "telecommute" in jt or "remote" in jt:
                remote = True
            rec = {
                "job_id": url or title,
                "title": title,
                "company": company,
                "country": country,
                "location": location,
                "remote": remote,
                "description_text": desc,
                "salary_min": sal_min,
                "salary_max": sal_max,
                "posted_at": posted,
                "closing_date": closing,
                "apply_url": apply_url or url,
                "source_name": None,
            }
            out.append(rec)
    return out


def _extract_rss_jobs(text: str, base_url: str) -> list[dict[str, Any]]:
    out = []
    try:
        root = ET.fromstring(text.encode("utf-8") if isinstance(text, str) else text)
    except Exception:
        try:
            root = ET.fromstring(text)
        except Exception:
            return out
    # RSS
    for item in root.findall(".//item"):
        title = _clean_text(item.findtext("title"))
        if not title:
            continue
        link = _clean_text(item.findtext("link") or item.findtext("guid"))
        desc = _clean_text(item.findtext("description"))
        pub = item.findtext("pubDate") or item.findtext("published")
        rec = {
            "job_id": link or title,
            "title": title,
            "company": _clean_text(item.findtext("author") or item.findtext("dc:creator") or ""),
            "country": None,
            "location": "",
            "remote": "remote" in title.lower(),
            "description_text": desc,
            "salary_min": None,
            "salary_max": None,
            "posted_at": pub,
            "closing_date": None,
            "apply_url": _resolve_url(base_url, link),
            "source_name": None,
        }
        out.append(rec)
    # Atom
    ns = {"atom": "http://www.w3.org/2005/Atom"}
    for entry in root.findall(".//atom:entry", ns) or root.findall(".//{http://www.w3.org/2005/Atom}entry"):
        title = _clean_text(entry.findtext("{http://www.w3.org/2005/Atom}title"))
        if not title:
            continue
        link_el = entry.find("{http://www.w3.org/2005/Atom}link")
        link = link_el.get("href") if link_el is not None else ""
        desc = _clean_text(entry.findtext("{http://www.w3.org/2005/Atom}summary") or entry.findtext("{http://www.w3.org/2005/Atom}content"))
        pub = entry.findtext("{http://www.w3.org/2005/Atom}published") or entry.findtext("{http://www.w3.org/2005/Atom}updated")
        rec = {
            "job_id": link or title,
            "title": title,
            "company": "",
            "country": None,
            "location": "",
            "remote": "remote" in title.lower(),
            "description_text": desc,
            "salary_min": None,
            "salary_max": None,
            "posted_at": pub,
            "closing_date": None,
            "apply_url": _resolve_url(base_url, link),
            "source_name": None,
        }
        out.append(rec)
    return out


def _extract_html_cards(soup: BeautifulSoup, base_url: str, selectors: dict[str, str]) -> list[dict[str, Any]]:
    out = []
    container_sel = selectors.get("container")
    containers = soup.select(container_sel) if container_sel else []
    if not containers:
        # fallback: try common job card selectors
        for sel in ("article", ".job", ".job-card", ".job-listing", ".vacancy", "li.job"):
            containers = soup.select(sel)
            if containers:
                break
    if not containers:
        return out
    for c in containers:
        title_el = None
        title_sel = selectors.get("title")
        if title_sel:
            title_el = c.select_one(title_sel)
        if title_el is None:
            # find first heading or link with substantial text
            for tag in ("h1", "h2", "h3", "h4", "a"):
                els = c.find_all(tag)
                for el in els:
                    txt = _clean_text(el.get_text())
                    if len(txt) >= 6:
                        title_el = el
                        break
                if title_el:
                    break
        if title_el is None:
            continue
        title = _clean_text(title_el.get_text())
        if len(title) < 6:
            continue
        link_el = title_el if title_el.name == "a" else None
        if link_el is None and selectors.get("link"):
            link_el = c.select_one(selectors["link"])
        if link_el is None:
            link_el = title_el.find("a") if hasattr(title_el, "find") else None
        if link_el is None:
            # any anchor in container
            anchors = c.find_all("a", href=True)
            if anchors:
                link_el = anchors[0]
        href = link_el.get("href") if link_el is not None else ""
        url = _strip_tracking(_resolve_url(base_url, href))
        if not _is_job_url(url):
            continue
        company = ""
        if selectors.get("company"):
            ce = c.select_one(selectors["company"])
            if ce:
                company = _clean_text(ce.get_text())
        location = ""
        if selectors.get("location"):
            le = c.select_one(selectors["location"])
            if le:
                location = _clean_text(le.get_text())
        desc = ""
        if selectors.get("description"):
            de = c.select_one(selectors["description"])
            if de:
                desc = _clean_text(de.get_text())
        posted = None
        if selectors.get("date"):
            de = c.select_one(selectors["date"])
            if de:
                posted = _clean_text(de.get_text())
        remote = "remote" in (title + " " + location + " " + desc).lower()
        rec = {
            "job_id": url or title,
            "title": title,
            "company": company,
            "country": None,
            "location": location,
            "remote": remote,
            "description_text": desc,
            "salary_min": None,
            "salary_max": None,
            "posted_at": posted,
            "closing_date": None,
            "apply_url": url,
            "source_name": None,
        }
        out.append(rec)
    return out


async def _fetch_detail(client, url: str, sem: asyncio.Semaphore) -> dict[str, Any]:
    async with sem:
        r = None
        try:
            r = await request_with_retry(client, "GET", url, timeout=30)
            r.raise_for_status()
            soup = BeautifulSoup(r.text or "", "html.parser")
            jobs = _extract_jsonld_jobs(soup, url)
            if jobs:
                j = jobs[0]
                j["_url"] = url
                return j
            # fallback: title from h1, meta description
            title = ""
            h1 = soup.find("h1")
            if h1:
                title = _clean_text(h1.get_text())
            meta_desc = ""
            md = soup.find("meta", attrs={"name": "description"})
            if md:
                meta_desc = _clean_text(md.get("content"))
            og_title = soup.find("meta", property="og:title")
            if not title and og_title:
                title = _clean_text(og_title.get("content"))
            return {"title": title, "description_text": meta_desc, "apply_url": url, "_url": url}
        except Exception:
            return {"_url": url}


async def _enrich_with_details(records: list[dict[str, Any]], base_url: str, max_details: int = 20) -> list[dict[str, Any]]:
    urls = []
    seen = set()
    for r in records:
        u = r.get("apply_url") or r.get("job_id")
        if u and u not in seen and str(u).startswith("http"):
            seen.add(u)
            urls.append(u)
    if not urls:
        return records
    urls = urls[:max_details]
    sem = asyncio.Semaphore(5)
    async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
        details = await asyncio.gather(*[_fetch_detail(client, u, sem) for u in urls], return_exceptions=True)
    detail_map = {}
    for d in details:
        if isinstance(d, dict) and d.get("_url"):
            detail_map[d["_url"]] = d
    out = []
    for r in records:
        u = r.get("apply_url") or r.get("job_id")
        d = detail_map.get(u) if u else None
        if d:
            if not r.get("title") and d.get("title"):
                r["title"] = d["title"]
            if not r.get("company") and d.get("company"):
                r["company"] = d["company"]
            if not r.get("location") and d.get("location"):
                r["location"] = d["location"]
            if (not r.get("country")) and d.get("country"):
                r["country"] = d["country"]
            if not r.get("description_text") and d.get("description_text"):
                r["description_text"] = d["description_text"]
            if not r.get("posted_at") and d.get("posted_at"):
                r["posted_at"] = d["posted_at"]
            if not r.get("closing_date") and d.get("closing_date"):
                r["closing_date"] = d["closing_date"]
            if r.get("salary_min") is None and d.get("salary_min") is not None:
                r["salary_min"] = d["salary_min"]
            if r.get("salary_max") is None and d.get("salary_max") is not None:
                r["salary_max"] = d["salary_max"]
        out.append(r)
    return out


GCC_BLOCKED_EXTERNAL_SOURCES = {
    "gulftalent": "blocked by Cloudflare/WAF on CI runners",
    "expatriates": "blocked by Cloudflare/WAF on CI runners",
    "bahrain_csb": "blocked by Cloudflare/WAF on CI runners",
    "naukrigulf": "unreachable from CI runners (timeout/WAF)",
    "dubai_careers": "unreachable from CI runners (timeout/WAF)",
    "kawader": "unreachable from CI runners (timeout/WAF)",
    "jadarat": "unreachable from CI runners (DNS/network)",
    "qatarliving": "blocked by Cloudflare/WAF on CI runners",
    "founditgulf": "blocked by Cloudflare/WAF on CI runners",
    "tanqeeb": "blocked by Cloudflare/WAF on CI runners",
    "laimoon": "unreachable from CI runners (DNS)",
    "indeed_gcc": "blocked by Cloudflare/WAF on CI runners",
}

# Optional GCC secondary regional boards (evaluated behind source flags).
GCC_SECONDARY_BOARDS = {
    "founditgulf": {
        "url": "https://www.founditgulf.com/",
        "country": None,
        "name": "Foundit Gulf",
        "multi_country": True,
        "enabled": False,
    },
    "qureos": {
        "url": "https://qureos.com/jobs",
        "country": "AE",
        "name": "Qureos",
        "multi_country": False,
        "enabled": False,
    },
    "laimoon": {
        "url": "https://www.laimoon.com/",
        "country": "AE",
        "name": "Laimoon",
        "multi_country": False,
        "enabled": False,
    },
    "tanqeeb": {
        "url": "https://www.tanqeeb.com/",
        "country": None,
        "name": "Tanqeeb",
        "multi_country": True,
        "enabled": False,
    },
}


def _extract_next_data_jobs(soup: BeautifulSoup, base_url: str) -> list[dict[str, Any]]:
    """Extract job-like records from a Next.js ``__NEXT_DATA__`` JSON blob."""
    script = soup.find("script", id="__NEXT_DATA__")
    if not script or not script.string:
        return []
    try:
        data = json.loads(script.string)
    except Exception:
        return []
    out: list[dict[str, Any]] = []
    seen: set[str] = set()

    def walk(node: Any, depth: int = 0) -> None:
        if depth > 8 or len(out) >= 100:
            return
        if isinstance(node, dict):
            title = node.get("title") or node.get("job_title") or node.get("jobTitle")
            url = (
                node.get("url") or node.get("apply_url") or node.get("job_url")
                or node.get("slug") or node.get("absolute_url")
            )
            if isinstance(title, str) and isinstance(url, str) and len(title.strip()) >= 4:
                resolved = _strip_tracking(_resolve_url(base_url, url.strip()))
                if resolved and resolved not in seen and _is_job_url(resolved):
                    seen.add(resolved)
                    out.append({
                        "title": title,
                        "apply_url": resolved,
                        "company": node.get("company") or node.get("company_name"),
                        "location": node.get("location") or node.get("city"),
                        "country": node.get("country"),
                        "description_text": node.get("description") or node.get("summary") or "",
                        "posted_at": node.get("posted_at") or node.get("published_at") or node.get("created_at"),
                    })
            for value in node.values():
                walk(value, depth + 1)
        elif isinstance(node, list):
            for item in node:
                walk(item, depth + 1)

    walk(data)
    return out


def _is_blocked_external_failure(source_id: str, exc: BaseException, status: int | None) -> bool:
    if source_id in GCC_BLOCKED_EXTERNAL_SOURCES:
        return True
    if status in (401, 403, 429):
        return True
    if isinstance(exc, (httpx.TimeoutException, httpx.ConnectError, httpx.NetworkError, httpx.RemoteProtocolError)):
        return True
    lower = f"{type(exc).__name__} {exc}".lower()
    return "timeout" in lower or "timed out" in lower or "nodename" in lower or "name or service not known" in lower


async def _collect_source(
    source_id: str,
    url: str,
    default_country: str | None,
    source_name: str,
    category: str,
    multi_country: bool = False,
    selectors: dict[str, str] | None = None,
    fetch_details: bool = True,
    rss: bool = False,
) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    r = None
    candidates: list[dict[str, Any]] = []
    try:
        async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await request_with_retry(client, "GET", url, timeout=30)
            r.raise_for_status()
            text = r.text or ""
            soup = BeautifulSoup(text, "html.parser")
            base_url = str(r.url)
            # 1. JSON-LD
            jl = _extract_jsonld_jobs(soup, base_url)
            if jl:
                candidates.extend(jl)
            # 2. RSS/Atom
            if rss or "xml" in (r.headers.get("content-type") or "").lower() or "<rss" in text.lower() or "<feed" in text.lower():
                rj = _extract_rss_jobs(text, base_url)
                if rj:
                    candidates.extend(rj)
            # 3. HTML cards
            hc = _extract_html_cards(soup, base_url, selectors or {})
            if hc:
                candidates.extend(hc)
            # 4. Next.js embedded state (for example qatarliving.com)
            if not candidates:
                nx = _extract_next_data_jobs(soup, base_url)
                if nx:
                    candidates.extend(nx)
    except Exception as exc:
        status = getattr(r, "status_code", None)
        if status is None:
            status = _http_status_from_exception(exc)
        print(f"[{source_id}] error: {exc}")
        if _is_blocked_external_failure(source_id, exc, status):
            reason = GCC_BLOCKED_EXTERNAL_SOURCES.get(source_id)
            message = reason or f"{source_id} unreachable/blocked: {type(exc).__name__}: {str(exc)[:200]}"
            return _finish_source(
                source_id, category, out, http_status=status, country=default_country,
                status=BLOCKED_EXTERNAL, message=message,
            )
        return _finish_source(source_id, category, out, error=exc, http_status=status, country=default_country)

    http_status = getattr(r, "status_code", 200) if r is not None else None

    # Normalize candidates, dedupe by url
    seen_urls = set()
    normalized_candidates = []
    for c in candidates:
        title = _clean_text(c.get("title"))
        if not title or len(title) < 6:
            continue
        job_url = _strip_tracking(_clean_text(c.get("apply_url") or c.get("job_id") or ""))
        if not job_url or not _is_job_url(job_url):
            continue
        if job_url in seen_urls:
            continue
        seen_urls.add(job_url)
        country = c.get("country")
        if isinstance(country, str):
            country = country.strip().upper() if len(country) == 2 else None
            # map full country names
            name_map = {"PAKISTAN": "PK", "UNITED ARAB EMIRATES": "AE", "SAUDI ARABIA": "SA",
                        "QATAR": "QA", "KUWAIT": "KW", "BAHRAIN": "BH", "OMAN": "OM"}
            if country and country not in ("PK","AE","SA","QA","KW","BH","OM","DE","SE","SG","NO","CA","US","GB") and country in name_map:
                country = name_map[country]
        if multi_country:
            if not country:
                detected = _detect_gulf_country(" ".join(str(x or "") for x in [c.get("location"), c.get("title"), job_url]))
                if not detected:
                    continue
                country = detected
        else:
            if not country:
                country = default_country
        location = _clean_text(c.get("location"))
        if multi_country and location and country:
            # ensure location mentions country? keep as is
            pass
        rec_input = {
            "job_id": job_url,
            "title": title,
            "company": _clean_text(c.get("company")),
            "country": country,
            "location": location,
            "remote": bool(c.get("remote")),
            "description_text": _clean_text(c.get("description_text")),
            "salary_min": c.get("salary_min"),
            "salary_max": c.get("salary_max"),
            "posted_at": c.get("posted_at"),
            "closing_date": c.get("closing_date"),
            "apply_url": job_url,
            "source_name": source_name,
        }
        normalized_candidates.append((rec_input, job_url))

    # Optional detail enrichment (never removes listing records)
    detail_results = {}
    if fetch_details and normalized_candidates:
        urls_to_fetch = [ju for (_, ju) in normalized_candidates[:20]]
        try:
            async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent": "ApplyAllAI"}) as client:
                sem = asyncio.Semaphore(5)
                dets = await asyncio.gather(*[_fetch_detail(client, u, sem) for u in urls_to_fetch], return_exceptions=True)
                for d in dets:
                    if isinstance(d, dict) and d.get("_url"):
                        detail_results[d["_url"]] = d
        except Exception:
            pass

    for rec_input, job_url in normalized_candidates:
        d = detail_results.get(job_url)
        if d:
            if not rec_input["title"] and d.get("title"):
                rec_input["title"] = _clean_text(d["title"])
            if not rec_input["company"] and d.get("company"):
                rec_input["company"] = _clean_text(d["company"])
            if not rec_input["location"] and d.get("location"):
                rec_input["location"] = _clean_text(d["location"])
            if not rec_input["country"] and d.get("country"):
                cc = d["country"]
                if isinstance(cc, str) and len(cc) != 2:
                    name_map = {"Pakistan": "PK", "United Arab Emirates": "AE", "Saudi Arabia": "SA",
                                "Qatar": "QA", "Kuwait": "KW", "Bahrain": "BH", "Oman": "OM"}
                    cc = name_map.get(cc, cc)
                rec_input["country"] = cc
            if not rec_input["description_text"] and d.get("description_text"):
                rec_input["description_text"] = _clean_text(d["description_text"])
            if not rec_input["posted_at"] and d.get("posted_at"):
                rec_input["posted_at"] = d["posted_at"]
            if not rec_input["closing_date"] and d.get("closing_date"):
                rec_input["closing_date"] = d["closing_date"]
            if rec_input["salary_min"] is None and d.get("salary_min") is not None:
                rec_input["salary_min"] = d["salary_min"]
            if rec_input["salary_max"] is None and d.get("salary_max") is not None:
                rec_input["salary_max"] = d["salary_max"]
            if multi_country and not rec_input["country"]:
                detected = _detect_gulf_country(" ".join(str(x or "") for x in [rec_input["location"], rec_input["title"], job_url]))
                if detected:
                    rec_input["country"] = detected
        if multi_country and not rec_input["country"]:
            # skip rather than assign false country
            continue
        if not rec_input["country"]:
            rec_input["country"] = default_country
        out.append(normalize_record(rec_input, source_id))

    # dedupe
    seen2 = set()
    uniq = []
    for rec in out:
        key = rec.get("apply_url") or rec.get("job_id")
        if key in seen2:
            continue
        seen2.add(key)
        uniq.append(rec)

    # multi-country: validate country actually Gulf/PK as applicable
    final = []
    for rec in uniq:
        if multi_country:
            if rec.get("country") not in ("AE", "SA", "QA", "KW", "BH", "OM"):
                continue
        final.append(rec)

    return _finish_source(
        source_id, category, final, http_status=http_status, country=default_country,
        warnings=None if final else ["no_listings_extracted"],
    )


# Source-specific wrappers (each uses actual public listing URL and appropriate selectors)

async def fetch_brightspyre(search_terms=None):
    return await _collect_source("brightspyre", "https://resume.brightspyre.com/jobs", "PK", "BrightSpyre", "regional_job_board",
        selectors={"container": "div.font-twenty", "title": "a.title-job", "link": "a.title-job"})

async def fetch_jobz_pk(search_terms=None):
    return await _collect_source("jobz_pk", "https://www.jobz.pk/", "PK", "Jobz.pk", "regional_job_board")

async def fetch_paperpk(search_terms=None):
    return await _collect_source("paperpk", "https://www.paperpk.com/", "PK", "PaperPK", "regional_job_board")

async def fetch_njp(search_terms=None):
    return await _collect_source("njp", "https://njp.gov.pk/", "PK", "National Jobs Portal", "government_portal")

async def fetch_oec(search_terms=None):
    return await _collect_source("oec", "https://jobs.oec.gov.pk/", "PK", "OEC", "government_portal")

async def fetch_beoe(search_terms=None):
    return await _collect_source("beoe", "https://beoe.gov.pk/foreign-jobs", "PK", "BEOE", "government_portal")

async def fetch_fpsc(search_terms=None):
    return await _collect_source("fpsc", "https://www.fpsc.gov.pk/", "PK", "FPSC", "government_portal")

async def fetch_ppsc(search_terms=None):
    return await _collect_source("ppsc", "https://www.ppsc.gop.pk/", "PK", "PPSC", "government_portal")

async def fetch_gulftalent(search_terms=None):
    return await _collect_source("gulftalent", "https://www.gulftalent.com/jobs", None, "GulfTalent", "regional_job_board", multi_country=True)

async def fetch_naukrigulf(search_terms=None):
    return await _collect_source("naukrigulf", "https://www.naukrigulf.com/jobs", None, "NaukriGulf", "regional_job_board", multi_country=True)

async def fetch_dubizzle_jobs(search_terms=None):
    return await _collect_source("dubizzle_jobs", "https://www.dubizzle.com/jobs/", "AE", "Dubizzle Jobs", "regional_job_board")

async def fetch_qatarliving(search_terms=None):
    return await _collect_source("qatarliving", "https://www.qatarliving.com/jobs", "QA", "Qatar Living", "regional_job_board")

async def fetch_waytogulf(search_terms=None):
    return await _collect_source("waytogulf", "https://www.waytogulf.com/jobs/", None, "Waytogulf", "regional_job_board", multi_country=True)

async def fetch_expatriates(search_terms=None):
    return await _collect_source("expatriates", "https://www.expatriates.com/classifieds/jobs", None, "Expatriates.com", "regional_job_board", multi_country=True)

async def fetch_jadarat(search_terms=None):
    return await _collect_source("jadarat", "https://www.jadarat.sa/", "SA", "Jadarat", "government_portal")

async def fetch_dubai_careers(search_terms=None):
    return await _collect_source("dubai_careers", "https://www.dubaicareers.ae/", "AE", "Dubai Careers", "government_portal")

async def fetch_kawader(search_terms=None):
    return await _collect_source("kawader", "https://www.kawader.gov.qa/", "QA", "Kawader", "government_portal")

async def fetch_oman_mol(search_terms=None):
    return await _collect_source("oman_mol", "https://www.mol.gov.om/", "OM", "Oman Ministry of Labour", "government_portal")

async def fetch_bahrain_csb(search_terms=None):
    return await _collect_source("bahrain_csb", "https://www.csb.gov.bh/", "BH", "Bahrain Civil Service Bureau", "government_portal")

async def fetch_kuwait_csc(search_terms=None):
    return await _collect_source("kuwait_csc", "https://www.csc.gov.kw/", "KW", "Kuwait Civil Service Commission", "government_portal")

async def fetch_indeed_gcc(search_terms=None):
    """Optional Indeed GCC evaluator: stops at the first WAF/403 block."""
    out: list[dict[str, Any]] = []
    for cc, host in (
        ("AE", "ae.indeed.com"), ("SA", "sa.indeed.com"), ("QA", "qa.indeed.com"),
        ("KW", "kw.indeed.com"), ("BH", "bh.indeed.com"), ("OM", "om.indeed.com"),
    ):
        recs = await _collect_source(
            "indeed_gcc", f"https://{host}/jobs?q=engineer", cc, "Indeed GCC",
            "regional_job_board", fetch_details=False,
        )
        out.extend(recs)
        executions = source_runtime.get_executions()
        if executions and executions[-1].get("status") == BLOCKED_EXTERNAL:
            break
    return out


async def fetch_gcc_secondary_boards(source_filter: str = "all", country_filter: str | None = None) -> list[dict[str, Any]]:
    """Optional GCC regional board evaluation behind GCC_ENABLE_SECONDARY_BOARDS."""
    flag = str(os.environ.get("GCC_ENABLE_SECONDARY_BOARDS", "")).strip().lower() in ("1", "true", "yes")
    source_filter = (source_filter or "all").strip().lower()
    out: list[dict[str, Any]] = []
    if source_filter == "dubizzle_jobs" or (flag and source_filter in ("", "all", "portals")):
        out.extend(await fetch_dubizzle_jobs())
    for name, cfg in GCC_SECONDARY_BOARDS.items():
        selected = source_filter == name or (
            flag and source_filter in ("", "all", "portals") and cfg.get("enabled")
        )
        if not selected:
            continue
        if country_filter and cfg.get("country") and cfg["country"] != country_filter:
            continue
        recs = await _collect_source(
            name, cfg["url"], cfg.get("country"), cfg["name"], "regional_job_board",
            multi_country=bool(cfg.get("multi_country")),
        )
        out.extend(recs)
    if source_filter == "indeed_gcc" or (flag and source_filter in ("", "all", "portals")):
        out.extend(await fetch_indeed_gcc())
    return out


# Free zero-key national/global sources only. Jooble, Adzuna and Reed are
# deliberately absent: they are disabled paid third-party job APIs.
NATIONAL_SOURCES = {
    "arbeitsagentur": fetch_arbeitsagentur,
    "jobtech": fetch_jobtech,
    "mycareersfuture": fetch_mycareersfuture,
    "mustakbil": fetch_mustakbil_rss,
    "nav": fetch_nav_feed,
    "canada_jobbank": fetch_canada_jobbank,
    "himalayas": fetch_himalayas,
    "jobicy": fetch_jobicy,
    # workingnomads and themuse endpoints are currently broken (404/403);
    # disabled to avoid false coverage until repaired.
    "brightspyre": fetch_brightspyre,
    "jobz_pk": fetch_jobz_pk,
    "paperpk": fetch_paperpk,
    "njp": fetch_njp,
    "oec": fetch_oec,
    "beoe": fetch_beoe,
    "fpsc": fetch_fpsc,
    "ppsc": fetch_ppsc,
    "gulftalent": fetch_gulftalent,
    "naukrigulf": fetch_naukrigulf,
    "dubizzle_jobs": fetch_dubizzle_jobs,
    "qatarliving": fetch_qatarliving,
    "waytogulf": fetch_waytogulf,
    "expatriates": fetch_expatriates,
    "jadarat": fetch_jadarat,
    "dubai_careers": fetch_dubai_careers,
    "kawader": fetch_kawader,
    "oman_mol": fetch_oman_mol,
    "bahrain_csb": fetch_bahrain_csb,
    "kuwait_csc": fetch_kuwait_csc,
}

# Country-specific national sources (used to avoid requests for excluded countries).
SOURCE_COUNTRIES = {
    "arbeitsagentur": "DE",
    "jobtech": "SE",
    "mycareersfuture": "SG",
    "mustakbil": "PK",
    "nav": "NO",
    "canada_jobbank": "CA",
    "brightspyre": "PK",
    "jobz_pk": "PK",
    "paperpk": "PK",
    "njp": "PK",
    "oec": "PK",
    "beoe": "PK",
    "fpsc": "PK",
    "ppsc": "PK",
    "dubizzle_jobs": "AE",
    "qatarliving": "QA",
    "jadarat": "SA",
    "dubai_careers": "AE",
    "kawader": "QA",
    "oman_mol": "OM",
    "bahrain_csb": "BH",
    "kuwait_csc": "KW",
}

ATS_SOURCE_NAMES = set(SUPPORTED_ATS_TYPES)
PORTAL_FEEDS = {"remotive", "arbeitnow", "remoteok", "weworkremotely", "reliefweb", "getonbrd", "usajobs"}

# Run national feeds once for the global snapshot, and a relevant subset when a
# region is fetched on its own (e.g. manual/scheduled regional runs).
REGION_NATIONAL_SOURCES = {
    "global_snapshot": list(NATIONAL_SOURCES),
    "europe": [],
    "americas": [],
    "mena": [],
    "apac": [],
    "africa_remote": [],
}

# Centralized source ownership: one designated owner per full-sync execution.
# JobSpy is region-scoped (its boards differ by region) and is intentionally
# executed once in each region that owns those boards.
PORTAL_SOURCE_OWNERS = {
    "remotive": "global_snapshot",
    "arbeitnow": "global_snapshot",
    "remoteok": "global_snapshot",
    "weworkremotely": "global_snapshot",
    "reliefweb": "global_snapshot",
    "getonbrd": "americas",
    "usajobs": "americas",
}
NATIONAL_SOURCE_OWNERS = {name: "global_snapshot" for name in NATIONAL_SOURCES}
SOURCE_OWNERSHIP = {
    "stapply": "global_snapshot",
    "stapply_parquet": "global_snapshot",
    "ats": "global_snapshot",
    "gcc_ats": "mena",
    **PORTAL_SOURCE_OWNERS,
    **NATIONAL_SOURCE_OWNERS,
}


def source_owner(source: str, region: str | None = None) -> str:
    """Return the designated owner region for a source."""
    key = str(source or "").strip().lower()
    if key in SOURCE_OWNERSHIP:
        return SOURCE_OWNERSHIP[key]
    if key == "jobspy":
        return region or "regional"
    return region or "unknown"


def owned_portal_feeds(region_name: str, feeds: list[str] | None = None) -> list[str]:
    """Return the feeds owned by ``region_name`` from ``feeds``."""
    out = []
    for feed in feeds or []:
        owner = PORTAL_SOURCE_OWNERS.get(str(feed).strip().lower(), region_name)
        if owner == region_name:
            out.append(feed)
    return out


def build_source_execution_plan() -> dict[str, list[str]]:
    """Return the centralized per-region source execution plan for a full sync."""
    plan: dict[str, list[str]] = {region: [] for region in (
        "global_snapshot", "americas", "europe", "mena", "apac", "africa_remote"
    )}
    plan["global_snapshot"].extend(["stapply", "ats"])
    plan["global_snapshot"].extend(sorted(PORTAL_SOURCE_OWNERS))
    # Only feeds owned by global snapshot are listed there; regional owners below.
    plan["global_snapshot"] = [s for s in plan["global_snapshot"] if PORTAL_SOURCE_OWNERS.get(s, "global_snapshot") == "global_snapshot"]
    plan["global_snapshot"].extend(sorted(NATIONAL_SOURCE_OWNERS))
    for feed, owner in PORTAL_SOURCE_OWNERS.items():
        if owner != "global_snapshot" and owner in plan:
            plan[owner].append(feed)
    for region in ("americas", "europe", "mena", "apac", "africa_remote"):
        plan[region].append("jobspy")
    return plan

# Human-readable access limitations for upstream filtering behaviour.
SOURCE_FILTER_LIMITATIONS = {
    "stapply": "country upstream; career family downstream only",
    "ats": "country downstream only (board catalog is global); career family downstream only",
    "canada_jobbank": "country upstream (CA only); career family downstream only",
    "nav": "country upstream (NO only); career family downstream only",
    "mustakbil": "country upstream (PK only); career family downstream only",
    "usajobs": "country upstream (US only); career family upstream via Keyword + downstream",
    "arbeitsagentur": "country upstream (DE only); career family upstream via was + downstream",
    "jobtech": "country upstream (SE only); career family upstream via q + downstream",
    "mycareersfuture": "country upstream (SG only); career family downstream only",
    "brightspyre": "country upstream (PK only); career family downstream only",
    "jobz_pk": "country upstream (PK only); career family downstream only",
    "paperpk": "country upstream (PK only); career family downstream only",
    "njp": "country upstream (PK only); career family downstream only",
    "oec": "country upstream (PK only); career family downstream only",
    "beoe": "country upstream (PK only); career family downstream only",
    "fpsc": "country upstream (PK only); career family downstream only",
    "ppsc": "country upstream (PK only); career family downstream only",
    "gcc_ats": "country upstream via registry (QA/AE/SA/KW/BH/OM/GCC); career family downstream only",
    "founditgulf": "country downstream only; career family downstream only",
    "qureos": "country upstream (AE only); career family downstream only",
    "laimoon": "country upstream (AE only); career family downstream only",
    "tanqeeb": "country downstream only; career family downstream only",
    "indeed_gcc": "country upstream (AE/SA/QA/KW/BH/OM only); career family downstream only",
    "gulftalent": "country downstream only; career family downstream only",
    "naukrigulf": "country downstream only; career family downstream only",
    "dubizzle_jobs": "country upstream (AE only); career family downstream only",
    "qatarliving": "country upstream (QA only); career family downstream only",
    "waytogulf": "country downstream only; career family downstream only",
    "expatriates": "country downstream only; career family downstream only",
    "jadarat": "country upstream (SA only); career family downstream only",
    "dubai_careers": "country upstream (AE only); career family downstream only",
    "kawader": "country upstream (QA only); career family downstream only",
    "oman_mol": "country upstream (OM only); career family downstream only",
    "bahrain_csb": "country upstream (BH only); career family downstream only",
    "kuwait_csc": "country upstream (KW only); career family downstream only",
    "remotive": "career family upstream via search + downstream; country downstream only",
    "arbeitnow": "career family upstream via search + downstream; country downstream only",
}


async def fetch_national_sources(region_name, chunk=0, chunks=1, country_filter=None, search_terms=None):
    """Fetch public national/global feeds for a region, isolating failures."""
    names = REGION_NATIONAL_SOURCES.get(region_name, [])
    if not names:
        return []
    # Global snapshot runs as N chunks; the feeds are not chunkable, so run
    # them once in the first chunk to avoid N-fold duplicate API consumption.
    if region_name == "global_snapshot" and chunks > 1 and chunk != 0:
        return []

    cf = (country_filter or "").strip().upper() or None
    selected = []
    for name in names:
        if NATIONAL_SOURCE_OWNERS.get(name, region_name) != region_name:
            continue
        src_country = SOURCE_COUNTRIES.get(name)
        if cf and src_country and src_country != cf:
            # Avoid unnecessary requests for excluded countries.
            continue
        fn = NATIONAL_SOURCES.get(name)
        if fn:
            selected.append((name, fn(search_terms=search_terms)))
    if not selected:
        return []

    results = await asyncio.gather(
        *(coro for _name, coro in selected), return_exceptions=True
    )
    out = []
    for (name, _coro), result in zip(selected, results):
        if isinstance(result, list):
            out.extend(result)
        elif isinstance(result, Exception):
            print(f"[{name}] unexpected exception: {result}")
            _finish_source(name, "national", [], error=result, country=SOURCE_COUNTRIES.get(name))
    return out


def _record_country_and_family(records, career_family="all"):
    """Apply country/career-family enrichment and filtering; return (kept, stats)."""
    kept = []
    seen_keys = set()
    duplicates = 0
    for r in records:
        if not r.get("country") or r.get("country") == "UNKNOWN":
            inferred = infer_country_from_location(r.get("location"))
            if inferred:
                r["country"] = inferred
                r["country_code"] = inferred
            elif not r.get("country"):
                r["country"] = "GLOBAL_REMOTE" if r.get("remote") else "UNKNOWN"
                r["country_code"] = r["country"]
        key = r.get("deduplication_key") or (r.get("source_id"), r.get("job_id"))
        if key in seen_keys:
            duplicates += 1
            continue
        seen_keys.add(key)
        kept.append(r)
    classified, rejected_family = career_taxonomy.filter_records(kept, career_family)
    return classified, {"duplicates_removed": duplicates, "rejected_by_career_family": rejected_family}


async def fetch_region_async(
    region_name,
    chunk=0,
    chunks=1,
    lookback_days=3,
    source_filter=None,
    country_filter=None,
    career_family="all",
    apply_filters=True,
):
    regions = load_regions()
    region_cfg = dict(regions["regions"].get(region_name, {}) or {})
    source_filter = (source_filter or "all").strip().lower() or "all"
    country = (country_filter or "").strip().upper() or None
    try:
        family = career_taxonomy.normalize_family(career_family)
    except ValueError:
        family = "all"
    terms = career_taxonomy.search_terms(family)
    out = []

    def _source_enabled(name: str) -> bool:
        return source_filter in ("", "all", name.lower())

    def _ats_requested() -> bool:
        return source_filter in ("", "all", "ats") or source_filter in ATS_SOURCE_NAMES

    if region_name == "global_snapshot":
        # Layer a: stapply global snapshot (chunkable, incremental, country upstream)
        if _source_enabled("stapply") or _source_enabled("stapply_parquet"):
                stapply_kwargs = dict(
                    chunk=chunk,
                    chunks=chunks,
                    lookback_days=lookback_days,
                    country_filter=country,
                )
                try:
                    stapply_params = inspect.signature(fetch_stapply).parameters
                except (TypeError, ValueError):
                    stapply_params = {}
                accepts_family = "career_family" in stapply_params or any(
                    p.kind == inspect.Parameter.VAR_KEYWORD for p in stapply_params.values()
                )
                if accepts_family:
                    stapply_kwargs["career_family"] = family
                out.extend(fetch_stapply(None, **stapply_kwargs))
        # Layer b: ATS boards are chunkable by slug, so every matrix chunk polls
        # its own slice of the approved catalog.
        if _ats_requested():
            try:
                slugs = load_slugs()
                ats_records = await fetch_ats_all(slugs, chunk=chunk, chunks=chunks)
                if source_filter not in ("", "all", "ats"):
                    ats_records = [r for r in ats_records if str(r.get("source", "")).lower() == source_filter]
                out.extend(ats_records)
            except Exception as e:
                print(f"[ats] {e}")
                _finish_source("ats", "employer_ats", [], error=e)
        # Layer c: portals and national APIs are single calls, not chunkable, so
        # run them once in the first chunk instead of hitting them six times.
        if chunk == 0:
            portal_cfg = {"feeds": ["remotive", "arbeitnow", "remoteok", "weworkremotely", "reliefweb"], "countries": []}
            portal_records = await fetch_portals(portal_cfg, country_filter=country, search_terms=terms)
            if source_filter not in ("", "all", "portals"):
                portal_records = [r for r in portal_records if str(r.get("source", "")).lower() == source_filter]
            elif source_filter in PORTAL_FEEDS and source_filter in {"remotive", "arbeitnow", "remoteok", "weworkremotely"}:
                pass
            out.extend(portal_records)
            national_records = await fetch_national_sources(
                region_name, chunk=chunk, chunks=chunks, country_filter=country, search_terms=terms
            )
            if source_filter not in ("", "all"):
                national_records = [r for r in national_records if str(r.get("source", "")).lower() == source_filter]
            out.extend(national_records)
    else:
        # Regional runs: jobspy + configured portals + regional national feeds
        if _source_enabled("jobspy"):
            out.extend(fetch_jobspy(region_name, region_cfg, country_filter=country, search_terms=terms))
        feeds = owned_portal_feeds(region_name, list(region_cfg.get("feeds", []) or []))
        portal_requested = (
            _source_enabled("portals")
            or any(_source_enabled(f) for f in feeds)
            or source_filter in PORTAL_FEEDS
            or (country == "US" and source_filter in ("", "all"))
        )
        if portal_requested:
            owned_cfg = dict(region_cfg)
            owned_cfg["feeds"] = feeds
            portal_records = await fetch_portals(owned_cfg, country_filter=country, search_terms=terms)
            if source_filter not in ("", "all", "portals"):
                portal_records = [r for r in portal_records if str(r.get("source", "")).lower() == source_filter]
            out.extend(portal_records)
        if chunk == 0:
            national_records = await fetch_national_sources(
                region_name, chunk=chunk, chunks=chunks, country_filter=country, search_terms=terms
            )
            if source_filter not in ("", "all"):
                national_records = [r for r in national_records if str(r.get("source", "")).lower() == source_filter]
            out.extend(national_records)
            if region_name == "mena":
                if _source_enabled("gcc_ats"):
                    try:
                        import gcc_ats
                        gcc_limit = int(os.getenv("GCC_MAX_JOBS_PER_EMPLOYER", "200"))
                        out.extend(await gcc_ats.fetch_gcc_records(country_filter=country, limit=gcc_limit))
                    except Exception as e:
                        print(f"[gcc_ats] {e}")
                        _finish_source("gcc_ats", "gcc_employer_ats", [], error=e)
                out.extend(await fetch_gcc_secondary_boards(source_filter, country))

    stats = {"records_before_country_filter": len(out)}
    if country and apply_filters:
        before = len(out)
        out = [r for r in out if str(r.get("country") or "").upper() == country]
        stats["rejected_by_country"] = before - len(out)
    if apply_filters:
        kept, extra = _record_country_and_family(out, family)
        out = kept
        stats.update(extra)
    stats["records_after_filters"] = len(out)
    fetch_region_async.last_stats = {  # type: ignore[attr-defined]
        **stats,
        "country_filter": country,
        "career_family": family,
        "search_terms": terms,
        "filter_limitations": dict(SOURCE_FILTER_LIMITATIONS),
    }
    return out


def fetch_region(
    region_name,
    chunk=0,
    chunks=1,
    lookback_days=3,
    source_filter=None,
    country_filter=None,
    career_family="all",
):
    return asyncio.run(
        fetch_region_async(
            region_name,
            chunk=chunk,
            chunks=chunks,
            lookback_days=lookback_days,
            source_filter=source_filter,
            country_filter=country_filter,
            career_family=career_family,
        )
    )


def write_jsonl(records, path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as f:
        for r in records:
            f.write(json.dumps(r, default=str, ensure_ascii=False) + "\n")


def _known_country_codes() -> set[str]:
    try:
        data = json.loads(COUNTRY_REGISTRY_PATH.read_text(encoding="utf-8"))
        codes = {str(c.get("country_code") or "").upper() for c in data.get("countries", [])}
        codes.add("GLOBAL_REMOTE")
        return {c for c in codes if c}
    except Exception:
        return set()


def _valid_source_values() -> set[str]:
    values = {"all", "stapply", "stapply_parquet", "ats", "portals", "jobspy", "gcc_ats"}
    values.update(GCC_SECONDARY_BOARDS.keys())
    values.update({"dubizzle_jobs", "indeed_gcc"})
    values.update(NATIONAL_SOURCES.keys())
    values.update(ATS_SOURCE_NAMES)
    values.update(PORTAL_FEEDS)
    return values


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description=(
            "Fetch normalized job records from public sources. "
            "--country filters upstream where the source supports it and downstream otherwise. "
            "--career-family passes search terms upstream where supported and classifies/filters downstream."
        )
    )
    parser.add_argument("--region", default="global_snapshot", help="Region key from data/regions.json")
    parser.add_argument(
        "--country",
        default="",
        help="ISO country code (e.g. PK, IN, QA, CA, US). Applied upstream where supported, downstream otherwise.",
    )
    parser.add_argument(
        "--source",
        default="all",
        help="Source filter: all, stapply, ats, portals, jobspy, a national source id, or an ATS type.",
    )
    parser.add_argument(
        "--career-family",
        default="all",
        help=(
            "Career family id or display name (e.g. data-engineering, business-intelligence, all). "
            "Search terms are passed upstream where supported; records are classified and filtered downstream."
        ),
    )
    parser.add_argument("--chunk", type=int, default=0, help="0-based shard index")
    parser.add_argument("--chunks", type=int, default=1, help="Total shard count")
    parser.add_argument("--lookback-days", type=int, default=3, help="Only include records posted within N days (0 = no limit)")
    parser.add_argument("--full-refresh", action="store_true", help="Disable lookback window filtering")
    parser.add_argument("--incremental", action="store_true", help="Use --lookback-days incremental window")
    parser.add_argument("--output", default=None, help="Output JSONL path")
    parser.add_argument("--manifest", default=None, help="Source execution manifest JSON path (default: alongside output)")
    parser.add_argument("--no-health-gate", action="store_true", help="Write the manifest but exit 0 regardless of health policy")
    return parser


def main(argv=None):
    parser = build_parser()
    args = parser.parse_args(argv)

    if args.full_refresh and args.incremental:
        parser.error("Use only one of --full-refresh or --incremental")
    if args.chunks < 1 or args.chunk < 0 or args.chunk >= args.chunks:
        parser.error(f"invalid chunk {args.chunk} for chunks={args.chunks}")

    country = (args.country or "").strip().upper()
    if country:
        known = _known_country_codes()
        if known and country not in known:
            parser.error(f"invalid --country {args.country!r}: not an ISO country code in data/country_registry.json")
    else:
        country = ""

    try:
        family = career_taxonomy.normalize_family(args.career_family)
    except ValueError as exc:
        parser.error(str(exc))

    source = (args.source or "all").strip().lower()
    if source not in _valid_source_values():
        parser.error(f"invalid --source {args.source!r}; valid values: {', '.join(sorted(_valid_source_values()))}")

    regions_cfg = load_regions()
    if args.region not in regions_cfg.get("regions", {}):
        parser.error(f"invalid --region {args.region!r}; valid regions: {', '.join(sorted(regions_cfg.get('regions', {})))} ")

    lookback_days = args.lookback_days
    if args.full_refresh:
        lookback_days = 0
    elif args.incremental:
        lookback_days = args.lookback_days

    source_runtime.reset_executions()
    records = fetch_region(
        args.region,
        chunk=args.chunk,
        chunks=args.chunks,
        lookback_days=lookback_days,
        source_filter=source,
        country_filter=country or None,
        career_family=family,
    )

    if args.output:
        out_path = Path(args.output)
    else:
        suffix = f"_{country.lower()}" if country else ""
        out_path = ROOT / "data" / f"fetched_{args.region}{suffix}.jsonl"
    write_jsonl(records, out_path)

    stats = getattr(fetch_region_async, "last_stats", {}) or {}
    manifest = source_runtime.build_source_manifest(
        region=args.region,
        country=country or None,
        career_family=family,
        source_filter=source,
        chunk=args.chunk,
        chunks=args.chunks,
        records=records,
    )
    manifest["filtering"] = stats
    manifest["verification"] = get_last_slug_info()
    policy = dict(source_runtime.DEFAULT_HEALTH_POLICY)
    manifest["health"] = source_runtime.evaluate_health_policy(manifest, policy)
    manifest_path = Path(args.manifest) if args.manifest else out_path.with_name("source_manifest.json")
    source_runtime.write_manifest(manifest, manifest_path)

    print(
        f"Fetched {len(records)} records -> {out_path} "
        f"(region={args.region}, country={country or 'all'}, source={source}, "
        f"career_family={family}, lookback_days={lookback_days})"
    )
    print(
        "Source status summary: "
        f"attempted={manifest['sources_attempted']} succeeded={manifest['sources_succeeded']} "
        f"empty_valid={manifest['sources_empty_valid']} failed={manifest['sources_failed']} "
        f"blocked={manifest['sources_blocked']} skipped={manifest['sources_skipped']}; "
        f"health={manifest['health']['outcome']}"
    )
    for reason in manifest["health"]["reasons"]:
        print(f"[health] {reason}")
    if not args.no_health_gate and manifest["health"]["exit_code"] != 0:
        raise SystemExit(manifest["health"]["exit_code"])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
