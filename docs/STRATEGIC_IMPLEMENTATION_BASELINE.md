# Strategic Implementation Baseline (Phase 0)

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Generated: 2026-12-15. No application source code was modified for this document.

Repository: `farazsocialh-jpg/ApplyAllAI`
Branch: `strategic-impl`
HEAD commit: `3647f477` (`ci: number workflows by execution order and remove legacy/master CIs`)

This baseline records the verified state of the three product differentiators
(privacy-first CV processing, Fact-Diff factual integrity, evidence-backed
eligibility/ATS validation) plus their supporting contracts, tests and gaps.
It is the Phase 0 deliverable required before any Phase 1 work.

---

## 1. Repository shape

Top-level modules: `core/` (pure Kotlin domain), `app/` (Android), plus docs,
scripts, data and workflows. The FastAPI `backend/` module was removed on
2026-12-20.

- Android Gradle modules: `:app`, `:core`.
- Core tests: `core/src/test/` (24 files).
- App tests: `app/src/test/` (19 files).

Existing supporting docs already present and authoritative:
`docs/REPOSITORY_AUDIT.md`, `docs/IMPLEMENTATION_ROADMAP.md`,
`docs/CORE_DATA_CONTRACTS.md`, `docs/CV_PARSING.md`,
`docs/ELIGIBILITY_REMOTE_SPONSORSHIP.md`, `docs/SKILLS_AND_RANKING.md`,
`docs/TESTING_REPORT.md`, `docs/PRODUCTION_DEPLOYMENT.md`.

---

## 2. Differentiator 1 — Privacy-first CV processing

### 2.1 Implemented behaviour

- On-device CV pipeline: `app/.../data/CvPipeline.kt` runs Fast parser ->
  Resume-NER -> reconciliation -> domain consensus. Comment in the file states
  "No CV text is logged or sent to a network service."
- `app/.../data/CvImportClient.kt` no longer exposes an `import()` upload path;
  it only holds backend connection settings and token read/migration. The
  backend `/api/v1/profiles/import` route still exists server-side but has no
  Android caller. This makes the on-device privacy claim true by absence of a
  caller.
- `app/.../data/PdfExport.kt` renders the final PDF on the device with
  `PdfDocument`; `exportCvServerFirst` renders locally first and treats the
  backend Typst compile as optional (returns `PdfSource.LOCAL`).
- Local persistence: Room + SQLCipher (documented in `REPOSITORY_AUDIT.md`).
- Logging: backend uses `safe_log_fields` and never logs CV text
  (`backend/app/main.py`).

### 2.2 Remote processing paths found

- `app/.../data/RemoteRadarClient.kt` calls backend endpoints for tailoring
  (`/api/v1/jobs/{id}/tailor`), research, Typst CV export
  (`/api/v1/cv/export-pdf`) and preference sync. Tailoring sends
  `job_description` and `master_facts` (user-selected facts), not the raw CV.
  CV export sends a `resume` JSON built from the confirmed profile.
- `backend/app/services/cv_parser.py` exists server-side but has no Android
  caller.

### 2.3 Consent contract

- No `ProcessingMode` / `ProcessingConsent` contract found in the codebase.
  Remote processing is gated only by presence of an auth token and a configured
  backend URL, not by an explicit per-purpose consent record.
- Status: **MISSING**. Required for Phase 1.

### 2.4 Relevant files

- `app/src/main/java/com/jobradar/app/data/CvPipeline.kt`
- `app/src/main/java/com/jobradar/app/data/CvFileParser.kt`, `LayoutCvExtractor.kt`,
  `GoldStandardCvParser.kt`, `CvReconciler.kt`, `CvQualityGate.kt`
- `app/src/main/java/com/jobradar/app/data/ResumeNerParser.kt`
- `app/src/main/java/com/jobradar/app/data/PdfExport.kt`
- `app/src/main/java/com/jobradar/app/data/RemoteRadarClient.kt`
- `app/src/main/java/com/jobradar/app/data/CvImportClient.kt`
- `app/src/main/java/com/jobradar/app/data/AuthTokenCrypto.kt`
- `backend/app/services/cv_parser.py`, `backend/app/main.py`

### 2.5 Tests

- `core/src/test/.../cvlab/*` and `app/src/test/...` CV parser tests.
- No automated test verifies that CV text is absent from network requests or
  logs. Status: **MISSING**.

---

## 3. Differentiator 2 — Fact-Diff (factual integrity)

