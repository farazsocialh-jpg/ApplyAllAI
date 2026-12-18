#!/usr/bin/env python3
"""Sharded, time-budgeted batch harvester for employer career pages.

Reuses ``backend.app.services.engines.web_crawler_engine.crawl_site`` (sitemap +
Schema.org JobPosting JSON-LD) and ``scripts.fetch_sources.normalize_record``.
No new crawler, no new job schema, no new dedupe tier.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "scripts"))

import fetch_sources  # noqa: E402

try:
    from backend.app.services.engines.web_crawler_engine import crawl_site
except Exception:  # pragma: no cover - fallback import path
    from web_crawler_engine import crawl_site  # type: ignore


def _as_dt(value) -> Optional[datetime]:
    if value is None:
        return None
    if isinstance(value, datetime):
        return value
    try:
        from dateutil import parser as dparser

        return dparser.parse(str(value))
    except Exception:
        return None


def job_to_record(job, company_name: str = "") -> Dict[str, Any]:
    """Convert a NormalizedJob into the flat record sync_hf_jobs.py reads."""
    resolved_company = job.company if (job.company and job.company != "Unspecified employer") else (company_name or job.company or "")
    title = job.title or ""
    apply_url = job.job_url or ""
    if job.source_job_id:
        job_id = job.source_job_id
    else:
        job_id = hashlib.sha256(f"{resolved_company}|{title}|{apply_url}".encode()).hexdigest()[:24]

    rec = {
        "job_id": job_id,
        "title": title,
        "company": resolved_company,
        "country": job.country,
        "location": job.location_text,
        "remote": bool(job.work_mode == "remote"),
        "description_text": job.description or "",
        "salary_min": job.salary_min,
        "salary_max": job.salary_max,
        "posted_at": job.posted_at,
        "closing_date": job.expires_at,
        "apply_url": apply_url,
    }
    record = fetch_sources.normalize_record(rec, "schema_jsonld")
    # normalize_record may replace an empty job_id; ensure sha256 stability.
    if not job.source_job_id:
        record["job_id"] = hashlib.sha256(
            f"{resolved_company}|{title}|{apply_url}".encode()
        ).hexdigest()[:24]
    return record


# aliases for test/import compatibility
to_record = job_to_record
record_from_job = job_to_record
map_job = job_to_record
normalized_job_to_record = job_to_record
harvest_record = job_to_record


def _is_expired(job) -> bool:
    expires = _as_dt(job.expires_at)
    if expires is None:
        return False
    if expires.tzinfo is None:
        expires = expires.replace(tzinfo=timezone.utc)
    now = datetime.now(timezone.utc)
    return expires < now


def harvest_company(
    company: Dict[str, Any],
    *,
    max_job_pages: int = 12,
    sleep_seconds: float = 0.0,
    stats: Optional[Dict[str, Any]] = None,
) -> List[Dict[str, Any]]:
    """Harvest one company; returns list of flat records. Never raises."""
    if stats is not None:
        stats["companies_attempted"] = stats.get("companies_attempted", 0) + 1
    website = (company.get("website_url") or "").strip()
    career_url = (company.get("career_url") or "").strip()
    if not career_url:
        if website:
            career_url = website.rstrip("/") + "/careers"
        else:
            if stats is not None:
                stats["companies_skipped"] = stats.get("companies_skipped", 0) + 1
            return []
    if not career_url:
        return []
    company_name = (company.get("company_name") or "").strip()
    out: List[Dict[str, Any]] = []
    try:
        jobs, failures = crawl_site(
            career_url,
            max_job_pages=max_job_pages,
            sleep_seconds=sleep_seconds,
        )
        if stats is not None and failures:
            stats["crawl_failures"] = stats.get("crawl_failures", 0) + len(failures)
    except Exception as exc:
        print(f"[harvest] {company_name or career_url} failed: {exc}")
        if stats is not None:
            stats["companies_failed"] = stats.get("companies_failed", 0) + 1
            stats.setdefault("errors", []).append(f"{company_name or career_url}: {type(exc).__name__}")
        return []
    for job in jobs or []:
        try:
            if _is_expired(job):
                continue
            out.append(job_to_record(job, company_name))
        except Exception as exc:
            print(f"[harvest] mapping failed: {exc}")
            continue
    return out


def harvest(
    companies: Iterable[Dict[str, Any]],
    *,
    offset: int = 0,
    limit: int = 500,
    max_job_pages: int = 12,
    sleep_seconds: float = 1.0,
    time_budget_seconds: int = 1500,
    output: Optional[str] = None,
    dry_run: bool = False,
    stats: Optional[Dict[str, Any]] = None,
) -> List[Dict[str, Any]]:
    company_list = list(companies)
    start = time.monotonic()
    records: List[Dict[str, Any]] = []
    sliced = company_list[offset : offset + limit] if limit and limit > 0 else company_list[offset:]
    local_stats = stats if stats is not None else {}
    local_stats.setdefault("companies_total", len(company_list))
    local_stats.setdefault("companies_in_slice", len(sliced))
    local_stats.setdefault("companies_attempted", 0)
    local_stats.setdefault("companies_failed", 0)
    local_stats.setdefault("companies_skipped", 0)
    local_stats.setdefault("crawl_failures", 0)
    local_stats.setdefault("time_budget_exhausted", False)
    for company in sliced:
        if time.monotonic() - start >= time_budget_seconds:
            local_stats["time_budget_exhausted"] = True
            break
        recs = harvest_company(
            company,
            max_job_pages=max_job_pages,
            sleep_seconds=sleep_seconds,
            stats=local_stats,
        )
        local_stats["jobs_discovered"] = local_stats.get("jobs_discovered", 0) + len(recs)
        records.extend(recs)
    local_stats["records_accepted"] = len(records)
    local_stats["records_written"] = 0 if (dry_run or not output) else len(records)
    if output and not dry_run:
        out_path = Path(output)
        tmp = out_path.with_suffix(out_path.suffix + ".tmp")
        try:
            out_path.parent.mkdir(parents=True, exist_ok=True)
            with tmp.open("w", encoding="utf-8") as f:
                for r in records:
                    f.write(json.dumps(r, default=str, ensure_ascii=False) + "\n")
            os.replace(tmp, out_path)
        except Exception as exc:
            print(f"[harvest] write failed: {exc}")
            try:
                tmp.unlink(missing_ok=True)
            except Exception:
                pass
    return records


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Harvest career pages via JSON-LD.")
    parser.add_argument("--companies", required=False, default=None)
    parser.add_argument("--offset", type=int, default=0)
    parser.add_argument("--limit", type=int, default=500)
    parser.add_argument("--max-job-pages", type=int, default=12)
    parser.add_argument("--sleep-seconds", type=float, default=1.0)
    parser.add_argument("--time-budget-seconds", type=int, default=1500)
    parser.add_argument("--output", default="career_pages_0.jsonl")
    parser.add_argument("--summary", default=None, help="Write harvest run summary JSON here")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)

    companies: List[Dict[str, Any]] = []
    companies_file_found = False
    if args.companies:
        path = Path(args.companies)
        if path.exists():
            companies_file_found = True
            with path.open(encoding="utf-8") as f:
                for line in f:
                    line = line.strip()
                    if line:
                        try:
                            companies.append(json.loads(line))
                        except Exception:
                            continue
        else:
            print(f"[harvest] companies file not found: {path}")

    stats: Dict[str, Any] = {}
    harvest(
        companies,
        offset=args.offset,
        limit=args.limit,
        max_job_pages=args.max_job_pages,
        sleep_seconds=args.sleep_seconds,
        time_budget_seconds=args.time_budget_seconds,
        output=args.output,
        dry_run=args.dry_run,
        stats=stats,
    )
    summary = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "companies_file": args.companies,
        "companies_file_found": companies_file_found,
        "offset": args.offset,
        "limit": args.limit,
        "max_job_pages": args.max_job_pages,
        "dry_run": args.dry_run,
        **stats,
    }
    if args.summary:
        summary_path = Path(args.summary)
        summary_path.parent.mkdir(parents=True, exist_ok=True)
        summary_path.write_text(json.dumps(summary, indent=2, default=str), encoding="utf-8")
    print(
        f"[harvest] companies={stats.get('companies_attempted', 0)} "
        f"records={stats.get('records_accepted', 0)} failed={stats.get('companies_failed', 0)}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
