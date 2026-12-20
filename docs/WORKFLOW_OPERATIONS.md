# Workflow Operations

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

## Workflows

- `01-discover-boards.yml`: discovers ATS boards.
- `02-verify-boards.yml`: verifies boards; fails closed when no approved boards.
- `03-sync-jobs.yml`: fetches sources, runs health gate, publishes to Hugging Face.
- `03-harvest-career-pages.yml`: harvests career pages.
- `04-cleanup-hf-jobs.yml`: cleanup with dry-run default.
- `05-analyze-hf-jobs.yml`: analysis.
- `05-coverage-report.yml`: coverage report.
- `build-apk.yml`: Android build.

## Sync workflow inputs

`03-sync-jobs.yml` accepts `region`, `country`, `career_family`, `source`, `chunk`, `chunks`, and `lookback_days`.

## Secrets

- `HF_TOKEN`: required for publish.
- `USAJOBS_API_KEY` and `USAJOBS_USER_AGENT`: required for USAJOBS.
- `RELIEFWEB_APPNAME`: required for ReliefWeb.
- `CONVEX_DEPLOY_KEY`: required only for Convex deployment, not for this repository.

## Cleanup safety

Cleanup defaults to dry-run. A real run requires:

- `--apply`
- `--confirm-delete DELETE`
- `--confirm-dataset Ferax12/applyallai-jobs`

Large deletes also require `--confirm-large-delete DELETE-LARGE`. Only `<country>/<category>/(index|descriptions).parquet` paths are eligible. A backup is written to `cleanup_backup/`.

Apply runs keep all index columns, dedupe by `job_id` and `content_hash`, upload only changed partitions, and delete only partition files that are no longer in the output. `--prune-expired-days N` drops rows whose `closing_date` passed more than N days ago; `0` keeps all rows.