### 3.1 Implemented behaviour

- `core/.../factdiff/FactDiff.kt` defines `ClaimExtractor`, `FactDiffGuard`,
  `FactDiffResult`, `AcceptedClaim`, `RejectedClaim`, `ClarificationQuestion`.
- Claim kinds: `NUMBER`, `DATE`, `TOOL`, `PROPER_NOUN`, `CAUSAL`.
- Two-stage verification: (a) entity diff against evidence; (b) source-bullet
  co-occurrence check plus causal connector check.
- LRU cache (500 entries) for extracted claims.
- Backend: `backend/app/services/factdiff.py` and `backend/tests/test_factdiff_golden.py`.

### 3.2 Gaps against the strategic contract

- Claim categories limited to 5; strategic contract requires 18 (numbers,
  percentages, financial values, dates, employment periods, job titles, employer
  names, education, certifications, technical skills, tools/platforms, leadership
  responsibilities, team sizes, project ownership, business impact, causal claims,
  scope/scale, achievements).
- No claim-level evidence model carrying `sourceBulletIds` / source references on
  accepted claims (`AcceptedClaim.evidence` is a free-text string "source", not an
  id).
- No semantic comparison / contradiction detection beyond token co-occurrence;
  inflated responsibility, seniority inflation, unsupported leadership are not
  detected.
- No export protection: nothing blocks export of a CV with unresolved
  unsupported/contradicted claims. `PdfExport` does not consult Fact-Diff.
- No claim status enum (`SUPPORTED/UNSUPPORTED/AMBIGUOUS/CONTRADICTED`).

### 3.3 Relevant files

- `core/src/main/kotlin/com/jobradar/core/factdiff/FactDiff.kt`
- `core/src/test/kotlin/com/jobradar/core/factdiff/FactDiffTest.kt`
- `backend/app/services/factdiff.py`
- `backend/tests/test_factdiff_golden.py`
- `app/src/main/java/com/jobradar/app/data/Sniper.kt` (review decisions)
- `app/src/main/java/com/jobradar/app/data/PdfExport.kt`

---

## 4. Differentiator 3 — Eligibility (fail-closed)

### 4.1 Implemented behaviour

Backend:
- `backend/app/contracts.py`: `EligibilityState`, `SponsorshipState`,
  `SponsorLicence`, `RemoteScope`, `FieldEvidence`, `Eligibility`, `Sponsorship`,
  `RemoteEligibility`, `JobContractFacts` with neutral defaults.
- `backend/app/services/search.py`: `evaluate_eligibility()`, `EligibilityPolicy`,
  `EligibilityResult`, `filter_eligible`, `policy_from_persona`, G_elig gates.
- `backend/app/services/remote_scope.py`: `remote_scope_from_text`,
  `covers_country` with WORLDWIDE/REGION/COUNTRY/UNCLEAR.
- `backend/app/services/remote_eligibility.py`: `classify_remote`, `is_eligible`.
- `backend/app/services/sponsorship.py`, `sponsor_register.py`.
- `backend/app/services/job_search.py`: wires `eligibility.evaluate_eligibility`
  into `_listing()` when a policy is present; `JobSearchRequest.eligibility_policy()`
  builds policy from request facts (nullable).
- `backend/app/services/ranking.py`: country filter keeps worldwide-remote rows.

Android:
- `core/.../contracts/JobContracts.kt`: matching enums and data classes.
- `core/.../match/` (HardGates, MatchScorer, FitScoring, SkillTaxonomy).
- `app/.../data/RadarRanker.kt`, `Models.kt`.
- `app/.../data/DiscoveryClient.kt` parses contract fields.

### 4.2 Gaps

- Eligibility integration depends on client sending `needs_sponsorship`,
  `residence_country`, `work_authorisations`. When none are sent, policy is
  `None` and the stored eligibility value is kept (could be UNCLEAR default).
  This is acceptable fail-closed default but must be verified end-to-end.
- Android consumption of backend eligibility decision: needs verification that
  `Listing` carries `eligibility` state and that feed filtering uses it.
- Sponsorship parsing: `sponsorship_for_job` location not inspected here; verify.
- Remote scope on Android: verify `RemoteEligibility` parsing and display.

### 4.3 Relevant files

- `backend/app/contracts.py`, `backend/app/services/search.py`,
  `backend/app/services/remote_scope.py`, `backend/app/services/remote_eligibility.py`,
  `backend/app/services/sponsorship.py`, `backend/app/services/sponsor_register.py`,
  `backend/app/services/job_search.py`, `backend/app/services/ranking.py`,
  `backend/app/services/job_index.py`
