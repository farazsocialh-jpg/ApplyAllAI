# Implementation Baseline

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Date: 2026-12-16. Branch: `fix/global-market-enrichment` from `origin/main` at `44fbbbc34eaf64068699aeb8620d20526a81f82d`.

## Baseline checks

- Stapply SQL bug reproduced: original query `SELECT * FROM (base) WHERE (row_number() OVER () - 1) % ? = ?` raised `Binder Error: WHERE clause cannot contain window functions!`.
- `backend/tests/test_harvest_career_pages.py::test_harvester_mapping_keys` failed on main before changes.
- GitHub Actions: only `Build APK` workflow existed; no backend CI workflow.
- `data/verified_boards.json`: 2369 boards, generated 2026-12-15 (fresh).
- `data/discovered_boards.json`: ashby 445, bamboohr 4264, greenhouse 198, lever 45, personio 96, recruitee 58, smartrecruiters 172, workable 3, workday 31.
- `data/country_registry.json`: 248 countries.
- `data/career_families.json`: 30 families; new runtime taxonomy uses 14 families.
- `data/source_registry.json`: 39 sources.

## External access findings

- NCS India requires partner approval.
- Rozee.pk, NJP, GCC official portals expose no public API.
- France Travail access is restricted.
- Finland KIPA requires a key.
- Denmark Jobnet requires an agreement.
- UK Find a Job has no public API.
- Werk.nl has no API.
- USAJOBS supports `Keyword`, not country.
- Canada Job Bank exposes monthly open data only (no per-job URL).
- Mustakbil RSS live: 500 items.
- NAV public token works; first pages contained only INACTIVE items.
- Canada Job Bank TSV: ~52 MB, UTF-16, 302 redirect to Azure blob; no direct job URL.

## Secrets

No API keys, HF tokens, or deploy keys are stored in git. USAJOBS and ReliefWeb require environment variables. HF publish requires `HF_TOKEN` in the workflow environment.