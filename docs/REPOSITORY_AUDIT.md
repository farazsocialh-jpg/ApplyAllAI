# ApplyAllAI — Repository Audit (Phase 0)

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Status: Phase 0 deliverable. No application source code was modified.
Repository: `farazsocialh-jpg/ApplyAllAI`, commit `a80b7ec`
("Fix strict country/remote filtering, all-country ingestion, feed refresh cancellation").
Audit date: 2026-12-11.

Every finding below cites code or a command result. Items that were not proven by
code or a test run are marked **Suspected**, with the reason.

---

## 1. What was inspected

| Area | Files / artifacts |
| --- | --- |
| Android app module | `app/build.gradle.kts`, `AndroidManifest.xml`, `data/`, `ui/`, `RadarViewModel.kt`, `viewmodels/SplitViewModels.kt` |
| Shared domain module | `core/src/main/kotlin/com/jobradar/core/**` (`match`, `trust`, `jobs`, `audit`, `cvlab`, `factdiff`, `tailor`, `templates`, `discovery`, `warroom`, `insidetrack`) |
| Persistence | Room entities and migrations in `data/Outbox.kt`, `data/Storage.kt`, exported schemas `app/schemas/.../3.json`–`7.json` |
| Backend | `backend/app/main.py`, `api_v24.py`, `schemas.py`, `auth.py`, `db.py`, `http_helpers.py`, `services/**`, `workers/**` |
| Discovery | `backend/app/services/discovery.py`, `services/engines/**`, `services/job_index.py`, `services/job_search.py`, `services/ranking.py`, `services/company_discovery.py`, `scripts/fetch_sources.py` |
| Sync and feedback | `data/Outbox.kt`, `data/OutboxSyncWorker.kt`, `data/AuthClient.kt`, backend `/api/v1/sync/outbox` |
| CI | `.github/workflows/build-apk.yml`, `ui-qa.yml`, `sync_jobs.yml`, `build-seed-packs.yml` |
| Tests | `core/src/test/**`, `app/src/test/**`, `backend/tests/**` |
| Docs | `README.md`, `README_TEST.txt` |

## 2. Architecture (as implemented)

```mermaid
flowchart TB
    subgraph Android["Android app (com.jobradar.app)"]
        UI["Compose UI<br/>Radar / CV Lab / War Room / Settings"]
        VM["RadarViewModel + SplitViewModels"]
        RANK["RadarRanker<br/>(core MatchScorer, TrustEngine, MinHash)"]
        CVP["CV pipeline<br/>LayoutCvExtractor -> GoldStandardCvParser<br/>(PDFBox, ML Kit OCR)"]
        DB[("Room + SQLCipher<br/>radar.db v7")]
        OB["Outbox + OutboxSyncWorker<br/>(WorkManager)"]
        NET["DiscoveryClient / RemoteRadarClient / AuthClient<br/>(HttpURLConnection)"]
        SEED["Seed packs (assets/*.json.gz)"]
        PUB["Public feeds<br/>Remotive / Arbeitnow"]
    end

    subgraph Backend["FastAPI backend (optional)"]
        API["main.py + api_v24.py"]
        SEARCH["job_search.py -> ranking.py<br/>BM25 + hashed embeddings + RRF"]
        DISC["discovery.py<br/>Greenhouse / Lever / Ashby /<br/>SmartRecruiters / Workable"]
        ENG["engines/<br/>ATS, boards (JobSpy), public feeds,<br/>schema.org crawler, optional paid API"]
        IDX[("job_index<br/>Postgres FTS or DuckDB")]
        TENANT[("tenant store<br/>users, feed, outbox receipts, prefs")]
        HF[("Hugging Face Parquet<br/>job catalog")]
    end

    UI --> VM --> RANK
    VM --> CVP --> DB
    VM --> NET
    NET -->|/api/v1/jobs/search, /radar/feed,<br/>/discovery/scan, /sync/outbox| API
    API --> SEARCH --> IDX
    API --> DISC --> ENG
    SEARCH --> HF
    API --> TENANT
    VM --> OB --> NET
    VM --> SEED
    NET -.->|fallback when backend unreachable| PUB
```