- `core/src/main/kotlin/com/jobradar/core/contracts/JobContracts.kt`
- `core/src/main/kotlin/com/jobradar/core/match/*`
- `app/src/main/java/com/jobradar/app/data/RadarRanker.kt`,
  `app/src/main/java/com/jobradar/app/data/DiscoveryClient.kt`,
  `app/src/main/java/com/jobradar/app/data/Models.kt`

### 4.4 Tests

- `backend/tests/test_phase2_eligibility.py`
- `backend/tests/test_remote_eligibility.py`
- `backend/tests/test_core_data_contracts.py`
- `core/src/test/.../match/*`

---

## 5. ATS Preflight

### 5.1 Implemented behaviour

- `core/.../templates/AtsTemplates.kt`: `AtsTemplateStudio` with 7 templates,
  `validate()` checks two-column markers, standard headers, contact email,
  overlong lines, compact template length. Disclaimer:
  "Tested against internal parser checks — not a universal ATS compatibility
  guarantee."
- `FindingSeverity` has only `INFO`, `WARNING` (no CRITICAL).
- `PdfExport` writes PDF locally; no post-generation text extraction.

### 5.2 Gaps

- No structural validation beyond heuristics (Layer A partial).
- No layout validation of the generated PDF (Layer B/C).
- No content extraction validation comparing PDF text to intended content.
- No Fact-Diff recheck after export (Layer D).
- No PDF text extraction step (Layer E).
- No CRITICAL severity.

### 5.3 Relevant files

- `core/src/main/kotlin/com/jobradar/core/templates/AtsTemplates.kt`
- `app/src/main/java/com/jobradar/app/data/PdfExport.kt`
- `core/src/main/kotlin/com/jobradar/core/audit/BulletHeuristics.kt`

### 5.4 Tests

- `backend/tests/test_ats_parse_check.py`
- Core tests for templates (search `AtsTemplates`).

---

## 6. Evidence-first UI / trust

### 6.1 Implemented behaviour

- `core/.../audit/CvAudit.kt`: 5-pillar audit with weighted score and
  `ScoreBand`. This is an opaque composite score.
- `core/.../trust/Trust.kt`: `TrustEngine` with employer/listing/activity
  dimensions and `TrustStatus`, `FeedVisibility`, evidence list.
- `app/.../ui/components/Badges.kt` displays tier/eligibility/sponsorship/etc.

### 6.2 Gaps

- Audit score presented as a number; strategic direction is to replace opaque
  scores with findings where appropriate.
- Trust: source evidence must be shown; positive defaults must be removed.
- Eligibility must be separate from match percentage.

### 6.3 Relevant files

- `core/src/main/kotlin/com/jobradar/core/audit/CvAudit.kt`
- `core/src/main/kotlin/com/jobradar/core/trust/Trust.kt`
- `app/src/main/java/com/jobradar/app/ui/components/Badges.kt`
- `app/src/main/java/com/jobradar/app/ui/feed/JobsHubScreen.kt`,
  `app/src/main/java/com/jobradar/app/ui/feed/JobsFeedModels.kt`,
  `app/src/main/java/com/jobradar/app/ui/job/JobDeepDiveScreen.kt`

---

## 7. CV data flow (privacy) — summary

Documented in detail in `docs/CV_PRIVACY_DATA_FLOW.md` (to be created in
Phase 1). Current verified summary:

```
USER DEVICE
   |
CV IMPORT (PDF/DOCX/Image/Paste)
   |
LOCAL CV PARSER (LayoutCvExtractor / CvFileParser / OCR)
   |
RESUME NER (on-device model)
   |
FACT RECONCILIATION (CvReconciler)
   |
LOCAL PROFILE (Room + SQLCipher)
   |
FACT-DIFF GUARD (core/factdiff)
   |
CV GENERATION (Sniper)
   |
ATS PREFLIGHT (AtsTemplateStudio)
   |
PDF EXPORT (PdfExport, on-device)
```

Remote paths (separate, consent not enforced):
- `RemoteRadarClient.tailor` sends job description + master facts.
- `RemoteRadarClient.cvExportPdf` sends resume JSON for Typst compile.
- `RemoteRadarClient.patchPreferences` sends settings.

