# APPLYALLAI — Personal Job Radar

An offline-first Android app for a disciplined job search: an on-device CV
parser that fills your profile from a PDF, DOCX or pasted text, a ranked radar
of traceable job listings, a 5-pillar CV audit with a guided Fix Queue, and a
one-change-at-a-time CV tailor with Fact-Diff guardrails.

The repository has two parts:

1. **Android client** (`app/` + `core/`) — the app itself, with on-device
   storage and direct reads from free public feeds and the Hugging Face
   dataset CDN. It needs no server, no account and no cloud database.
2. **Ingestion pipeline** (`scripts/` + `.github/workflows/03-sync-jobs.yml`) —
   GitHub Actions fetch jobs from free sources and publish partitioned Parquet
   files plus gzipped JSON shards to the public dataset `Ferax12/applyallai-jobs`.

## What is implemented

- **3-step onboarding** — (1) add your CV, (2) quick review of everything that
  was extracted with a CV score and feedback, (3) job preferences. Every field
  is user-editable before the Master Profile is frozen.
- **One automatic on-device CV pipeline** — layout extraction with
  PDFBox-Android (`LayoutCvExtractor`, reading `yDirAdj`/`xDirAdj` so pages are
  never upside down and only genuine two-column layouts are reordered), DOCX
  through its OOXML `word/document.xml`, and scanned PDFs through `PdfRenderer`
  plus ML Kit text recognition. Every upload and pasted CV then runs Fast
  parsing, on-device NER analysis and profile reconciliation in order. There
  are no parser modes to choose. A missing or failed NER stage is reported as
  degraded, not as a verified profile.
