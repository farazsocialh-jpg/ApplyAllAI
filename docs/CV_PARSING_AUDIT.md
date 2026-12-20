# CV parsing audit and implementation plan

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Date: 2026-12-15. Scope: Android CV import, structured profile, review and job matching.

This document is the Phase 1 audit for the unified sequential CV parser. It records what exists before the refactor and the plan used in Phases 2 to 9.

## 1. Current dependency map

```text
Onboarding / Settings / CV Lab file picker
  -> RadarViewModel.importCvFile(bytes, name, mime)
       -> CvFileParser.extractText / LayoutCvExtractor
       -> debug build only: CvImportClient.parseCvText -> POST /api/v1/cv/parse
       -> CvPipeline.parse(context, lines, mode)
            -> GoldStandardCvParser.parseDetailed(lines)          (Fast)
            -> ResumeNerParser.parseAndClose(context, lines, stage1) (NER)
                 -> ResumeNerParser.mergeIntoProfile             (direct merge)
            -> CvDomainConsensus.analyzeExtracted / analyzeRawText / reconcile
            -> CvQualityGate.evaluate
       -> RadarViewModel.applyParsed -> OnboardingDraft.review + provenance
       -> QuickReviewStep (user edits)
       -> RadarViewModel.prepareProfile / confirmProfile -> buildProfile
            -> derivedSkills (explicit skills + inferred IT skill list)
            -> Profile
       -> ProfileStore / ProfileCodec (Room)
       -> RadarRanker.rank -> FitScorer / MatchScorer
```

Pasted text calls `CvTextParser.parse` and `GoldStandardCvParser.parse` directly. It does not pass through NER, reconciliation, domain consensus or the quality gate.

## 2. Findings

| Area | Finding | Evidence |
| --- | --- | --- |
| Selectable modes | The onboarding screen shows Fast, Accurate and a disabled Deep chip. | `ui/onboarding/OnboardingScreen.kt`: parsing-mode `FilterChip` row |
| Mode enum | `CvParseMode { FAST, ACCURATE, DEEP }` is passed from the draft to `CvPipeline.parse`. | `data/CvPipeline.kt` |
| Deep references | `CvParseMode.DEEP` only adds a diagnostic text line. No Deep parser exists. The Qwen3-0.6B model is not bundled. | `CvPipeline.kt`; `docs/CV_PARSING.md` section 5 |
| Deep UI wording | Onboarding calls Deep "Deferred (future)". README describes Deep as deferred. | `OnboardingScreen.kt`; `README.md` |
| NER input | NER reads the original `lines` text, but receives the Fast profile and merges into it with `ifBlank` and append rules. | `ResumeNerParser.kt`: `parseAndClose`, `mergeIntoProfile` |
| NER acceptance | Every entity with confidence at or above 0.55 is accepted. There is no check that its text appears in the source CV and no field-level conflict handling. | `ResumeNerParser.mergeIntoProfile` |
| NER evidence | `NerEntity` stores only label, text and confidence. Page and source line are lost. | `ResumeNerParser.kt` |
| NER relationships | No relationship model exists. Degrees and institutions are paired by list index. | `ResumeNerParser.mergeIntoProfile` |
| Reconciliation | There is no reconciliation engine. Fast wins every scalar conflict by `ifBlank`; skills and certifications are appended. | `ResumeNerParser.mergeIntoProfile`; `CvPipeline.parse` |
| Profile field states | `StructuredCvProfile` has provenance (page, section, pass, origin) but no confidence, validation state, evidence text or unresolved conflict. | `Models.kt`: `FieldProvenance` |
| Missing information | The quality gate only reports name, experience, skills, summary and NER confidence. It has no `NOT_FOUND` field state. | `CvQualityGate.kt` |
| Domain coverage | Domain rules cover nine coarse domains. They do not cover education/teaching, business management, laboratory technical work or skilled trades as separate families. | `core/.../JobDomain.kt`; `CvDomainConsensus.kt` |
| Domain skill rules | Environmental rules include FTIR, HPLC and GC-MS. They do not cover XRD, SEM-EDX, AAS, remediation, wastewater treatment or biofuel as one taxonomy. | `CvDomainConsensus.WEIGHTED_RULES` |
| On-device skill list | `derivedSkills` has a hard-coded IT list (`kotlin`, `kubernetes`, ...) and uses substring matching against prose. This drops non-IT skills and can turn prose into skills. | `RadarViewModel.derivedSkills` |
| CV sections | Languages and publications are mapped to the awards/projects sections. Memberships, teaching, research and funding have no model field. | `GoldStandardCvParser.SECTION_RULES`; `Models.kt` |
| Backend branch | Debug builds try the backend LLM parser first and bypass the on-device pipeline. Release builds do not. | `RadarViewModel.importCvFile` |
| Pasted text | Pasted text bypasses the sequential pipeline. | `CvTextParser.parse`; `RadarViewModel.startParse` |
| Degraded state | An NER failure only changes the stage label. The final profile can look verified although NER did not run. | `CvPipeline.parse`; `RadarViewModel.importCvFile` |
| Stage timings | No stage timing or stage result is recorded. | `CvPipeline.kt` |
| Retry/cancel | A second upload is ignored while `parseStatus == "parsing"`. There is no parse job handle or cancellation. | `RadarViewModel.importCvFile` |
| Profile persistence | `FieldProvenance` is kept in the onboarding draft in memory only. It is not saved in `OnboardingDraft` preferences or in `Profile`. | `OnboardingStore`; `Storage.kt` |
| Saved mode | `parseMode` is not written to preferences today. Old JSON that contains it must still load safely. | `OnboardingStore.save/load` |
| Backend contract | `POST /api/v1/cv/parse` and `CvEnsembleParser` (LLM, GLiNER fallback, deterministic fallback) have no mode field. | `backend/app/services/cv_parser.py` |

