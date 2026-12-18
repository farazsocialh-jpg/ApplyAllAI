"""Export a versioned, validated job dataset (Phase 3).

Reads jobs from the Postgres catalog (or a JSON input) and writes a
validated, metadata-stamped dataset directory suitable for publication to
Hugging Face (or any object store).

Usage::

    NEON_DATABASE_URL=... python3 -m backend.app.export_dataset --out ./dataset
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from datetime import datetime, timezone

from .services.dataset import (
    build_dataset_metadata,
    normalized_job_to_record,
    split_expired,
    validate_dataset,
    validate_no_test_fixtures,
)
from .services.job_index import get_job_index


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Export a versioned job dataset.")
    parser.add_argument("--out", required=True, help="output directory")
    parser.add_argument("--limit", type=int, default=100000)
    parser.add_argument("--include-expired", action="store_true")
    args = parser.parse_args(argv)

    dsn = os.environ.get("NEON_DATABASE_URL", "").strip() or os.environ.get("DATABASE_URL", "").strip()
    if dsn:
        os.environ["DATABASE_URL"] = dsn
    index = get_job_index()
    jobs = index.query(limit=args.limit)
    records = [normalized_job_to_record(j) for j in jobs]

    fixture_problems = validate_no_test_fixtures(records)
    if fixture_problems:
        print("Fixture-like records detected:", file=sys.stderr)
        for p in fixture_problems:
            print("  " + p, file=sys.stderr)
        return 4

    active, expired = split_expired(records)
    published = active if not args.include_expired else records

    summary = validate_dataset(published)
    if not summary["ok"]:
        print("Dataset validation failed:", file=sys.stderr)
        print(json.dumps(summary, indent=2), file=sys.stderr)
        return 5

    import pathlib

    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    with (out / "jobs.jsonl").open("w", encoding="utf-8") as fh:
        for rec in published:
            fh.write(json.dumps(rec, ensure_ascii=False) + "\n")

    sources: dict[str, int] = {}
    for rec in published:
        sources[rec.get("source", "unknown")] = sources.get(rec.get("source", "unknown"), 0) + 1

    meta = build_dataset_metadata(record_count=len(published), sources=sources)
    meta["expired_count"] = len(expired)
    meta["active_count"] = len(active)
    with (out / "metadata.json").open("w", encoding="utf-8") as fh:
        json.dump(meta, fh, indent=2, ensure_ascii=False)

    print(json.dumps({"records": len(published), "expired": len(expired), "validation": summary}, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
