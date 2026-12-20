# CV Privacy Data Flow (Phase 1)

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Generated: 2026-12-16.
Scope: Android client and local storage. This document describes the verified
code on the default branch.

## 1. Principles

1. CV parsing, NER, reconciliation and default PDF export run on the device.
2. No CV text is written to logs or telemetry.
3. Every remote call that sends CV or profile data needs an explicit,
   per-purpose consent grant. The default denies all remote processing.
4. No server receives CV or profile data. The app has no remote CV path.

## 2. Inputs and local pipeline

```
USER DEVICE
  Input: PDF / DOCX / image (OCR) / pasted text
    |
    v
Local CV parser
  LayoutCvExtractor / CvFileParser / GoldStandardCvParser (on-device PDF engine + ML Kit OCR)
    |
    v
Resume-NER (on-device ONNX model, bundled under app/src/main/assets/models/resume-ner)
    |
    v
CvReconciler (merge, reject unsupported NER values, flag conflicts)
    |
    v
Domain consensus + CvQualityGate
    |
    v
Confirmed profile (Profile / StructuredCvProfile)
    |
    v
Room + SQLCipher local database (radar.db)
```

Key files:

- `app/src/main/java/com/jobradar/app/data/CvPipeline.kt` — ordered
  Fast -> NER -> reconciliation runner. It does not log CV text and does not make
  network calls.
- `CvFileParser.kt`, `LayoutCvExtractor.kt`, `GoldStandardCvParser.kt`,
  `ResumeNerParser.kt`, `CvReconciler.kt`, `CvQualityGate.kt`.
- `app/src/main/java/com/jobradar/app/data/Outbox.kt`,
  `DbKeyStore.kt` — encrypted local persistence.

The NER model is loaded from app assets; `ResumeNerParser` only performs an
HTTPS GET to the Hugging Face model host when a download path is used. No CV
text is sent in that request. `ensureModelDownloaded` currently copies the
bundled model only.

## 3. Local storage

| Data | Location | Protection |
| --- | --- | --- |
| Profile, applications, drafts, listing cache | `radar.db` (Room) | SQLCipher; passphrase derived from a Keystore-protected secret (`DbKeyStore`) |
| Processing consent grants | `SharedPreferences` key `radar`, `processing_consent_modes` | Default deny; cleared with app preferences |
| Preview/export PDFs | `filesDir/preview`, `filesDir/exports` | App-private storage; removed by Delete Everything |
| Resume-NER model | `filesDir/models/resume-ner` | App-private storage |

## 4. Network boundary

The app has no remote CV or profile path. `RemoteRadarClient` and
`PhaseIntelligenceClient` keep their public types and return an error; they open
no connection. The only network reads are public Hugging Face shards and free
public job feeds (`DiscoveryClient`). No bearer token, API URL or sign-in exists.
No endpoint can send CV text, a resume, a profile or a preference.

## 5. Consent contract

Shared vocabulary:

- Kotlin: `core/src/main/kotlin/com/jobradar/core/contracts/PrivacyContracts.kt`
- The Python copy was removed with the backend.

Modes (`ProcessingMode`): `ON_DEVICE`, `REMOTE_TAILORING`, `REMOTE_CV_EXPORT`,
`REMOTE_COVER_LETTER`, `REMOTE_RESEARCH`, `REMOTE_PREFERENCES`.

`ProcessingConsent` stores a set of granted remote modes. Rules:

- The default (`ProcessingConsent.DENY_ALL` / `ProcessingConsent()`) grants no
  remote mode.
- `ON_DEVICE` is always allowed and cannot be stored as a remote grant.
- `grant` / `revoke` change one mode at a time.
- Unknown wire values are ignored, not upgraded to a grant.

Android persistence: `ProcessingConsentStore` reads and writes the granted
modes in `SharedPreferences`. `RemoteRadarClient` takes a `consent` parameter
that defaults to `DENY_ALL` and checks the matching mode before any network
work. Call sites in `SplitViewModels` pass the stored consent.

Settings exposes one "Remote processing" switch. Turning it on grants every
remote mode; turning it off removes every grant and returns to on-device only.
Remote calls stay off (fail-closed) until the switch is on. Delete Everything
clears the stored grants.

## 6. Logging and telemetry

- Android app code under `app/src/main/java` has no `android.util.Log` or
  `println` calls in the CV pipeline files.
- No analytics or crash-reporting SDK is included in `app/build.gradle.kts`.
- Known gap: free-form exception messages and `HTTPException` details can
  still carry data if a future route puts CV content into an error message.
  Current CV-related errors use only exception type names or fixed strings.

## 7. Export and deletion

- `PdfExport.exportCv` renders locally. `exportCvServerFirst` also renders
  locally and returns `PdfSource.LOCAL`; no server call is on the critical
  path.
- `RadarViewModel.deleteEverything()` cancels outbox sync, clears stores,
  deletes `exports`/`preview` folders and `radar.db`, deletes the Keystore key,
  and clears `SharedPreferences` (including stored consent).

## 8. Regression tests for this phase

- `core/src/test/kotlin/com/jobradar/core/contracts/PrivacyContractsTest.kt` —
  default deny, per-purpose grant/revoke, wire parsing.
- `RemoteRadarClient` and `PhaseIntelligenceClient` return an error and open no
  connection, so no CV data can leave the device.
