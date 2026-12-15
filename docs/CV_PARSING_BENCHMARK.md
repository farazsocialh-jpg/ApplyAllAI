# CV parsing benchmark

## Dataset

`app/src/test/resources/cv_benchmark.json` holds 14 synthetic, anonymised CVs
with expected labels. All names, emails and phone numbers use the reserved
`.invalid` domain. The dataset covers:

- academic researcher;
- environmental scientist (FTIR, XRD, SEM-EDX, GC-MS, HPLC, AAS,
  environmental remediation, wastewater treatment, biofuel research);
- chemistry professional;
- data engineer;
- software engineer;
- healthcare professional;
- finance professional;
- experienced manager;
- entry-level candidate;
- education/teaching professional;
- skilled trades;
- complex multi-page layout with publications, teaching, funding and languages;
- table/column skills rows;
- scanned OCR text format.

The scanned case uses clean OCR text. The JVM test does not run ML Kit OCR,
because ML Kit needs an Android device or emulator. OCR extraction itself is
covered by `CvCorpusTest` only at the scan-detection level.

## Method

`CvBenchmarkTest` runs two paths over the same files:

1. **Fast-only baseline**: `GoldStandardCvParser.parseDetailed` plus domain
   consensus.
2. **Sequential**: `CvPipeline.parseWith` with the real bundled quantized ONNX
   Resume-NER model. The test uses the JVM ONNX Runtime with the same model,
   config and vocabulary that are packaged in the APK.

The sequential test fails if NER does not complete in any case. It also applies
regression floors for precision, recall-related completeness, domain accuracy,
unsupported fields and duplicate rate.

## Metrics

- Field-level scalar precision and recall: name, email, phone, location.
- Entity extraction precision and recall: skills, titles, employers,
  institutions and degrees.
- Employment-history and education precision and recall: whole entry, including
  dates.
- Skill precision and recall: after deterministic synonym normalisation.
- Date precision and recall: start and end dates as a multiset.
- Domain classification accuracy: expected career domain against consensus.
- Duplicate extraction rate: repeated skills, roles or education entries in one
  profile.
- Unsupported/hallucinated field rate: extracted values with no matching source
  text or known skill alias.
- Profile completeness: expected fields and entries that matched.
- End-to-end parsing success rate: parse finished with a name and at least one
  role or skill.

## Measured results

Measured on 2026-12-15 with the repository toolchain (JDK 17, Android SDK 35,
Gradle wrapper, JVM ONNX Runtime 1.20.0):

| Metric | Fast-only baseline | Fast + NER + reconciliation |
| --- | ---: | ---: |
| Cases | 14 | 14 |
| Scalar field precision | 100.00% | 100.00% |
| Scalar field recall | 100.00% | 100.00% |
| Entity precision | 100.00% | 100.00% |
| Entity recall | 100.00% | 100.00% |
| Employment history precision | 100.00% | 100.00% |
| Employment history recall | 100.00% | 100.00% |
| Education precision | 100.00% | 100.00% |
| Education recall | 100.00% | 100.00% |
| Skill precision | 100.00% | 100.00% |
| Skill recall | 100.00% | 100.00% |
| Date precision | 100.00% | 100.00% |
| Date recall | 100.00% | 100.00% |
| Domain classification accuracy | 100.00% | 100.00% |
| Duplicate extraction rate | 0.00% | 0.00% |
| Unsupported/hallucinated field rate | 0.00% | 0.00% |
| Profile completeness | 100.00% | 100.00% |
| End-to-end success rate | 100.00% | 100.00% |

The benchmark found and fixed real defects before these numbers were reached:

- WordPiece detokenisation kept spaces before punctuation and split `SEM-EDX`
  into fragments.
- NER added a language or a degree phrase as a skill.
- NER added duplicate or cross-paired employment and education entries.
- A chemistry CV was classified as laboratory work after laboratory skills
  outscored its analytical chemist role.

## Limits and honesty rule

These are synthetic CVs written in common section formats. They are not an
independent random sample of real CVs, and they do not prove production
accuracy. Do not describe the system as 99.9% accurate. A 100% result on this
corpus only means that the current parser and NER model pass this fixed set.
Real-world PDFs with broken columns, unusual headings, OCR errors and unseen
skill vocabularies can still lose fields. Run the benchmark after every parser
or taxonomy change and report the new measured numbers.
