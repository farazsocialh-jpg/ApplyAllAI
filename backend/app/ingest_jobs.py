"""CLI entrypoint for paginated, zero-cost job ingestion.

Designed for a scheduled GitHub Actions run (every six hours) against Neon
Postgres, so the 512 MB SnapDeploy API container can sleep without the catalog
going stale.

Usage::

    NEON_DATABASE_URL=postgresql://... python3 -m backend.app.ingest_jobs
    python3 -m backend.app.ingest_jobs --dry-run --pages 1

Exit codes: 0 success, 2 missing database URL, 3 storage unavailable.
"""

from __future__ import annotations

import argparse
import json
import logging
import os
import sys
import time

logger = logging.getLogger(__name__)

from .services.ingestion import DEFAULT_PAGES, DEFAULT_PER_FEED, ingest_all, parse_ats_boards


def _database_url() -> str:
    return (
        os.environ.get("NEON_DATABASE_URL", "").strip()
        or os.environ.get("DATABASE_URL", "").strip()
    )


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Ingest zero-key global jobs into the catalog.")
    parser.add_argument("--pages", type=int, default=DEFAULT_PAGES, help="pages per paginated source")
    parser.add_argument("--per-feed", type=int, default=DEFAULT_PER_FEED, help="rows per page (max 100)")
    parser.add_argument("--query", default="", help="optional search term for query-based feeds")
    parser.add_argument("--no-ats", action="store_true", help="skip public Greenhouse/Lever/Ashby boards")
    parser.add_argument("--no-hn", action="store_true", help="skip HN Who is Hiring")
    parser.add_argument("--boards", default=None, help="greenhouse:stripe,lever:plaid,ashby:linear")
    parser.add_argument("--ats-max-boards", type=int, default=120)
    parser.add_argument("--dry-run", action="store_true", help="fetch and dedupe without writing to the database")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    dsn = _database_url()
    if not args.dry_run:
        if not dsn.startswith(("postgres://", "postgresql://")):
            print(
                "NEON_DATABASE_URL (or DATABASE_URL) must be a Postgres connection string.",
                file=sys.stderr,
            )
            return 2
        # The shared index factory reads DATABASE_URL.
        os.environ["DATABASE_URL"] = dsn

    index = None
    if not args.dry_run:
        from .services.job_index import get_job_index

        index = get_job_index()
        if getattr(index, "backend", "") != "postgres":
            print("Postgres catalog unavailable (psycopg missing or DSN rejected).", file=sys.stderr)
            return 3

    started = time.monotonic()
    stats = ingest_all(
        query=args.query,
        pages=args.pages,
        per_feed=args.per_feed,
        include_hn=not args.no_hn,
        include_ats=not args.no_ats,
        ats_boards=parse_ats_boards(args.boards) if not args.no_ats else [],
        ats_max_boards=args.ats_max_boards,
        index=index,
    )
    elapsed_s = round(time.monotonic() - started, 3)
    logger.info(
        "ingest_complete fetched=%s deduped=%s upserted=%s elapsed_s=%s",
        stats.fetched,
        stats.deduped,
        stats.added,
        elapsed_s,
    )
    print(json.dumps(stats.as_dict(), indent=2, sort_keys=True))
    print(f"fetched={stats.fetched} deduped={stats.deduped} upserted={stats.added} elapsed_s={elapsed_s}")
    if args.dry_run:
        return 0
    return 0 if stats.added or stats.fetched else 1


if __name__ == "__main__":
    raise SystemExit(main())