Module boundaries: `core/` is pure Kotlin (no Android). `app/` holds Android code.
`backend/` is a separate FastAPI service; the app works without it (seed packs and
public feeds). The repository is a Gradle multi-project build (`:app`, `:core`)
plus a Python service. There is only one Gradle module for Android UI and data;
the README's "three parts" describes directories, not Gradle modules.

## 3. User journey map (as implemented)

1. **Onboarding, step 1 — CV intake.** `RadarViewModel` reads the picked file with
   `LayoutCvExtractor.extract` (PDFBox `PDFTextStripper` subclass reading
   `xDirAdj`/`yDirAdj`), `CvFileParser.extractText` (PDF text, DOCX OOXML,
   image OCR) or pasted text (`CvTextParser.parse`).
   (`app/.../RadarViewModel.kt:791`, `:809`; `data/LayoutCvExtractor.kt:63-243`;
   `data/CvFileParser.kt:28-120`.)
2. **Parsing.** `GoldStandardCvParser.parseDetailed` runs a layout parse, a
   deterministic pattern parse, audits the merge and reparses flagged sections.
   (`data/GoldStandardCvParser.kt:88-120`.)
3. **Review.** Every extracted field is shown in a review/edit flow before the
   profile is frozen (`ui/cvlab/EditMasterProfileSheet.kt`, `RadarViewModel`).
4. **Profile persistence.** `RadarDatabase` v7 (Room + SQLCipher). Versions,
   personas, drafts, snapshots and applications are stored locally
   (`data/Outbox.kt`, `data/Storage.kt`).
5. **Job discovery.** `DiscoveryClient.searchJobs` calls backend
   `POST /api/v1/jobs/search`; `fetchPublicFeed` uses Remotive/Arbeitnow when the
   backend is unreachable; seed packs are an offline fallback
   (`data/DiscoveryClient.kt`; `data/AssetSeedPackProvider.kt`).
6. **Ingestion on the backend.** `job_search.search_jobs` queries the index,
   optionally starts location discovery, live-fetches public feeds/ATS, optional
   paid API (pro tier) and Hugging Face partitions, dedupes, then ranks
   (`services/job_search.py:241-516`).
7. **Ranking on the device.** `RadarRanker.rank` applies duplicate collapsing,
   persona exclusions, trust visibility, text query filtering, hard gates,
   blended score and RRF ordering (`data/RadarRanker.kt:24-172`).
8. **Feed UI.** Filters: work mode, employment type, minimum match percent,
   country/city (backend lists), closing soon. (`ui/feed/RadarFeedScreen.kt:333-340`.)
9. **Job details ("Deep Dive").** Structured description parsing, skill gap
   analysis, trust evidence, source link, apply link check
   (`ui/job/JobDeepDiveScreen.kt`, `core/jobs/JobDescription.kt`,
   `core/jobs/JobGapAnalysis.kt`).
10. **Tailoring.** Local Sniper + Fact-Diff + PDFBox export; optional backend
    Typst export (`data/Sniper.kt`, `core/factdiff`, `data/PdfExport.kt`,
    `data/RemoteRadarClient.kt`).
11. **Tracker / War Room.** 18 application stages, application events, outreach,
    interview notes, offers (`core/warroom/WarRoom.kt`, `ui/warroom`).
12. **Feedback.** Save / dismiss / report / broken link are appended to the local
    outbox; `OutboxSyncWorker` replays pending events to `/api/v1/sync/outbox`;
    only server-acked ids are marked synced (`data/Outbox.kt:540-576`,
    `data/OutboxSyncWorker.kt`).

## 4. Duplicated logic between Android and backend

