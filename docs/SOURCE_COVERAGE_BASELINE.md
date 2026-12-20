# Source Coverage Baseline & Audit Report

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

**Generated:** 2026-12-16  
**Scope:** Phase Zero audit of ApplyAllAI global job discovery engine, target markets (Pakistan, India, GCC, Europe, Canada, USA), workflow orchestration, and source registry.

---

## 1. Executive Summary & Source Inventory

An exhaustive audit of `scripts/fetch_sources.py`, `scripts/sync_hf_jobs.py`, `scripts/discover_boards.py`, `scripts/verify_boards.py`, `data/source_registry.json`, `data/regions.json`, `data/company_slugs.json`, `data/discovered_boards.json`, `data/verified_boards.json`, and all GitHub Actions workflows was performed.

### Source Inventory Matrix

| Source ID | Source Name | Source Type | Market | Existing Status | Actual Execution Path | Access Method | Verified Access | Duplicate Of | Gap Addressed | Decision |
|---|---|---|---|---|---|---|---|---|---|---|
| `ats_greenhouse` | Greenhouse public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Yes (Working) | None | Direct employer ATS | Keep & Improve |
| `ats_lever` | Lever public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Yes (Working) | None | Direct employer ATS | Keep & Improve |
| `ats_ashby` | Ashby public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Yes (Working) | None | Direct employer ATS | Keep & Improve |
| `ats_smartrecruiters` | SmartRecruiters public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Yes (Working) | None | Direct employer ATS | Keep & Improve |
| `ats_workable` | Workable public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Yes (Working) | None | Direct employer ATS | Keep & Improve |
| `ats_workday` | Workday public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Partial | None | Enterprise ATS | Keep & Improve |
| `ats_recruitee` | Recruitee public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Partial | None | Mid-market ATS | Keep & Improve |
| `ats_personio` | Personio public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Partial | None | European mid-market ATS | Keep & Improve |
| `ats_bamboohr` | BambooHR public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Partial | None | SMB ATS | Keep & Improve |
| `ats_teamtailor` | Teamtailor public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Partial | None | European ATS | Keep & Improve |
| `ats_breezy` | Breezy public job board | ATS | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Partial | None | SMB ATS | Keep & Improve |
| `remotive` | Remotive remote jobs | Public Feed | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Yes (Working) | None | Global remote tech | Keep |
| `arbeitnow` | Arbeitnow jobs | Public Feed | GLOBAL, DE | implemented | `scripts/fetch_sources.py` | Public API | Yes (Working) | None | European tech | Keep |
| `remoteok` | RemoteOK jobs | Public Feed | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Yes (Working) | None | Global remote | Keep |
| `weworkremotely` | We Work Remotely | Public Feed | GLOBAL | implemented | `scripts/fetch_sources.py` | RSS Feed | Yes (Working) | None | Global remote | Keep |
| `reliefweb` | ReliefWeb jobs | Public Feed | GLOBAL | implemented | `scripts/fetch_sources.py` | Public API | Yes (Working) | None | International development / NGO | Keep |
| `stapply_parquet` | Stapply HF parquet snapshot | HF Dataset | GLOBAL | implemented | `scripts/sync_hf_jobs.py` | HF Datasets API | Yes (Working) | None | Broad global bulk snapshot | Keep |
| `rozee_pk` | Rozee.pk | Regional Portal | PK | registered | Not wired | Scrape | Unverified | None | Pakistan job market | Improve (Search/Scrape with rate limits) |
| `mustakbil` | Mustakbil | Regional Portal | PK | registered | Not wired | Scrape | Unverified | None | Pakistan job market | Improve |
| `bdjobs` | Bdjobs | Regional Portal | BD | registered | Not wired | Scrape | Unverified | None | Bangladesh job market | Keep |
| `naukri` | Naukri | Regional Portal | IN | registered | Not wired | Scrape | Unverified | None | India job market | Improve |
| `bayt` | Bayt | Regional Portal | GCC (AE, SA, etc.) | registered | Not wired | Scrape | Unverified | None | GCC job market | Improve |
| `seek_au` | SEEK Australia | Regional Portal | AU, NZ | registered | Not wired | Scrape | Unverified | None | ANZ job market | Keep |
| `mycareersfuture` | MyCareersFuture | Government | SG | registered | Not wired | Public API | Unverified | None | Singapore public portal | Keep |
| `bundesagentur` | Bundesagentur fuer Arbeit | Government | DE | registered | Not wired | Public API | Unverified | None | Germany federal employment | Keep |
| `france_travail` | France Travail | Government | FR | registered | Not wired | Public API | Unverified | None | France public employment | Keep |
| `reed` | Reed | Regional Portal | GB | registered | Not wired | Scrape | Unverified | None | UK job market | Keep |
| `schema_jsonld` | Schema.org JobPosting JSON-LD | Career Page Crawler | GLOBAL | registered | Not wired | HTML Crawl | Unverified | None | Direct employer career sites | Keep & Wire |

