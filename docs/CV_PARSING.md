# CV parsing and profile intelligence

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Status: unified sequential on-device pipeline. Every CV file and every pasted
CV runs the same path. No CV text is uploaded.

## 1. Audit before change

See `docs/CV_PARSING_AUDIT.md` for the Phase 1 dependency map, defects and
existing test coverage.

## 2. Extractors

### One extractor

`CvFileParser` takes PDF and DOCX text from `LayoutCvExtractor` and keeps only
the image OCR path. The layout pass and the plain-text pass cannot read the
same file differently.

### DOCX

- `w:br w:type="page"` and `w:lastRenderedPageBreak` move later lines to the
  next page. The pair is counted once.
- Table cells stay on one line: `Cell A | Cell B`.
- `w:sz` gives the real run size in points; bold is read from `w:b` and its
  `w:val="0"/"false"/"off"` form.
- Header and footer parts are read, and the body decides the page count.

### Multi-page and multi-column PDF

Page-by-page reading is unchanged (positional `xDirAdj`/`yDirAdj`, top-down).
A page is split into columns only when both halves are dense, tall clusters
with a real gutter. Page numbers stay attached to every line.

### Non-English CVs

Section headings and date ranges include German, French and Spanish. Accents
are removed by the existing normaliser, so `Formación` matches `formacion`.

### Advances carried from the earlier parser

- `StructuredCvProfile.provenance` records page, section, parser pass and
  whether a value was printed (`EXPLICIT`) or derived (`INFERRED`).
- `StyledLine` keeps OCR page and confidence. A file with low-confidence OCR
  lines shows a warning in Quick Review.
- `CvFileParser` and `CvTextParser` no longer call the backend.
- Section parsing now keeps languages, memberships, publications, teaching,
  research and funding apart from awards and projects.

## 3. Sequential pipeline

`CvPipeline.parse()` runs four stages in a fixed order:

1. **Stage A, Fast parser.** `GoldStandardCvParser` runs the layout, ATS pattern
   and targeted repair passes. It keeps page and section evidence.
2. **Stage B, NER.** `ResumeNerParser.parseAndClose` runs the bundled on-device
   model on the original CV lines. It receives the Fast profile as extra
   context. It returns entities plus close-range relationships (title at
   employer, degree at institution), each with a source excerpt and page. It
   does not merge itself into a profile.
3. **Stage C, Reconciliation.** `CvReconciler` compares the original text, the
   Fast profile and NER entity by entity:
   - NER entities below 0.55 confidence or without a source excerpt are
     rejected.
   - Values are compared field by field. A supported value resolves a
     disagreement. When both sides are supported, the field is marked
     `CONFLICT`, both values are kept in the evidence record, and the field is
     not merged.
   - Skills pass through `CvSkillTaxonomy`; real synonyms collapse to one
     canonical label and related concepts stay separate.
   - Education and experience dates are checked for a valid year and a valid
     order. Invalid dates are cleared from the canonical entry and marked
     `NEEDS_REVIEW`.
   - Missing fields get `NOT_FOUND`. No missing value is invented.
4. **Stage D, Canonical profile.** Every field keeps its normalised value,
   source excerpt, page, parser provenance, confidence, validation status and
   unresolved conflict values. The statuses are `VERIFIED`,
   `HIGH_CONFIDENCE`, `NEEDS_REVIEW`, `CONFLICT` and `NOT_FOUND`.

`CvDomainConsensus` runs after reconciliation. A resolved domain conflict or a
domain confidence below 0.60 adds `domain_review` to the quality report.

## 4. Reliability and UX

- Stage progress and user-facing labels come from `CvPipelineStage`.
- Each completed stage records wall-clock time in `stageTimingsMs`.
- If NER is unavailable or fails, the profile is marked `degraded`, the
  incomplete stage is listed as `ner`, and the quality gate reports
  `ner_incomplete`. It is never labelled verified.
- A new upload cancels the previous parse job, and a failed parse keeps the
  previous valid review and profile.
- Parser errors use fixed messages and never print CV content.

## 5. Limits

- DOCX has no real page model. Page numbers come from explicit breaks and
  Word's layout hint; a file exported without either reports page 1.
- Tables are flattened to `Cell A | Cell B` lines. A table used as a visual
  layout is read in row order, not as columns.
- OCR and ONNX NER need an Android device. JVM tests check the logic and fake
  stage providers; they do not measure model accuracy on a physical device.
- The Qwen3-0.6B Deep refinement is removed and is not part of the product.

## 6. Domain intelligence

`:core` holds `CvSkillTaxonomy`. It is a list of canonical skill concepts with
a career family, true synonyms and separate related concepts. Current coverage:

- academic and research roles;
- scientific research;
- environmental sciences and chemistry, including FTIR, XRD, SEM-EDX, GC-MS,
  HPLC, AAS, environmental remediation, wastewater treatment and biofuel
  research;
- healthcare and life sciences;
- engineering;
- finance and accounting;
- business and management;
- education and teaching;
- laboratory and technical work;
- IT, data and software;
- skilled trades.

`CvDomainConsensus` uses the same taxonomy and adds domain buckets for life
sciences, laboratory work, business management, education and skilled trades.
Related concepts stay in `SkillTerm.related`; they are never treated as the
same skill. Reconciliation uses the taxonomy to collapse true synonyms and
deduplicate skills across Fast and NER.

## 7. Benchmark

See `docs/CV_PARSING_BENCHMARK.md` for the labelled dataset, metric definitions
and measured results.