| Concern | Android | Backend | Risk |
| --- | --- | --- | --- |
| Ranking | `RadarRanker` + `core.match.MatchScorer` (blend + RRF) | `services/ranking.rank_search_results` (BM25 + hashed embeddings + weighted score) | Two different scores and orders. The app ignores the backend `match_score` and re-ranks locally. |
| Eligibility | `HardGates` in `core.match` (4 booleans) | `services/search.py` `evaluate_eligibility` | Backend engine is unused (see P0-1); neither models eligibility states. |
| Dedupe | `core.discovery.MinHashDedupe` | `job_index.dedupe_jobs` / canonical URL + fingerprint | Different algorithms; in-app dedupe only sees the current page. |
| Trust | `core.trust.TrustEngine` | `discovery._compute_trust` + `TrustSignals` | Two trust models; the app mostly hard-codes trust in `DiscoveryClient` parsers. |
| Work mode | `DiscoveryClient.normalizeWorkMode` | `job_index.normalize_work_mode` | String sets can drift. |
| Skill normalisation | `core.jobs.SkillLexicon` (60 map entries) | Token substring match in `ranking.py` | CV skills and job skills use different vocabularies. |
| Employment type | `displayEmploymentType` (display labels) | `normalize_employment_type` | Display strings ("Full-Time") are stored in `Listing.employmentType`, so persistence is presentation-coupled. |

## 5. Findings and defect list

Severity: **P0** blocks correct or safe production use; **P1** materially wrong or
unreliable behaviour; **P2** quality/robustness gap; **P3** cleanup.
"Verified" means proven by code or a command run. "Suspected" means a reasonable
inference that needs a test to confirm.

### P0

**P0-1 — No eligibility decision in the live path; jobs that require existing work
authorisation are presented as normal matches. (Verified)**
- `backend/app/services/search.py:226` defines `evaluate_eligibility` with
  `WORK_AUTHORISATION`, `LOCATION`, `SENIORITY` gates, but no module imports it
  (`search.py` has zero importers; `search_jobs` calls only `ranking`).
- On the device, `RadarRanker.kt:102` computes the only visa gate as
  `listing.visaSponsorship || !profile.needsSponsorship`.
- There are no `ELIGIBLE` / `UNCLEAR` / `NOT_ELIGIBLE` states anywhere. A job with
  "must already have the right to work in the UK" is ranked and shown normally
  when the user needs sponsorship and `visaSponsorship` is true.

**P0-2 — Sponsorship defaults to positive and is never parsed. (Verified)**
- `Listing.visaSponsorship` defaults to `true`
  (`data/Models.kt:41`) and the cache entity repeats the default
  (`data/Outbox.kt:78`).
- No Android parser sets the field: `DiscoveryClient.parseSearchListing`
  (`:498-537`) and `parseListing` (`:605-635`) never read a sponsorship key.
- No backend response field carries sponsorship: `job_search._listing`
  (`:195-214`), `NormalizedJob` (`job_index.py:172-200`) and `ranking.py` results
  have no visa/sponsorship field.
- Result: the hard gate in P0-1 always passes, and a "no sponsorship" job is
  indistinguishable from an unknown one. This directly contradicts the README's
  "hard eligibility gates" claim.

**P0-3 — Remote scope is not modelled, and a country filter removes every
worldwide-remote job. (Verified)**
- `Listing` has only `remote: Boolean` and `workMode`
  (`data/Models.kt:24-45`); there is no worldwide/region/country scope.
- Backend `ranking.py:448-458` keeps a job only when its country matches, its
  country name matches, or the location text contains the country name. A job
  with `country = NULL` and location "Remote - Worldwide" is dropped for every
  country filter.
- `job_index.query` applies the same rule in SQL
  (`services/job_index.py:896-903`).
- Region labels (EMEA, APAC, Europe) are plain text and are never expanded into
  country sets. Migrating to a country filter can hide valid jobs (false
  negatives), while a generic "Remote" job with no country is shown in the
  unfiltered feed with no scope check (false positives).

### P1

**P1-1 — Expired and closed postings are never removed. (Verified)**
- `job_index` has `dead_at` and queries filter `dead_at IS NULL`
  (`job_index.py:878`, `:944`), but nothing in the repository ever writes
  `dead_at` (search finds only reads and the DDL in `db.py:674`).
- `expires_at` / `closing_at` are stored and displayed, never used to exclude a
  job. The optional `closing_soon` filter only *selects* jobs closing within
  21 days (`ranking.py:459-476`).
- On Android, `closingAt` is displayed (`RadarFeedScreen.kt:726`,
  `JobDeepDiveScreen.kt:514`) and not filtered.

