# APPLYALLAI — Personal Job Radar

An offline-first Android client for a disciplined job search: a ranked radar of
traceable listings, a 5-pillar CV audit, a Fix Queue, and a one-change-at-a-time
application sniper with Fact-Diff guardrails.

This repository currently contains the **Android increment** of the Personal Job
Radar specification (Phases 0–2, partial). The backend, crawlers, document
parsers, and LLM services described in the full specification are **not**
implemented here yet.

## Status at a glance

- Radar, trust assessment, ranking, dedupe, and hard-eligibility gates: implemented against demo fixtures.
- CV audit (Impact, Market Fit, ATS, Language, Hygiene): implemented locally over pasted text.
- Fix Queue, Sniper review, cover-letter tones, single-column PDF export: implemented.
- Structured profile (dated roles, education, certifications, projects) feeds skill recency and the chronology check: implemented.
- Room is encrypted with SQLCipher; the passphrase is random and wrapped by a non-exportable Android Keystore key.
- Discovery, PDF/DOCX parsing, authentication, WorkManager outbox sync, and server-side validation: **not implemented** in this increment.

Listings come from `DemoData` and are labelled as demo fixtures in the UI and in
exports. Do not treat the radar contents as live market data.

## Requirements

- JDK 17
- Android SDK 35 (`compileSdk = 35`, `minSdk = 26`)
- Gradle wrapper (uses Gradle 8.9 / AGP from the version catalog)

Set `ANDROID_HOME` (or `sdk.dir` in `local.properties`) before building the app.

## Build and test

```bash
# Core logic tests (JVM)
./gradlew :core:test

# App unit tests (codecs)
./gradlew :app:testDebugUnitTest

# Debug APK
./gradlew :app:assembleDebug
```

On an `aarch64` host, if the fetched `aapt2` binary is the wrong architecture,
pass a native override:

```bash
./gradlew :app:assembleDebug \
  -Pandroid.aapt2FromMavenOverride=/path/to/aapt2
```

The debug APK is written to `app/build/outputs/apk/debug/`.

## Module layout

- `core/` — pure Kotlin domain logic, no Android dependencies:
  - `match/` — hard gates, calibrated blend, RRF, local rerank proxy
  - `trust/` — trust dimensions and feed visibility
  - `audit/` — 5-pillar CV audit and calibration constants
  - `cvlab/` — Fix Queue issue detection, proposals, apply logic
  - `factdiff/` — Fact-Diff claim extraction and verification
  - `tailor/` — summary/bullet tailoring and cover-letter tones
  - `templates/` — single-column ATS template validation
  - `discovery/` — MinHash duplicate detection
- `app/` — Android client:
  - `data/` — Room entities/DAOs, codecs, ranking, outbox, PDF export
  - `ui/` — onboarding, radar feed, job deep dive, CV Lab, Sniper sheet, settings
  - `RadarViewModel.kt` — orchestration and UI state

## Data and privacy notes

- Room schema history is exported to `app/schemas/`. Keep it committed so
  migration tests have a baseline.
- Room is encrypted with SQLCipher. A pre-existing plaintext `radar.db` is
  copied into the encrypted database on first launch with `sqlcipher_export`;
  the passphrase is generated once, encrypted with an Android Keystore AES-GCM
  key, and never stored in plaintext.
- The outbox is local-only. It records feedback events and is reconciled on
  launch; there is no remote sync worker yet.
- Notification permission and the `radar_alerts` channel are wired. The
  First-Mover alert engine waits for a live feed and sync worker.
- "Delete everything" clears profile versions, personas, drafts, snapshots,
  exports, outbox rows, exported files, and appearance preferences.

## Known gaps

See the Phase 0–2 audit findings for the full list. The largest remaining items
are:

1. Real discovery/crawlers and a server feed (Tier 1–3 connectors).
2. Server-side PDF/DOCX parsing, so structured experience is entered manually
   rather than extracted, and PyMuPDF/Typst export validation.
3. Authentication (Argon2id, JWT, Google OIDC) and backend RLS.
4. WorkManager outbox replay and the First-Mover notification engine.
5. OCR fallback and zoom/multi-page review beyond the local PDF preview.