No automatic CV text upload exists (CvImportClient.import removed). Tokens
stored via `AuthTokenCrypto` (Keystore-backed, migrated from plaintext).

---

## 8. Verified defects in strategic scope (from REPOSITORY_AUDIT.md)

- P0-1: eligibility engine not in live path — **partially resolved**: wired in
  backend `job_search._listing()` when policy present; Android consumption
  needs verification.
- P0-2: sponsorship positive default — **resolved in contract**: `Listing`
  no longer defaults to true; sponsorship parsed; silence stays UNKNOWN.
- P0-3: remote scope not modelled — **resolved in contract**: RemoteScope +
  remote_scope module; worldwide treated as not universally accessible.
- P2-6: backend CV import dead on client — **resolved**: import path removed.
- P2-8: OCR uncertainty not shown — partially: provenance/OCR pages carried;
  display needs verification.

Remaining strategic defects:
- Consent contract missing (privacy).
- Fact-Diff claim model incomplete (no evidence ids, no semantic checks, no
  export protection).
- ATS preflight only structural heuristics (no PDF extraction, no fact recheck).
- Opaque audit scores still primary UI.

---

## 9. Required changes by phase (summary)

- Phase 1 (privacy): document full CV data flow; add consent contract;
  add privacy regression tests; verify no CV in logs/telemetry.
- Phase 2 (eligibility): verify end-to-end Android consumption; add unclear
  explanations in UI; tests for all dimensions.
- Phase 3 (Fact-Diff 2.0): extend claim categories; add claim-level evidence
  with source ids; semantic contradiction detection; export protection.
- Phase 4 (ATS preflight): add PDF text extraction validation; fact integrity
  recheck; CRITICAL severity; evidence-based findings.
- Phase 5 (evidence-first UI): replace opaque scores with findings where
  appropriate; trust evidence display; separate eligibility from match score.
- Phase 6 (scope/regression audit): no unrelated changes; full regression.

---

## 10. Dependencies between components

- Phase 1 before Phase 2/3/4 (consent affects remote tailoring/export paths
  used by Fact-Diff export and ATS).
- Phase 3 (Fact-Diff) consumed by Phase 4 (ATS fact integrity recheck) and
  Phase 5 (UI).
- Phase 2 (eligibility) consumed by Phase 5 (badges/explanations).
- Phase 4 (ATS) consumes Phase 3 evidence model.
- Database migrations: additive only (Room v9+ if needed).

---

## 11. Tests inventory (current)

Backend (`backend/tests/`): 48 modules. Relevant:
`test_phase2_eligibility.py`, `test_remote_eligibility.py`,
`test_core_data_contracts.py`, `test_factdiff_golden.py`,
`test_cv_parser.py`, `test_cv_parser_contacts.py`,
`test_ats_parse_check.py`.

Core (`core/src/test/`): 24 files. Relevant:
`factdiff/FactDiffTest.kt`, match tests, audit tests.

App (`app/src/test/`): 19 files. Relevant: CV parser tests, RadarRanker tests.

Missing tests (to add in later phases):
- Privacy: CV text absent from network requests/logs.
- Fact-Diff: claim-level evidence, semantic contradiction, export protection.
- ATS: PDF extraction validation, fact integrity recheck.
- Eligibility: all dimensions + backend/Android consistency.

---

## 12. Features that must remain untouched

Per scope lock and roadmap non-goals:
- On-device 3-pass CV parser architecture (LayoutCvExtractor + GoldStandardCvParser).
- SQLCipher Room persistence and migrations.
- Local-first outbox and sync.
- Seed packs and public-feed fallback.
- Existing screens/navigation and Material 3 design system.
- Existing templates (improve validation, do not proliferate).
- Basic cover-letter functionality.
- OCR engine (ML Kit) — fix only privacy/integrity defects.
- Connector ecosystem — no new integrations.
- `build-apk.yml` and other CI workflows (not part of this strategy).
- Database user data (no destructive migrations).

---

## 13. Phase 0 acceptance criteria

- [x] Current implementation status documented.
- [x] Actual source files and classes recorded.
- [x] Existing functionality to preserve listed.
- [x] Verified defects recorded (with resolution status).
- [x] Required changes listed by phase.
- [x] Component dependencies listed.
- [x] Tests covering each area listed.
- [x] Features to remain untouched listed.
- [x] No application source code modified.

Phase 0 complete. Next authorised phase: Phase 1 (Privacy architecture and data
boundaries), pending approval.