**P1-2 — Two competing rankers; the displayed percent can disagree with the
list order. (Verified by code; the mismatch magnitude was not measured.)**
- Backend orders by `match_score` (`ranking.py:575-581`); the app never reads
  `match_score` (`DiscoveryClient.parseSearchListing` ignores it).
- The app's display value is `MatchScore.percent`, the blended score
  (`core/match/MatchScoring.kt:62,80-105`).
- The app's order is RRF of (a) `breakdown.rerank` and (b) skill hit ratio
  (`RadarRanker.kt:159-170`). Recency and preference contribute to the displayed
  percent but not to the order, so a higher percent can be listed below a lower
  one.
- The feed filter `ranked.percent >= state.minMatchPercent`
  (`RadarFeedScreen.kt:340`) and the "NN% Match" label
  (`JobCard.kt:150`, `RadarFeedScreen.kt:705`) also treat a similarity blend as a
  match percentage.

**P1-3 — Skill matching is exact string comparison, with no synonyms, no
mandatory/preferred split and no experience comparison. (Verified)**
- `SkillGapAnalyzer.analyze` compares normalised strings
  (`core/jobs/JobGapAnalysis.kt:62-70`). `SQL` does not match `PostgreSQL`,
  `Spark` does not match `PySpark`, `Airflow` is a separate token from
  `orchestration`.
- No code distinguishes required from preferred requirements.
- `findExperienceNote` receives the skills string twice instead of the job text
  (`JobGapAnalysis.kt:68`), so the experience note is derived from skills only.
- `JobSkillExtractor.extract` also adds every capitalised token as a "skill"
  (`:16-30`), which can add employer names and headings.

**P1-4 — Outbox sync stops permanently after a failed token refresh. (Verified)**
- `OutboxSyncWorker` sets `outbox_paused_auth = true` on 401
  (`OutboxSyncWorker.kt:97`), then if refresh fails returns `Result.success()`
  (`:98-99`).
- Every later run returns success immediately while the flag is set (`:54`).
- The flag is cleared only after a successful replay (`:115`). Sign-in
  (`AuthClient.authenticate`, `:80-85`) and refresh (`AuthClient.refresh`,
  `:169-173`) never clear it, and a new sync is scheduled only after a new
  feedback event (`RadarViewModel.kt:2070-2096`).
- Result: queued feedback can stay unsynced forever after an expired session.

**P1-5 — Discovery scan parsing discards real listing data and shows false trust.
(Verified)**
- `DiscoveryClient.parseListing` sets `employer = board` (the board slug), a
  synthetic one-line description, `employmentType = "Full-Time"` always, empty
  skills, and trust `RECENTLY_VERIFIED_OPEN` / `OFFICIAL_DIRECT`
  (`DiscoveryClient.kt:604-635`).
- The backend `JobListing` already carries employer, description, employment
  type and source URLs (`backend/app/services/discovery.py:93-137`), so data is
  lost on the client, not missing at the source.
- The fixed "fresh + official" trust produces "Verified Direct" badges that the
  backend did not assert.

**P1-6 — API tokens are stored in plain SharedPreferences. (Verified)**
- `CvImportClient.TOKEN_PREFS_KEY = "api_auth_token"`, written by
  `AuthClient.authenticate`/`refresh` (`AuthClient.kt:82-84`, `:169-173`) into
  the unencrypted `"radar"` preferences. Refresh tokens are stored beside them.
- The Room database is encrypted, so credential storage is now the weaker link.
  `allowBackup=false` limits exposure, but app-private plaintext is still
  readable on a rooted device or in a backup image.

**P1-7 — robots.txt rules are not enforced. (Verified)**
- `web_crawler_engine.crawl_site` reads `robots.txt` only to find `Sitemap:`
  lines (`:206-232`). `Disallow` / `Crawl-delay` are not parsed or applied before
  fetching job pages.
- The board engine uses JobSpy scrapers for LinkedIn, Indeed, Glassdoor and
  others (`engines/boards_engine.py:1,155-181`). Compliance with each site's
  terms is external to the code and was not verified here (**Suspected** risk).

### P2