- **Jobs-first UI with four tabs** — `Jobs` (Matched and Explore tabs with
  independent filters, search and paging), `Tailor CV` (CV Lab, Fix Queue,
  templates, PDF export), `Action` (today's next steps and prep), and `Tracker`
  (War Room pipeline, follow-ups, outreach, offers). The top-right icon on Jobs
  opens Tools & Intel; the gear opens profile, settings and data controls.
- **Progressive loading** — cached jobs appear first, then jobs appear as
  scoring finishes. The progress counter shows the real processed / total count.
  Location changes and searches keep the old list visible with a loading state.
- **Direct job discovery** — the app reads the public Hugging Face dataset
  (`Ferax12/applyallai-jobs`) gzipped edge shards over HTTPS, falls back to the
  zero-key Remotive and Arbeitnow public feeds, and accepts pasted job URLs.
  Ranking, trust and eligibility run on the device.
- **Trust and ranking** — hard eligibility gates, trust dimensions, calibrated
  match scoring, MinHash duplicate collapsing.
- **ATS Check** — check the Master Profile or an edited resume against a feed job or a pasted job description. The on-device `AtsAuditEngine` in `core/action/` scores four transparent factors: Skills & aliases 45%, Role fit 20%, Format 20%, Evidence placement 15%. It shows critical fixes and optional polish, edits Summary/Experience/Skills in place with one-step undo, and re-scores locally.
- **Local-first persistence** — Room encrypted with SQLCipher; the passphrase is
  wrapped by a non-exportable Android Keystore key. Feedback is queued in a
  local outbox.

## Requirements

- JDK 17
- Android SDK 35 (`compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`)
- Gradle wrapper (Gradle 8.x, version catalog in `gradle/libs.versions.toml`)

Set `ANDROID_HOME` (or `sdk.dir` in `local.properties`) before building.

## Build and test

```bash
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-daemon
```

- `:core:test` — JVM domain tests (matching, trust, audit, Fix Queue, Fact-Diff).
- `:app:testDebugUnitTest` — parser, codec and ViewModel unit tests.
- `:app:lintDebug` — Android Lint.
- `:app:assembleDebug` — debug APK at `app/build/outputs/apk/debug/`.

On an `aarch64` host, if the fetched `aapt2` binary is the wrong architecture,
pass a native override:

```bash
./gradlew :app:assembleDebug \
  -Pandroid.aapt2FromMavenOverride=/path/to/aapt2
```

## Ingestion pipeline

The `.github/workflows/03-sync-jobs.yml` workflow runs on a schedule. It:

1. installs only `requirements-fetch.txt`,
2. fetches jobs with `scripts/fetch_sources.py` and gates on ingestion health,
3. publishes partitioned Parquet and gzipped edge shards to the Hugging Face
   dataset `Ferax12/applyallai-jobs` with `scripts/sync_hf_jobs.py`.

It needs the `HF_TOKEN` repository secret and no database, cache or API server.
You can compile all ingestion scripts without any server dependencies:

```bash
python3 -m py_compile scripts/*.py
```

### 3-engine JD parser

`scripts/jd_parser.py` runs three engines on each job description:

- GLiNER v2.1 (`urchade/gliner_medium-v2.1`) in the main Python 3.12
  interpreter.
- `ojd_daps_skills` in an isolated Python 3.11 virtualenv (`.venv-ojd`),
  because it needs `torch<2.0.0`.
- An ESCO/O*NET phrase matcher (`esco_matcher`).

Votes from two or more engines produce `parse_confidence` 0.85; all three
produce 1.0. `JD_MAX_NEURAL_JOBS` caps how many jobs run the neural engines
(default `250` per run). A description-hash cache (`jd_cache.sqlite3`, SQLite) skips
re-parsing unchanged descriptions. Each 03b run restores the newest cache by key
prefix and saves it under that run's key; GitHub keeps the newest copies and
removes the older ones.

Partition `index.parquet` files carry these columns: `remote_scope`,
`required_skills_json`, `preferred_skills_json`, `domain_tags_json`,
`parse_confidence`, `is_truncated`, and `description_hash`.

## Module layout

- `core/` — pure Kotlin, no Android dependencies:
  - `match/` — hard gates, calibrated blend, RRF, local rerank proxy; skill aliases are generated from `data/skill_aliases.json` (`python3 scripts/generate_skill_alias_table.py`; `:core:test` fails when the two differ)
  - `action/` — ATS Check audit engine (`AtsAuditEngine`), section-aware resume editor (`AtsResumeSections`), fix-and-recheck (`AtsFixGenerator`, `AtsRecheckEngine`)
  - `trust/` — trust dimensions and feed visibility
  - `audit/` — 5-pillar CV audit and calibration constants
  - `cvlab/` — Fix Queue detection, proposals, apply logic
  - `factdiff/` — Fact-Diff claim extraction and verification
  - `tailor/` — summary/bullet tailoring and cover-letter tones
  - `templates/` — single-column ATS template validation
  - `discovery/` — MinHash duplicate detection
- `app/` — Android client:
  - `data/` — `LayoutCvExtractor` + `GoldStandardCvParser` (on-device CV
    parsing), Room entities/DAOs, codecs, ranking, outbox, PDF export,
    `DiscoveryClient`
  - `ui/` — onboarding, jobs hub (Matched / Explore), job deep dive, CV Lab,
    Sniper sheet, Action hub, War Room, Intel, settings
  - `RadarViewModel.kt` — orchestration and UI state
- `scripts/` — ingestion helpers and jobs (fetch, classify, sync, cleanup,
  report). They use HTTP fetch, DuckDB, PyArrow/Parquet and Hugging Face Hub.

## Data and privacy notes

- Room schema history is exported to `app/schemas/`. Keep it committed so
  migration tests have a baseline.
- Room is encrypted with SQLCipher. A pre-existing plaintext `radar.db` is
  copied into the encrypted database on first launch with `sqlcipher_export`;
  the passphrase is generated once, encrypted with an Android Keystore AES-GCM
  key, and never stored in plaintext.
- CV files are parsed entirely on the device. Nothing is uploaded.
- The outbox is local-only: it records feedback events and is reconciled on
  launch.
- Notification permission and the `radar_alerts` channel are wired.
- "Delete everything" clears profile versions, personas, drafts, snapshots,
  exports, outbox rows, exported files, and appearance preferences. It is
  local-only.
