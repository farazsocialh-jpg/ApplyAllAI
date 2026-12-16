# CV Privacy Data Flow (Phase 1)

Generated: 2026-12-16.
Scope: Android client, local storage, and the backend paths that can receive
CV-derived data. This document describes the verified code on branch
`strategic-impl`.

## 1. Principles

1. CV parsing, NER, reconciliation and default PDF export run on the device.
2. No CV text is written to logs or telemetry.
3. Every remote call that sends CV or profile data needs an explicit,
   per-purpose consent grant. The default denies all remote processing.
4. The backend stores and logs only what the called endpoint needs; log fields
   pass through an allow-list filter (`safe_log_fields`).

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
| Auth access/refresh tokens | `SharedPreferences` key `radar` | AES-256-GCM via Android Keystore (`AuthTokenCrypto`), fail-closed |
| Processing consent grants | `SharedPreferences` key `radar`, `processing_consent_modes` | Default deny; cleared with app preferences |
| Preview/export PDFs | `filesDir/preview`, `filesDir/exports` | App-private storage; removed by Delete Everything |
| Backend URL | `SharedPreferences` key `radar`, `api_base_url` | HTTPS required in release builds (`CvImportClient.isAllowedUrl`) |
| Resume-NER model | `filesDir/models/resume-ner` | App-private storage |

## 4. Network boundary

All remote calls use `HttpURLConnection` with a bearer token and an allowed URL
(HTTPS in release builds). The consent gate in `RemoteRadarClient` runs before
any payload is built or sent.

| Endpoint | Data that can be sent | Consent mode | Notes |
| --- | --- | --- | --- |
| `POST /api/v1/jobs/{id}/tailor` | Public job description + confirmed profile `master_facts` (profile bullets) | `REMOTE_TAILORING` | Not the raw CV. Local engine remains the offline fallback. |
| `POST /api/v1/cv/export-pdf` | Resume JSON from confirmed profile: name, headline, location, email, phone, summary, skills, experience, education, certifications, languages | `REMOTE_CV_EXPORT` | Local `PdfDocument` render is the default; server Typst is optional. |
| `POST /api/v1/cover-letter-exports` | Name, company, role, cover-letter paragraphs | `REMOTE_COVER_LETTER` | Downloads compiled PDF only when returned. |
| `POST /api/v1/jobs/{id}/research` | Company domain, optional contact name/role | `REMOTE_RESEARCH` | No CV data. |
| `PATCH /api/v1/settings/preferences` | Timezone or other preference patch | `REMOTE_PREFERENCES` | No CV data. |
| `POST /api/v1/match/score`, `/career/skills-gap`, `/cover-letter/generate` (`PhaseIntelligenceClient`) | Profile skills / verified skills / verified experience when called | Not yet gated | Current UI call sites only send public job text (`/jobs/sponsorship`, `/jobs/remote`) or read the source registry. Add `REMOTE_INTELLIGENCE` gating before sending profile data through these endpoints. |
| `POST /api/v1/sync/outbox` (`OutboxSyncWorker`) | Queued outbox events (application/draft metadata, no raw CV) | Not gated | Syncs local actions when signed in. |
| `GET /api/v1/radar/feed`, `/jobs/search`, discovery endpoints | Query parameters and public board identifiers | Not gated | Public job discovery, no CV data. |

### Backend receiver route with no Android caller

The server route `POST /api/v1/profiles/import` still exists in
`backend/app/main.py` and can parse uploaded CV files or raw text. Android has
no caller: `CvImportClient` only holds connection settings, and the old
`import()` upload method was removed. The route logs only status/engine fields
through `safe_log_fields`, but it is a residual server-side surface that should
be disabled or access-restricted in a later phase.

## 5. Consent contract

Shared vocabulary:

- Kotlin: `core/src/main/kotlin/com/jobradar/core/contracts/PrivacyContracts.kt`
- Python: `backend/app/contracts.py`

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
- Backend structured logs use `safe_log_fields` in
  `backend/app/http_helpers.py`. It allow-lists non-PII keys and drops values
  that are longer than 128 characters, contain `@`, or contain newlines.
  CV text, names, e-mails, phone numbers and filenames are never logged.
- Known gap: free-form exception messages and `HTTPException` details can
  still carry data if a future route puts CV content into an error message.
  Current CV-related errors use only exception type names or fixed strings.

## 7. Export and deletion

- `PdfExport.exportCv` renders locally. `exportCvServerFirst` also renders
  locally and returns `PdfSource.LOCAL`; no server call is on the critical
  path.
- `RadarViewModel.deleteEverything()` cancels outbox sync, sends
  `POST /api/v1/privacy/deletion-request` when signed in, clears stores,
  deletes `exports`/`preview` folders and `radar.db`, deletes the Keystore key,
  and clears `SharedPreferences` (including stored consent).

## 8. Regression tests for this phase

- `core/src/test/kotlin/com/jobradar/core/contracts/PrivacyContractsTest.kt` —
  default deny, per-purpose grant/revoke, wire parsing.
- `app/src/test/java/com/jobradar/app/data/ProcessingConsentStoreTest.kt` —
  persistence, tampered-value handling, and proof that `RemoteRadarClient`
  makes no network connection without consent.
- `backend/tests/test_privacy_phase1.py` — Python consent defaults,
  `safe_log_fields` redaction, no Android CV upload path, no logging in the CV
  pipeline, consent gates present for every remote method.
- `backend/tests/test_core_data_contracts.py` — Kotlin and Python
  `ProcessingMode` vocabularies stay equal.
