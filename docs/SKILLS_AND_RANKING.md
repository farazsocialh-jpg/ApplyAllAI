# Skills intelligence and ranking (Phase 3)

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Phase 3 replaces the similarity blend that was shown as "NN% Match" with one
deterministic fit score, a tier, and the reasons behind both. The feed order and
the displayed value are the same number.

## 1. Authority and ownership

| Fact | Owner | Where |
| --- | --- | --- |
| Eligibility, sponsorship, remote scope | Ingestion | `scripts/remote_eligibility.py`, `scripts/geo_eligibility.py` |
| Requirement strength, experience, seniority | Device | `core/match/FitScoring.kt` (`RequirementExtractor`) |
| Fit score, tier, order, displayed value | Device | `core/match/FitScoring.kt`, `app/data/RadarRanker.kt` |
| Skill relationships | Shared table | `core/match/SkillTaxonomy.kt` |

Why the requirement text is read on the device: the posting text is already on
the device for every cached, seeded and live listing, and the score is owned by
the client (Phase 1 decision). There is no server score, so there are no two
competing numbers.

## 2. Skill links

`SkillLink` gives every relationship a fixed weight, so a result can be tested.

| Link | Weight | Meets a mandatory requirement |
| --- | --- | --- |
| `EXACT` | 1.0 | yes |
| `SYNONYM` | 1.0 | yes |
| `RELATED` | 0.5 | no |
| `TRANSFERABLE` | 0.3 | no |
| `NONE` | 0.0 | no |

- `SYNONYM`: `PostgreSQL` / `postgres` / `psql`, `Apache Airflow` / `Airflow`,
  `Kubernetes` / `k8s`.
- `RELATED`: `SQL` and `PostgreSQL`, `SQL` and `Snowflake`, `Python` and
  `PySpark`, `Docker` and `Kubernetes`.
- `TRANSFERABLE`: `Spark` and `PySpark`, `dbt` and `ETL`, `Tableau` and
  `Power BI`.

A transferable or related skill earns partial credit in the score and is named in
the explanation, but it never closes a mandatory gap. `Spark` does not claim
`PySpark` as exact experience; that case has a test.

Only known skill names are recognised in text, so headings, employer names and
job titles cannot become requirements.

## 3. Mandatory, preferred and unknown

For each sentence the extractor takes the first cue that applies:

1. a preferred cue (`preferred`, `nice to have`, `bonus`, `plus`, `ideally`,
   `advantage`, `desirable`);
2. a mandatory cue (`must have`, `required`, `essential`, `mandatory`,
   `minimum of`, `at least`, `requirement`);
3. the current section heading (`Requirements`, `Must have`, `Nice to have`,
   `Preferred`).

With no cue at all the strength stays `UNKNOWN`. An unknown requirement is not a
match and not a gap: it does not earn credit and cannot block a tier.

## 4. Score and tiers

Weights are fixed and re-normalised over the parts that are known:

| Part | Weight |
| --- | --- |
| Mandatory skills | 0.60 |
| Preferred skills | 0.20 |
| Stated experience | 0.15 |
| Seniority | 0.05 |

A missing fact drops its weight; it never becomes free credit. A posting that
states no requirement at all gets score 0, `scored = false`, and the explanation
"The posting states no requirement; fit is not scored".

Tiers, in order:

| Tier | Rule |
| --- | --- |
| `SKILL_GAP` | at least one mandatory requirement is not met (link weight < 1.0); it wins over a high score |
| `POSSIBLE_FIT` | a stated experience requirement is missed, or the posting states nothing, or score < 0.60 |
| `GOOD_FIT` | score >= 0.60 |
| `STRONG_FIT` | score >= 0.85 and no mandatory gap |

A mandatory gap lowers the tier even when every other requirement matches. A
missed experience requirement caps the tier at `POSSIBLE_FIT`.

## 5. Display and order

- `RankedListing.fit` is the only displayed score (`percent`) and the only order
  key: `compareByDescending { it.fit.score }`, then listing id.
- Both feed cards and the deep dive show the tier label. The deep dive shows the
  score number, the tier, and the explanation lines.
- The `HIGH_MATCH` feed filter now means `STRONG_FIT`.
- The old reciprocal-rank fusion order is gone, so a card can never show a higher
  number above a lower one.

## 6. Limits

- Cues are read per sentence. A sentence that mixes "preferred" and "required"
  is treated as preferred.
- Only the shipped taxonomy is known. A skill outside it can still be extracted
  when a source sends it in `skills`, but it has no synonyms or relations.
- Seniority is read from title words only. It affects the score slightly and is
  reported in an explanation; it does not gate a tier.
- The deep dive gap list still uses the older exact-name comparison; Phase 8
  moves the display onto `FitResult`.
- The deep dive "Your fit breakdown" reads `FitResult.matchedSkills`,
  `partialSkills` and `gapSkills`, and `FitNarrative` writes the advice. The old
  `SkillGapAnalyzer` / `JobSkillExtractor` pair is deleted, so there is one
  matcher. A related or transferable skill shows as a partial gap, because it
  does not meet a mandatory requirement.

## 7. Tests

- `core/.../match/SkillTaxonomyTest.kt`: exact, synonym, related, transferable,
  unknown, canonical names, text recognition, `SQL` not read inside `PostgreSQL`.
- `core/.../match/FitScoringTest.kt`: mandatory gap lowers the tier; a related
  skill does not close a gap; `Spark` does not meet a mandatory `PySpark`; strong
  fit; empty posting is not scored; unknown strength is neutral; experience only
  compared when both sides are known; golden score order equals display order;
  section headings and cues set strength; experience and seniority parsing.
