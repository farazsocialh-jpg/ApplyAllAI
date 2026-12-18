#!/usr/bin/env python3
"""Controlled live validation for ingestion sources.

This is intentionally separate from the CI test suite: CI must not depend on
third-party availability.  Run manually (or in a dedicated workflow) with a
bounded timeout per source.  The report records actual statuses and record
counts; blocked/unavailable sources are reported honestly.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import fetch_sources as fs  # noqa: E402
import source_runtime as sr  # noqa: E402


def _first_verified_slug(ats: str) -> str | None:
    try:
        data = json.loads((ROOT / "data" / "verified_boards.json").read_text(encoding="utf-8"))
        for b in data.get("boards") or []:
            if b.get("ats") == ats and b.get("slug"):
                return str(b["slug"])
    except Exception:
        return None
    return None


def build_subjects(selected: list[str] | None = None):
    verified = json.loads((ROOT / "data" / "verified_boards.json").read_text(encoding="utf-8"))
    board_by_ats = {}
    for b in verified.get("boards") or []:
        board_by_ats.setdefault(b.get("ats"), b.get("slug"))
    subjects = []

    def add(source_id, market, country, coro_factory):
        subjects.append(
            {"source_id": source_id, "market": market, "country": country, "factory": coro_factory}
        )

    add("mustakbil", "Pakistan", "PK", lambda: fs.fetch_mustakbil_rss())
    add("canada_jobbank", "Canada", "CA", lambda: fs.fetch_canada_jobbank(limit=25))
    add("nav", "Europe/Norway", "NO", lambda: fs.fetch_nav_feed())
    add("arbeitsagentur", "Europe/Germany", "DE", lambda: fs.fetch_arbeitsagentur())
    add("jobtech", "Europe/Sweden", "SE", lambda: fs.fetch_jobtech())
    add("arbeitnow", "Europe", "DE", lambda: fs.fetch_arbeitnow())
    add("remotive", "Global remote", "GLOBAL_REMOTE", lambda: fs.fetch_remotive())
    add("remoteok", "Global remote", "GLOBAL_REMOTE", lambda: fs.fetch_remoteok())
    add("weworkremotely", "Global remote", "GLOBAL_REMOTE", lambda: fs.fetch_weworkremotely_rss())
    add("himalayas", "Global remote", "GLOBAL_REMOTE", lambda: fs.fetch_himalayas())
    add("jobicy", "Global remote", "GLOBAL_REMOTE", lambda: fs.fetch_jobicy())
    add("workingnomads", "Global remote", "GLOBAL_REMOTE", lambda: fs.fetch_workingnomads())
    add("themuse", "Global", "GLOBAL", lambda: fs.fetch_themuse())
    add("getonbrd", "LATAM/remote", "GLOBAL", lambda: fs.fetch_getonbrd())
    add("reliefweb", "Global humanitarian", "GLOBAL", lambda: fs.fetch_reliefweb())
    add("usajobs", "United States", "US", lambda: fs.fetch_usajobs())
    if board_by_ats.get("greenhouse"):
        add("ats_greenhouse", "Global ATS", "GLOBAL", lambda: fs.fetch_greenhouse([(board_by_ats["greenhouse"], None)]))
    if board_by_ats.get("ashby"):
        add("ats_ashby", "Global ATS", "GLOBAL", lambda: fs.fetch_ashby([(board_by_ats["ashby"], None)]))
    if selected:
        subjects = [s for s in subjects if s["source_id"] in selected]
    return subjects


async def run(selected, timeout_seconds, stapply_chunk, stapply_chunks, stapply_lookback):
    sr.reset_executions()
    results = []
    subjects = build_subjects(selected)
    for subj in subjects:
        start = time.monotonic()
        records = []
        error = None
        try:
            records = await asyncio.wait_for(subj["factory"](), timeout=timeout_seconds)
        except Exception as exc:
            error = f"{type(exc).__name__}: {exc}"
            sr.record_result(sr.SourceResult(
                source_id=subj["source_id"], country=subj["country"], status=sr.FAILED,
                error_type="live_timeout_or_error", error_message=error, retry_eligible=True,
                finished_at=sr.now_iso(), started_at=sr.now_iso(),
                duration_ms=int((time.monotonic() - start) * 1000),
            ))
        executions = [e for e in sr.get_executions() if e["source_id"] == subj["source_id"]]
        ex = executions[-1] if executions else {}
        sample = records[0] if records else None
        results.append({
            "source_id": subj["source_id"],
            "market": subj["market"],
            "country": subj["country"],
            "status": ex.get("status", "FAILED" if error else "UNKNOWN"),
            "http_status": ex.get("http_status"),
            "records": len(records),
            "duration_ms": ex.get("duration_ms", int((time.monotonic() - start) * 1000)),
            "error": ex.get("error_message") or error,
            "sample": {k: sample.get(k) for k in ("title", "company", "country", "source_id", "posted_at")} if sample else None,
            "career_family_sample": sample.get("career_family") if sample else None,
        })
        print(f"{subj['source_id']:<16} {results[-1]['status']:<22} records={len(records):<5} http={results[-1]['http_status']} error={str(results[-1]['error'] or '')[:80]}")

    if not selected or "stapply" in selected:
        start = time.monotonic()
        try:
            from concurrent.futures import ThreadPoolExecutor

            loop = asyncio.get_running_loop()
            with ThreadPoolExecutor(max_workers=1) as pool:
                rows = await asyncio.wait_for(
                    loop.run_in_executor(
                        pool,
                        lambda: fs.fetch_stapply(None, chunk=stapply_chunk, chunks=stapply_chunks, lookback_days=stapply_lookback),
                    ),
                    timeout=max(timeout_seconds * 3, 180),
                )
        except Exception as exc:
            rows = []
            sr.record_result(sr.SourceResult(
                source_id="stapply", region="global_snapshot", status=sr.FAILED,
                error_type="live_timeout_or_error", error_message=f"{type(exc).__name__}: {exc}",
                finished_at=sr.now_iso(), started_at=sr.now_iso(),
                duration_ms=int((time.monotonic() - start) * 1000),
            ))
        ex = [e for e in sr.get_executions() if e["source_id"] == "stapply"][-1]
        results.append({
            "source_id": "stapply",
            "market": "Global snapshot",
            "country": "GLOBAL",
            "status": ex.get("status"),
            "http_status": ex.get("http_status"),
            "records": len(rows),
            "duration_ms": ex.get("duration_ms"),
            "error": ex.get("error_message"),
            "metadata": {"chunk": stapply_chunk, "chunks": stapply_chunks, "lookback_days": stapply_lookback,
                         "records_discovered": ex.get("records_discovered"),
                         "records_rejected": ex.get("records_rejected"),
                         "duplicates": ex.get("duplicates")},
            "sample": {k: rows[0].get(k) for k in ("title", "company", "country", "source_id")} if rows else None,
        })
        print(f"{'stapply':<16} {results[-1]['status']:<22} records={len(rows):<5} chunk={stapply_chunk}/{stapply_chunks}")
    return results


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--source", action="append", default=None, help="Limit to source ids (repeatable)")
    ap.add_argument("--timeout-seconds", type=float, default=60.0)
    ap.add_argument("--stapply-chunk", type=int, default=0)
    ap.add_argument("--stapply-chunks", type=int, default=6)
    ap.add_argument("--stapply-lookback-days", type=int, default=7)
    ap.add_argument("--output", default="live_validation_report.json")
    args = ap.parse_args(argv)
    results = asyncio.run(run(args.source, args.timeout_seconds, args.stapply_chunk, args.stapply_chunks, args.stapply_lookback_days))
    report = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "results": results,
        "summary": {
            "sources_tested": len(results),
            "operational": sum(1 for r in results if r["status"] in (sr.SUCCESS, sr.SUCCESS_WITH_WARNINGS, sr.EMPTY_VALID)),
            "failed": sum(1 for r in results if r["status"] in (sr.FAILED, sr.BLOCKED_EXTERNAL)),
            "skipped_configuration": sum(1 for r in results if r["status"] == sr.SKIPPED_CONFIGURATION),
            "total_records": sum(r["records"] for r in results),
        },
    }
    Path(args.output).write_text(json.dumps(report, indent=2, ensure_ascii=False, default=str), encoding="utf-8")
    print("SUMMARY", json.dumps(report["summary"]))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
