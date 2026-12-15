"""Versioned job dataset helpers (Phase 3).

Provides schema validation, metadata construction and expired-job handling for
the Hugging Face (or local) job dataset.  No network or HF SDK dependency is
required; callers handle actual upload.
"""

from __future__ import annotations

import hashlib
import json
from datetime import datetime, timezone
from typing import Any, Iterable

from .job_index import NormalizedJob

DATASET_SCHEMA_VERSION = "1.0"


class DatasetValidationError(ValueError):
    pass


REQUIRED_FIELDS = ("source", "title", "company", "job_url")


def validate_job_record(record: dict[str, Any]) -> list[str]:
    errors: list[str] = []
    for field in REQUIRED_FIELDS:
        if not record.get(field):
            errors.append(f"missing required field: {field}")
    # salary sanity
    smin = record.get("salary_min")
    smax = record.get("salary_max")
    if smin is not None and smax is not None:
        try:
            if float(smin) > float(smax):
                errors.append("salary_min > salary_max")
        except (TypeError, ValueError):
            errors.append("salary fields must be numeric")
    # url sanity
    url = record.get("job_url") or record.get("canonical_url")
    if url and not str(url).lower().startswith(("http://", "https://")):
        errors.append("job_url must be http(s)")
    return errors


def normalized_job_to_record(job: NormalizedJob) -> dict[str, Any]:
    return {
        "source": job.source,
        "source_job_id": job.source_job_id,
        "title": job.title,
        "company": job.company,
        "location_text": job.location_text,
        "country": job.country,
        "country_name": job.country_name,
        "city_name": job.city_name,
        "work_mode": job.work_mode,
        "employment_type": job.employment_type,
        "eligible_countries": list(job.eligible_countries),
        "skills": list(job.skills),
        "salary_min": str(job.salary_min) if job.salary_min is not None else None,
        "salary_max": str(job.salary_max) if job.salary_max is not None else None,
        "salary_currency": job.salary_currency,
        "description": job.description,
        "posted_at": job.posted_at.isoformat() if job.posted_at else None,
        "expires_at": job.expires_at.isoformat() if job.expires_at else None,
        "closing_at": job.closing_at.isoformat() if job.closing_at else None,
        "job_url": job.job_url,
        "canonical_url": job.canonical_url,
        "fingerprint": job.fingerprint,
        "role_family": job.role_family,
        "raw": job.raw,
    }


def validate_dataset(records: Iterable[dict[str, Any]]) -> dict[str, Any]:
    """Validate a list of job records. Returns summary dict."""
    records = list(records)
    errors: list[dict[str, Any]] = []
    for i, rec in enumerate(records):
        errs = validate_job_record(rec)
        if errs:
            errors.append({"index": i, "errors": errs})
    # duplicate fingerprints
    seen_fp: set[str] = set()
    dupes: list[int] = []
    for i, rec in enumerate(records):
        fp = rec.get("fingerprint") or rec.get("canonical_url")
        if fp and fp in seen_fp:
            dupes.append(i)
        if fp:
            seen_fp.add(fp)
    return {
        "schema_version": DATASET_SCHEMA_VERSION,
        "total": len(records),
        "valid": len(records) - len(errors),
        "errors": errors,
        "duplicate_count": len(dupes),
        "duplicate_indices": dupes,
        "ok": not errors and not dupes,
    }


def build_dataset_metadata(
    *,
    record_count: int,
    sources: dict[str, int],
    collection_started_at: datetime | None = None,
    collection_finished_at: datetime | None = None,
    schema_version: str = DATASET_SCHEMA_VERSION,
) -> dict[str, Any]:
    now = datetime.now(timezone.utc)
    payload = {
        "schema_version": schema_version,
        "record_count": int(record_count),
        "sources": dict(sorted(sources.items())),
        "collection_started_at": (collection_started_at or now).isoformat(),
        "collection_finished_at": (collection_finished_at or now).isoformat(),
        "published_at": now.isoformat(),
    }
    # Reproducible checksum of metadata (excluding published_at? keep deterministic-ish).
    digest = hashlib.sha256(json.dumps(payload, sort_keys=True).encode()).hexdigest()
    payload["checksum"] = digest
    return payload


def split_expired(
    records: Iterable[dict[str, Any]], *, now: datetime | None = None
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    """Split records into (active, expired) based on expires_at/closing_at."""
    now = now or datetime.now(timezone.utc)
    active: list[dict[str, Any]] = []
    expired: list[dict[str, Any]] = []
    for rec in records:
        exp = rec.get("expires_at") or rec.get("closing_at")
        if exp:
            try:
                dt = datetime.fromisoformat(str(exp).replace("Z", "+00:00"))
                if dt.tzinfo is None:
                    dt = dt.replace(tzinfo=timezone.utc)
                if dt < now:
                    expired.append(rec)
                    continue
            except (ValueError, TypeError):
                pass
        active.append(rec)
    return active, expired


def validate_no_test_fixtures(records: Iterable[dict[str, Any]]) -> list[str]:
    """Heuristic guard: flag records that look like test fixtures."""
    problems: list[str] = []
    for i, rec in enumerate(records):
        title = str(rec.get("title") or "").lower()
        company = str(rec.get("company") or "").lower()
        if "test" in title and "fixture" in title:
            problems.append(f"record {i} looks like a test fixture")
        if company in {"test", "fixture", "example", "acme test"}:
            problems.append(f"record {i} has fixture-like company")
        url = str(rec.get("job_url") or "")
        if "example.com" in url or "localhost" in url:
            problems.append(f"record {i} has non-production URL")
    return problems


__all__ = [
    "DATASET_SCHEMA_VERSION",
    "DatasetValidationError",
    "build_dataset_metadata",
    "normalized_job_to_record",
    "split_expired",
    "validate_dataset",
    "validate_job_record",
    "validate_no_test_fixtures",
]
