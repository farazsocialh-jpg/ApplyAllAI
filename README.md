# APPLYALLAI — Personal Job Radar

An offline-first Android app for a disciplined job search: an on-device CV
parser that fills your profile from a PDF, DOCX or pasted text, a ranked radar
of traceable job listings, a 5-pillar CV audit with a guided Fix Queue, and a
one-change-at-a-time CV tailor with Fact-Diff guardrails.

The repository has three parts: the Android client (`app/`), the pure-Kotlin
domain logic it shares (`core/`), and the optional FastAPI + Postgres job
discovery service (`backend/`). The app works without a backend; the backend
adds live multi-engine discovery.

## What is implemented

- **3-step onboarding** — (1) add your CV, (2) quick review of everything that
  was extracted with a CV score and feedback, (3) job preferences. Every field
  is user-editable before the Master Profile is frozen.
- **On-device 3-pass CV parser** — pass 1 extracts layout with
  PDFBox-Android (`LayoutCvExtractor`, reading `yDirAdj`/`xDirAdj` so pages are
  never upside down and only genuine two-column layouts are reordered), DOCX
  through its OOXML `word/document.xml`, and scanned PDFs through `PdfRenderer`
  plus ML Kit text recognition. Pass 2 runs a layout parse and a deterministic
  ATS pattern parse in parallel and audits the merge. Pass 3 reparses only the
  sections the audit flagged (truncated bullets, missing employer or dates,
  mangled education years, mixed certifications/achievements). A Deep mode
  (local Qwen3-0.6B repair) is shown disabled in onboarding: the quantized
  model is not bundled yet, so the pipeline records it as deferred.
- **3-tab UI** — `Jobs` (search, filter chips, compact list or focus deck),
  `Tailor CV` (CV Lab, Fix Queue, templates, PDF export), and `Tracker`
  (War Room pipeline, follow-ups, outreach, offers). A `Tools` sheet in the
  Tracker opens exports, appearance and data controls.
- **Multi-engine job discovery (`backend/`)** — direct ATS boards, Schema.org
  JSON-LD on career pages, free public/national feeds (Remotive, Arbeitnow and
  others), best-effort board connectors, and the free Hugging Face catalog.
  Paid third-party job APIs (JSearch, SerpAPI, Jooble, Adzuna, Reed) are
  disabled for zero-paid-API compliance; see `docs/ZERO_PAID_COMPLIANCE.md`.
  The Android app falls back to free public feeds and pasted job links when the
  backend is unreachable.
- **Trust and ranking** — hard eligibility gates, trust dimensions, calibrated
  match scoring, MinHash duplicate collapsing.
- **Local-first persistence** — Room encrypted with SQLCipher; the passphrase is
  wrapped by a non-exportable Android Keystore key. Feedback is queued in a
  local outbox.

## Requirements

- JDK 17
- Android SDK 35 (`compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`)
- Gradle wrapper (Gradle 8.x, version catalog in `gradle/libs.versions.toml`)
- Python 3.11+ only if you run the backend

Set `ANDROID_HOME` (or `sdk.dir` in `local.properties`) before building.

## Build and test

```bash
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug assembleDebug --no-daemon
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

Backend:

```bash
cd backend
python3 -m pytest -q
```

## Module layout

- `core/` — pure Kotlin, no Android dependencies:
  - `match/` — hard gates, calibrated blend, RRF, local rerank proxy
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
  - `ui/` — onboarding, radar feed, job deep dive, CV Lab, Sniper sheet,
    War Room, Intel, settings
  - `RadarViewModel.kt` — orchestration and UI state
- `backend/` — FastAPI service:
  - `app/main.py` — REST surface (`/api/v1/jobs/search`, discovery scan,
    radar feed, profile import); `app/api_v24.py` adds tailoring routes
  - `app/services/engines/` — ATS, boards, schema.org/web crawler and JobSpy
    engines
  - `app/services/` — indexing, linkage, CV parsing, grounded tailoring
  - `tests/` — pytest suite

## Data and privacy notes

- Room schema history is exported to `app/schemas/`. Keep it committed so
  migration tests have a baseline.
- Room is encrypted with SQLCipher. A pre-existing plaintext `radar.db` is
  copied into the encrypted database on first launch with `sqlcipher_export`;
  the passphrase is generated once, encrypted with an Android Keystore AES-GCM
  key, and never stored in plaintext.
- CV files are parsed entirely on the device. Nothing is uploaded unless you
  configure a backend URL and token in Settings.
- The outbox is local-only: it records feedback events and is reconciled on
  launch.
- Notification permission and the `radar_alerts` channel are wired.
- "Delete everything" clears profile versions, personas, drafts, snapshots,
  exports, outbox rows, exported files, and appearance preferences.

## Remaining production items

1. Server-side scheduling and rate limits for the discovery engines (client
   connectors already use bounded concurrency, caching and circuit breakers).
2. Tenant authentication and Postgres row-level security for the hosted API
   (implemented; CI verifies RLS isolation and backup/restore with Postgres).
3. WorkManager outbox replay and the First-Mover alert engine against a live
   feed.
4. Additional ATS connectors and richer salary normalization.
5. Multi-page OCR review UI beyond the current local PDF preview.
