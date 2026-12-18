# Source Health and Monitoring

## Source runtime

`scripts/source_runtime.py` defines the status model used by all fetchers:

- `SUCCESS`
- `SUCCESS_WITH_WARNINGS`
- `EMPTY_VALID`
- `FAILED`
- `BLOCKED_EXTERNAL`
- `SKIPPED_CONFIGURATION`

Each fetcher returns records and records a `SourceRun` with status, HTTP status, counts, duration, warnings, and errors.

## Retry policy

`request_with_retry` performs bounded retries with backoff and jitter. It honours `Retry-After` and does not retry HTTP 403.

## Health gate

`scripts/evaluate_ingestion_health.py` evaluates the source manifest:

- Critical source failure (`stapply`) makes the run `FAILED` and blocks publish.
- Non-critical failures make the run `PARTIAL`; publish can continue.
- Zero records makes the run `FAILED`.

The workflow `03-sync-jobs.yml` runs the health gate before `sync_hf_jobs.py`.

## Source health snapshot

`scripts/source_health.py` reads a source manifest and writes a health summary. The workflow uploads `source_health.json`.

## Monitoring outputs

- `source_manifest_<region>_<chunk>.json`
- `source_health.json`
- `GITHUB_STEP_SUMMARY` tables in workflows
- `docs/GLOBAL_MARKET_COVERAGE_REPORT.md`