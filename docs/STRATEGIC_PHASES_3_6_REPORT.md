# Strategic Phases 3–6 Report

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Date: 2026-12-16
Branch: `strategic-impl`

## Phase 3 — Fact-Diff 2.0

- `core/.../factdiff/FactDiff.kt` now has the 18 `ClaimCategory` values from
  the strategic contract and four `ClaimStatus` values: `SUPPORTED`,
  `UNSUPPORTED`, `AMBIGUOUS`, `CONTRADICTED`.
- `AcceptedClaim` carries `status`, `category` and `evidenceIds`
  (`bullet-N`, `answer-N`, `confirmed-N`). A claim supported only by a fix
  answer or confirmed profile evidence is accepted as `AMBIGUOUS`.
- Semantic checks:
  - Seniority inflation: the source states a lower level (for example junior)
    than the proposal (for example senior) and is marked `CONTRADICTED`.
  - Unsupported leadership and responsibility inflation: a leadership verb
    that the source does not state is rejected; when the source only describes
    assisting or supporting, it is marked `CONTRADICTED`.
  - A changed metric in the same category is `CONTRADICTED` with the evidence
    value in the reason.
- Export protection: `FactDiffResult.exportAllowed` is false while any claim
  is unsupported or contradicted. `PdfExport` checks Fact-Diff before export,
  deletes the file and throws `PdfExportBlockedException` when blocked.
  Viewmodels catch the error and show the reason to the user.
- Backend `FactDiffV2` results carry `category` and `status`. The new
  `check_semantics=True` option adds the same semantic checks without changing
  the default golden behaviour. `semantic_violations` is exported for reuse.

## Phase 4 — ATS preflight

- `FindingSeverity` has `CRITICAL`. Each `TemplateFinding` has a `check` id
  and property-only `evidence` (counts and ratios, never CV text).
- Structural checks now classify empty or very short text, two-column markers
  and extracted-content loss as `CRITICAL`. Wide gaps, missing headers,
  missing contact email and overlong lines stay `WARNING`.
- New `AtsTemplateStudio.validateExportedPdf` checks:
  - readable characters;
  - content round trip: the words read back from the PDF against the intended
    CV text;
  - Fact-Diff recheck: any unresolved claim is a `CRITICAL`
    `fact_diff_export_gate` finding; supplied-evidence claims are reported as
    `INFO`.
- Android `PdfExport` reads the written PDF back with PDFBox
  (`extractPdfText`) after rendering and runs the preflight. A blocked export
  removes the file and raises `PdfExportBlockedException`.
- Backend `ats_parse_check` findings carry `severity` and `level()`;
  `check_pdf` and `check_docx` accept optional `expected_text` (content
  fidelity) and `evidence` (Fact-Diff recheck). Results expose
  `export_allowed`.

## Phase 5 — Evidence-first UI

- CV Lab shows a "Findings first" list of every pillar deduction before the
  diagnostic score. The score is labelled "Diagnostic score" and a note says
  it is not an employer ATS result. ATS findings show their property evidence
  and use the danger colour for `CRITICAL`.
- Job Deep Dive states that fit and eligibility are separate. Eligibility
  blockers, unclear reasons, eligibility evidence and trust evidence were
  already displayed after Phase 2.
- Job cards and deep dive keep the tier, eligibility, sponsorship, licence and
  remote scope badges.

## Phase 6 — Regression and audit

- Backend focused tests: `test_phase3_4_factdiff_ats.py`,
  `test_factdiff_golden.py`, `test_ats_parse_check.py` passed (9 passed,
  1 skipped). The full backend suite and all Android/core tests run in
  `.github/workflows/build-apk.yml`.
- No production deployment was done.
- UI changes were not viewed on a device or emulator in this environment.
