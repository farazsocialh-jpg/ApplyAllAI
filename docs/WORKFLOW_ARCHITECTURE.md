# Workflow Architecture

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

## Ingestion/publishing (single HF publish path)
- `03-sync-jobs.yml` fetches jobs (matrix chunks) then publishes via `scripts/sync_hf_jobs.py`.
- `03-harvest-career-pages.yml` harvests career pages then publishes via `scripts/sync_hf_jobs.py`.
- Both use concurrency group `sync-jobs-hf` to prevent simultaneous HF publication.

## Discovery/verification
- `01-discover-boards.yml` discovers ATS boards and uploads `discovered_boards.json`.
- `02-verify-boards.yml` verifies discovered boards and produces `verified_boards.json`; production fetching fails closed when no boards are approved.
- `scripts/fetch_sources.py` consumes verified boards first (safe gate), falls back to discovered only when verified file is absent/unusable.

## Maintenance
- `04-cleanup-hf-jobs.yml` dry-run default; explicit confirmation required for destructive cleanup.
- `05-analyze-hf-jobs.yml` read-only DuckDB analysis.
- `05-coverage-report.yml` generates coverage report from manifest artifact/path or HF `manifest.json`.

## CI
- `build-apk.yml` runs Android build/tests/lint when Android paths change (or manual dispatch).

## Workflow inputs
`03-sync-jobs.yml` manual inputs (`region,country,source,career_family,full_refresh,incremental_update,dry_run`) are wired to fetch CLI args. `dry_run` skips publish.

## Secrets
- HF token only in HF publish steps.
- USAJOBS/ReliefWeb credentials only in fetch steps that need them.
- No secrets printed.