## 3. Existing tests and fixtures

| Test | What it covers |
| --- | --- |
| `GoldStandardCvParserTest` | Two-page BI CV: name, five roles, wrapped bullets, skills, dates, certifications, awards, confidence. Split employer rows and prose bullets. |
| `GoldStandardCvMetricsTest` | Entity deduplication, legacy direct merge, two-CV gold corpus, skill recall >= 0.5, domain consensus confidence. |
| `CvCorpusTest` | DOCX two pages/table/provenance, two-column PDF, German headings and open dates, image-only scan flag, OCR confidence flag. |
| `backend/tests/test_cv_parser.py` | Text routing, contacts, skill aliases, date normalisation, grounding, optional LLM/GLiNER/deterministic fallbacks. |
| `cv_gold_standard.json` | Two synthetic CVs: data/BI and environmental chemistry. |

Gaps: no benchmark with measured precision/recall per field, no academic, healthcare, finance, trades, education, management, entry-level or complex-format labels, no NER evidence test, no reconciliation conflict test, no degraded-stage test, no profile persistence test for field states.

## 4. Implementation plan

1. **Audit.** Record the map above. No code change.
2. **Remove modes.** Delete `CvParseMode` and Deep references. Remove the mode selector. Keep saved drafts loadable and remove legacy mode keys. Route pasted text and uploaded files through one pipeline.
3. **Sequential pipeline.** Stage A Fast -> Stage B NER on the original document with Fast as context -> Stage C `CvReconciler` -> Stage D canonical profile. NER returns evidence and relationships, not a merged profile. Reconciliation checks source support, resolves conflicts only from evidence and keeps unresolved conflicts.
4. **Domain intelligence.** Add an extensible skill taxonomy in `:core`, expand `JobDomain` and consensus rules, cover academic, research science, environmental/chemistry, life sciences, engineering, finance, business, education, laboratory/trade and IT/data families. Normalise aliases and keep related concepts separate.
5. **Benchmark.** Commit anonymised, diverse CV fixtures and labels. Measure field precision/recall, entity, employment, education, skill and date accuracy, domain accuracy, duplicate rate, unsupported field rate, completeness and success rate. Compare Fast-only baseline with the sequential/reconciled profile.
6. **Reliability.** Record stage timings, return degraded stages, support cancellation and safe retry, guard duplicate writes, preserve the previous valid profile on failure and keep CV text out of logs.
7. **Android UX.** Show one workflow with reading, detail analysis and reconciliation progress, then the review screen with field state and evidence.
8. **Job matching.** Use only verified/approved skills for match scoring. Keep inferred and related skills separate and persist field evidence with the master profile.
9. **Verification.** Run core and app unit tests, lint, backend tests, debug build and release checks when tools are available. Report only observed results.

## 5. Constraints kept

- On-device parsing stays the default and the only path for release builds.
- No paid API or paid AI service is added.
- Existing parser components are reused, not duplicated.
- No 99.9% accuracy claim is made without a measured benchmark.
