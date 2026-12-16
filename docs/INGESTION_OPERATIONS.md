# Ingestion Operations

## Commands
- Fetch region: `python scripts/fetch_sources.py --region <region> [--country US] [--source all|usajobs|ats|greenhouse|...] [--career-family all] [--incremental|--full-refresh] --output out.jsonl`
- Sync to HF (dry run): `python scripts/sync_hf_jobs.py --input-dir fetched_artifacts/ --dry-run`
- Sync to HF (publish): `HF_TOKEN=... python scripts/sync_hf_jobs.py --input-dir fetched_artifacts/`
- Coverage report: `python scripts/coverage_report.py --output data/coverage_report.json` (uses local manifest arg/HF manifest fallback).

## Safe operations
- Use dry-run before publish.
- Do not commit generated JSONL snapshots.
- One source failure must not fail unrelated sources; inspect logs for `[source]` errors.
- USAJOBS requires `USAJOBS_API_KEY` and `USAJOBS_USER_AGENT`.

## Verified board pipeline
1. Discover boards (`scripts/discover_boards.py`) -> `data/discovered_boards.json`.
2. Verify (`scripts/verify_boards.py`) -> `data/verified_boards.json`.
3. Fetch (`scripts/fetch_sources.py`) loads verified boards; falls back to discovered only when verified is missing/unusable.

## Troubleshooting
- Zero jobs from a source: check credentials, rate limits, endpoint changes, and source status; do not fabricate data.
- Coverage report missing manifest: run sync (produces `manifest.json`) or let report fallback to HF manifest.