---

## 2. Identified Coverage & Architectural Gaps

1. **`verified_boards.json` Disconnected from Fetch Path:**
   - `scripts/discover_boards.py` populates `discovered_boards.json`.
   - `scripts/verify_boards.py` populates `verified_boards.json` (schema: `{"boards": [{"ats": "...", "slug": "..."}]}`).
   - However, `scripts/fetch_sources.py` currently loads `company_slugs.json` and `discovered_boards.json`, completely bypassing `verified_boards.json`. Unverified discovered boards could enter fetch if not gated.

2. **Americas Region Lacks USA & Canada:**
   - `data/regions.json` under `americas` currently lists Latin American countries (`BR`, `MX`, `CO`, `AR`, `CL`, `PE`, `CR`, `PA`, `EC`, `UY`) but omits `US` and `CA`.
   - `skip_jobspy_countries` includes `US`, while `CA` has no dedicated JobSpy board mapping or direct Job Bank integration in the active fetch flow.

3. **Europe Coverage Gaps:**
   - `skip_jobspy_countries` excludes `DE`, `FR`, `NL`, `BE` (due to scraping restrictions or API limits), relying on Arbeitnow and EURES/Stapply snapshot without explicit direct fallback for national portals like Bundesagentur or France Travail.

4. **Pakistan & India Differentiation:**
   - Both are lumped under `apac` with generic Indeed/LinkedIn JobSpy configurations, while `rozee_pk`, `mustakbil`, and `naukri` are registered in `source_registry.json` but not invoked in active scripts.

5. **GCC Country Configuration:**
   - GCC countries (`AE`, `SA`, `QA`, `KW`, `BH`, `OM`) rely heavily on Bayt and global feeds, lacking dedicated regional ingestion routines or country-specific validation.

6. **Workflow input wiring:**
   - `workflow_dispatch` inputs in GitHub Actions (`region`, `country`, `source`, etc.) need complete wiring to CLI flags in `scripts/fetch_sources.py`.

7. **Coverage Report Manifest:**
   - `05-coverage-report.yml` expects a manifest artifact that previous sync workflows do not reliably generate or hand off.

---

## 3. Prioritized Implementation Plan (Phases 1 to 5)

- **Phase 1:** Fix verified board pipeline (`verified_boards.json` ingestion), correct region configs (add US/CA, refine Europe/GCC/APAC), wire workflow inputs to CLI, and fix coverage report manifest handoff.
- **Phase 2:** Enrich Pakistan, India, and GCC connectors, improve Rozee, Mustakbil, Naukri, and Bayt integration handling, and add robust tests.
- **Phase 3:** Enrich Europe connectors (EURES, Bundesagentur, France Travail, Reed, Arbeitnow) with multi-language and currency normalization.
- **Phase 4:** Enrich Canada (Job Bank / Stapply sync) and USA (USAJOBS API integration in default US discovery path, state-level ATS discovery).
- **Phase 5:** Production hardening, source health reporting, duplicate-rate monitoring, and zero-paid compliance verification.
