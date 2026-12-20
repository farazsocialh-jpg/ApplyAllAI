# Phase 0 — Global Discovery Architecture Baseline

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Generated: 2026-12-15. No application source code modified for this document.

## 1. Observed counts

- Region registry entries (data/regions.json): 67 country codes across 6 regions (global_snapshot, americas, europe, mena, apac, africa_remote).
- Discovered ATS boards (data/discovered_boards.json): ashby 445, bamboohr 4264, greenhouse 198, lever 45, personio 96, recruitee 58, smartrecruiters 172, workable 3, workday 31. Total raw candidate slugs: ~5312.
- Verified employer board slugs (data/company_slugs.json): greenhouse 13, ashby 16, workable 9, smartrecruiters 12, lever 10 (total 60).
- Country registry (data/country_registry.json): 248 ISO 3166-1 entries across 22 regions; all coverage_status = NOT_DISCOVERED (no live ingestion run in this environment).
- Source registry (data/source_registry.json): 32 sources (ATS platforms, public feeds, regional portals, government). verified=false for all (not yet endpoint-checked).
- Career families (data/career_families.json): 30 families.
- Language dictionaries (data/language_dictionaries.json): 20 languages.
- Backend tests: 46 test modules present; baseline run 303 passed / 6 skipped (see prior report). No live HF or Neon credentials available in this environment.

## 2. Connectors

- Working (code + tests): Greenhouse/Lever/Ashby/SmartRecruiters/Workable ATS fetch in scripts/fetch_sources.py; public feeds Remotive/Arbeitnow/RemoteOK; HF sync (scripts/sync_hf_jobs.py).
- Configured only: regional portals (Rozee, Mustakbil, Bdjobs, Naukri, Bayt, SEEK, etc.) — listed as discovery targets; terms/access not verified.
- Unverified: all discovered board slugs (raw candidates, not endpoint-checked). Verified board registry is empty pending revalidation.

## 3. Coverage gaps

- 248 countries have zero verified coverage status.
- US/DE/FR/NL/BE excluded from JobSpy country scraping (skip_jobspy_countries).
- Technology-heavy skew in discovered boards; non-IT families underrepresented until taxonomy wiring.
- No multilingual title dictionaries populated (empty title_terms) — pending.

## 4. HF dataset

- Partitioning by country shard (country_*.jsonl) via scripts/sync_hf_jobs.py and scripts/hf_dataset_lake.py.
- Incremental updates supported by sync_hf_jobs.py; failed collection must not replace healthy dataset (enforced by atomic manifest write in hf_dataset_lake.py).

## 5. Unmeasured / pending

- Live ingestion counts, jobs per country/source/industry, duplicate percentage, failed ingestion rate, last successful collection date: not measured (no live run / no HF token in this environment).
- Android device verification: not run.
PY