**P2-1 — Missing information becomes a positive or a silent default in several
places. (Verified)**
- Empty skill list yields `skillScore = 0.5` (`RadarRanker.kt:110`).
- Missing salary gives half preference credit (`RadarRanker.kt:181`).
- Missing `visaSponsorship` gives `true` (P0-2).
- Missing `work_mode` never fails a work-mode filter
  (`backend/app/services/job_index.py:886`), by design, but the UI shows no
  "unknown" caveat.

**P2-2 — Salary has no currency in the Android model. (Verified)**
- `Listing.salaryMin/salaryMax` are `Int?` with no currency
  (`data/Models.kt:29-30`); `Persona.salaryFloor` is also currency-free.
- The backend has `salary_currency` (`job_index.py:193-195`) and
  `DiscoveryClient` ignores it.
- Comparing a QAR-expected floor with a USD salary range is therefore possible
  without any warning.

**P2-3 — No Room migration tests, although every schema version is committed.
(Verified)**
- `app/schemas/.../3.json`–`7.json` exist; searching `app/src/test` for
  `MigrationTestHelper`, `testMigrations` or `MIGRATION_1_2` returns no matches.
- Migrations 1→7 are handwritten (`data/Outbox.kt:300-520`) and untested against
  exported schemas.

**P2-4 — The CI "E2E" job does not run an end-to-end test. (Verified)**
- `.github/workflows/ui-qa.yml` (`arbigent`) writes a `flow.txt` artifact and
  exits 0 when the `arbigent` CLI is absent. With no provider secrets it records
  `skipped=no-provider`. It cannot fail on app behaviour.
- Roborazzi verification is conditional on `app/src/test/resources/roborazzi`,
  which does not exist, so no golden comparison runs in
  `.github/workflows/build-apk.yml`.

**P2-5 — Duplicated parser facades. (Verified)**
- `CvFileParser.kt:254-315` defines five further objects
  (`OnDeviceCvParser`, `LocalCvFileParser`, `LocalCvParser`,
  `CvDocumentParser`, `CvParser`) that all delegate to `CvFileParser`.
- `MlKitOcrEngine` wraps a suspend parser with `runBlocking` (`:317-322`).

**P2-6 — Backend CV import has no Android caller. (Verified)**
- `CvImportClient.import` is defined (`CvImportClient.kt:63-140`) but never
  called from `app/src/main` (only `baseUrl`, `authToken`, `isDebuggable`,
  `isAllowedUrl` are used).
