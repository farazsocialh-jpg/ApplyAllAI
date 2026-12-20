# Workflow Consolidation Plan

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

## 1. Workflow inventory

| Workflow | Triggers | Jobs | Key notes |
|---|---|---|---|
| 01-ats-maintenance.yml | weekly schedule, dispatch | `maintain` | Merged ATS discovery + verification. Commits both board files once. |
| 03-sync-jobs.yml | every 6 hours, dispatch | `fetch` matrix, `health-gate`, `sync-hf` | Central ingestion and single HF publisher. |
| 03-harvest-career-pages.yml | weekly schedule, dispatch | `harvest` matrix, `publish` | Harvest artifacts enter the same HF publisher. |
| 04-cleanup-hf-jobs.yml | 3-hour schedule + dispatch | `cleanup` | Destructive cleanup remains independent and dry-run by default. |
| 05-post-ingestion-report.yml | sync/harvest completion, daily schedule, dispatch | `coverage-report`, `analyze-hf-jobs` | Combined reporting; coverage uses the sync run manifest. |
| build-apk.yml | push/PR, dispatch | Android build | Independent Android build. |

## 2. Concurrency groups

- `ats-board-maintenance`: serializes ATS board updates.
- `ingestion-run`: serializes scheduled/manual sync runs.
- `sync-jobs-hf`: serializes all HF publishing (sync, harvest, cleanup).
- `post-ingestion-report`: serializes reporting.
- Android build groups remain independent.

## 3. Source execution plan

- `global_snapshot` owns Stapply, ATS boards, global portals, and national/global remote feeds.
- Regional jobs own JobSpy boards and region-specific portals only.
- Each national feed has one owner region; regional national lists are empty to avoid duplicate polling.
- A source can be assigned to a region or the global snapshot through `PORTAL_SOURCE_OWNERS` and `NATIONAL_SOURCE_OWNERS`.
- Manual region selection still runs that region's owned JobSpy and portal sources.
- Full sync runs all regions; no non-JobSpy source is polled twice.

## 4. Publishing

- `scripts/sync_hf_jobs.py` remains the only publisher implementation.
- Harvest and cleanup use the same HF concurrency group.
- Harvest publish requires a complete shard set and at least one record.

## 5. Reporting

- Coverage report downloads the exact `sync-manifest` artifact from the triggering sync run when available.
- Expensive DuckDB analytics run only on schedule or manual dispatch.