- The backend route exists (`main.py`, `/api/v1/profiles/import`) and is tested.
- Consequence: two CV parsing stacks exist, one dead on the client. The README's
  privacy statement ("CV files are parsed entirely on the device. Nothing is
  uploaded unless you configure a backend URL and token") stays true only
  because the upload path is currently unreachable from the UI.

**P2-7 — Production state lives in process memory. (Verified)**
- Default `AuthStore`, `TenantStore`, `IdempotencyStore`,
  `SlidingWindowRateLimiter`, `_CURRENT_PROFILE_ETAG` and `_DELETION_STATUS`
  are per-process dicts (`main.py:71-79`, `:116`, `db.py`, `http_helpers.py`).
- Code comments acknowledge this. Multi-worker deployment would lose users,
  idempotency and ETag state, and rate limits would be per worker.

**P2-8 — OCR uncertainty is not shown to the user. (Verified)**
- OCR returns plain text (`CvFileParser.ocrBitmap` resumes with `result.text`);
  ML Kit per-word confidence is discarded, and page boundaries are dropped.
- The parse "confidence" shown is the audit gap count
  (`GoldStandardCvParser.kt:399`), not OCR quality.
- OCR is Latin-script only (`TextRecognizerOptions.DEFAULT_OPTIONS`).

**P2-9 — Stale/closed trust states are not derived on the device. (Verified)**
- `TrustEngine` supports `STALE`, `REMOVED`, `CLOSED`
  (`core/trust/Trust.kt:11-14`), but `DiscoveryClient` hard-codes
  `PUBLISHED_ACTIVITY_UNKNOWN` or `RECENTLY_VERIFIED_OPEN` (`:604-630`), so the
  "closed/removed" path never triggers in the app.

### P3

- **P3-1** `gradle.properties` hard-codes `/opt/android-sdk` and an NDK path that
  may not exist; the project needs `sdk.dir` in `local.properties`.
- **P3-2** `README_TEST.txt` contains "Hello World" only.
- **P3-3** `versionName = "0.3.0-phase3"`, `versionCode = 2`
  (`app/build.gradle.kts:18-19`).
- **P3-4** Five duplicate health endpoints (`/api/v1/health`, `/health`,
  `/healthz`, `/api/health`, `/`).
- **P3-5** Compile warnings: deprecated `Icons.Filled.ArrowBack` (2 screens) and
  "condition is always true" at `GoldStandardCvParser.kt:266`.
- **P3-6** Lint: 0 errors, 67 warnings (mostly `UnusedAttribute`,
  deprecations, unused resources).
- **P3-7** Backend returns both `listings` and `items` with the same array
  (`job_search.py:500-501`), and `total` and `total_count`.

## 6. Security, privacy, scaling and reliability notes

Verified:
- Password hashing: Argon2 when importable, PBKDF2-SHA256 (210k) otherwise
  (`auth.py:25-50`). Access JWT TTL 15 min, refresh TTL 7 days, refresh rotation
  revokes the old `jti` (`auth.py:150-165`, `215-240`) — good.
- `JWT_SECRET` is mandatory in production (`auth.py:14-19`).
- Uploads are size/type checked, sanitised, and URL fetching has an SSRF guard
  (`main.py:73`, `_read_upload_sync`, `assert_public_url`).
- `allowBackup=false`; release builds require HTTPS
  (`CvImportClient.isAllowedUrl`); debug cleartext is limited to `10.0.2.2` and
  `localhost`.
- Logging uses `safe_log_fields` and never logs CV text (`main.py:1-10`).
- Postgres schema has tenant tables and forced RLS (the RLS test suite is
  present; see skipped integration tests below).

Risks:
- **P1-6** plaintext tokens on the device.
- **P2-7** in-memory auth/tenant/rate-limit/idempotency state.
- **P2-10 (Suspected)** no CSRF concern (bearer tokens only), but `/api/v1/geo/*`
  and `/api/v1/jobs/search` allow anonymous access with a per-IP fallback
  identity; a shared NAT gets one rate-limit bucket.
- **P2-11 (Verified)** Google ID token verification calls Google's
  `tokeninfo` endpoint per sign-in (`auth.py:92-110`); availability of that
  endpoint becomes a login dependency.
- **P2-12 (Verified)** No password reset, email verification or account
  lockout/brute-force throttling on `/auth/login` beyond the shared 30 req/min
  limiter.
- **P2-13 (Suspected)** Wikimedia/Google Play CVE status was not scanned in this
  audit. CI defines Trivy/Syft steps for the backend image only.

Scale/performance:
- Search caches responses in Redis or memory for 60 s (`job_search.py:275-300`).
- Hugging Face partitions are fetched only when the local index is thin, behind a
  single-flight lock; that keeps latency bounded but makes cold-start results
  dependent on HF availability.
- The app keeps the whole ranked feed in memory and pages by offset; the README
  records an earlier OOM fix. No profile data was taken here.

## 7. Baseline build and test report

Environment: Linux x86_64 cloud VM; JDK 17 (Temurin); Android SDK Platform 35,
Build-Tools 35.0.0; Gradle 8.9 via wrapper; Python 3.12; a local venv.
No application source was changed.

| Check | Command | Result |
| --- | --- | --- |
| Core + app unit tests | `./gradlew :core:test :app:testDebugUnitTest --no-daemon` | **BUILD SUCCESSFUL** (3m29s). `:core` 124 tests, `:app` 56 tests, 0 failures, 0 errors, 0 skipped (JUnit XML totals). |
| Debug build + lint | `./gradlew :app:assembleDebug :app:lintDebug --no-daemon` | **BUILD SUCCESSFUL** (2m52s). APK at `app/build/outputs/apk/debug/app-debug.apk`. Lint: 0 errors, 67 warnings. |
| Backend tests | `.venv/bin/python -m pytest backend/tests -o addopts="" -q -rs` | **189 passed, 2 skipped** in 17.24s. Skips: both in `test_postgres_rls_isolation.py` (need `DATABASE_URL`). |
| Release build | not run | R8 release build requires `assembleRelease`; deferred to Phase 9 per plan. |
| Android instrumented/UI tests | not run | No emulator in this environment; Roborazzi runs as local unit tests (no goldens committed). |
| Backend Docker/SBOM/Trivy | not run | Requires Docker; CI defines them. |

Notes on the backend run:
- `requirements.txt` alone is not sufficient. The run needed `pytest`, `pyjwt`,
  `python-multipart`, `cryptography`, `openai`, `python-docx`, `psycopg[binary]`
  in addition. `openai` is declared in `backend/pyproject.toml` but not in
  `requirements.txt`. `docx` and `psycopg` come from extras.
- The first run failed one test because `openai` was missing
  (`test_live_execution_surfaces_errors_without_credentials` raised
  `LLMUnavailable` instead of the expected error). After installing `openai`
  the test passed. This is an environment gap, not a code failure, but it shows
  `requirements.txt` and `backend/pyproject.toml` can drift.

## 8. README accuracy

Claims that match the code: on-device 3-pass parser with positional PDF
extraction and OCR; SQLCipher Room with Keystore-wrapped passphrase; local outbox;
delete-everything; 3-tab UI; MinHash duplicate collapsing; multi-engine backend;
RFC 7807 errors; request correlation IDs.

Claims that do not match the code:
- "**hard eligibility gates**" (README) — the only client gate is a defaulted
  boolean; the backend eligibility engine is unreferenced (P0-1, P0-2).
- "**calibrated match scoring**" — the score is a weighted blend with fixed
  weights; nothing in the repository calibrates it against outcomes (P1-2).
- "WorkManager outbox replay … against a live feed" is listed under remaining
  items but is implemented (`OutboxSyncWorker`); its behaviour is impaired by
  P1-4 rather than missing.
- "the backend adds live multi-engine discovery" is accurate, but the app's live
  discovery responses lose the employer, description and employment type
  (P1-5).

## 9. What is verified vs suspected (summary)

Verified defects: P0-1, P0-2, P0-3, P1-1 to P1-7, P2-1 to P2-9, P3-1 to P3-7.
Suspected (need a test or external check before Phase 5/7 decisions):
- board-scraper ToS compliance (P1-7 second half);
- OCR quality on real multi-column/scanned CVs (the parser tests use synthetic
  text; no real-world CV corpus in the repository);
- Postgres RLS behaviour (integration tests skipped without `DATABASE_URL`);
- rate-limit fairness behind a shared NAT (P2-10);
- dependency CVE status (no scan run here).

## 10a. Follow-up fixes (2026-12-15)

Applied and covered by backend tests where possible:

- Token storage is fail-closed (AES-GCM; no plaintext fallback), legacy values
  migrate in place, and sign-out deletes both tokens and the Keystore key.
- Resume-NER entities are deduplicated across overlapping chunks and merged
  without dropping stage-1 skills; degree/institution/field are now read.
- `CvDomainConsensus` runs in the unified `CvPipeline`; selectable parser modes
  and Deep mode are removed, and every CV uses Fast -> NER -> reconciliation.
- Expired postings are filtered in every search, and HF search falls back from
  country to region to `GLOBAL_REMOTE` within the scan cap.
- Idempotency uses a Redis-backed store so multiple workers share keys.
- `LoginThrottle` in `backend/app/auth.py` uses Redis when `REDIS_URL` is set,
  so login failures and lockouts are shared across workers.
- ONNX Runtime keep rules and Play App Bundle ABI splits are configured.

Still open: with `REDIS_URL` unset, idempotency and login throttles stay per
process (single-worker only). The real-device SQLCipher migration plus the
R8-shrunk ONNX smoke test need a physical device.

## 10. Phase 0 acceptance check

- All major flows mapped: yes (section 3).
- Existing implementation documented with code references: yes (sections 2–6).
- Findings supported by code references or test evidence: yes; unproven items are
  labelled Suspected.
- No source-code modification: yes (only this document and the roadmap were
  added).
