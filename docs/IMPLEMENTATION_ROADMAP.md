# ApplyAllAI — Implementation Roadmap (Phase 0 output)

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Derived from `docs/REPOSITORY_AUDIT.md`. One phase at a time, each ending with a
report and a stop for approval.

## 1. Principles for all phases

- Keep the working parts: on-device 3-pass CV parser, SQLCipher Room persistence,
  local-first outbox, seed packs, public-feed fallback, existing screens and
  navigation.
- Do not add a paid job API as a requirement. Keep the current paid tier
  optional and off by default.
- Prefer one implementation of each rule. When a rule exists on both sides,
  make one side authoritative and derive the other (Phase 1 decides which).
- Every new classification must carry evidence and an "unknown" state.
- No claim of coverage, accuracy or performance without a test that produced it.

## 2. Phase map

| Phase | Audit items it must resolve | Main risk if skipped |
| --- | --- | --- |
| 1. Core contracts | P0-2, P0-3 (model part), P1-2 (contract part), P2-2, P2-3 | Two schemas keep drifting; later engines duplicate and disagree |
| 2. Eligibility / remote scope / sponsorship | P0-1, P0-2, P0-3, P2-9 | Users apply to jobs they cannot legally take; false sponsorship |
| 3. Skills and ranking | P1-2, P1-3, P2-1, P2-2 | Match percent is misleading; mandatory gaps are invisible |
| 4. CV parsing | P2-6, P2-8, P1-3 (evidence source) | Parsed facts without provenance; user cannot correct OCR |
| 5. Discovery | P1-1, P1-5, P1-7, P1-2 (order source) | Expired and misattributed jobs look verified |
| 6. Feedback and sync | P1-4, P2-7 (sync part) | Feedback silently never reaches the server |
| 7. Security and production | P1-6, P2-7, P2-11, P2-12 | Tokens and tenant data unsafe in a multi-user deployment |
| 8. Android UX | P1-5 (display), P1-2 (labels), P2-1, P2-8 | Users cannot tell verified from unknown |
| 9. Integration and release | Everything above | Regressions and unverified release claims |

## 3. Phase plans (summary; each phase has its own detailed plan when started)

### Phase 1 — Core architecture and data contracts
- Define canonical `Job`, `Employer`, `Location`, `WorkArrangement`,
  `Eligibility`, `Sponsorship`, `Skill`, `CvEvidence`, `MatchResult` models in
  `core` (Kotlin) and Pydantic (backend).
- Add fields the audit showed missing: sponsorship state + evidence, remote
  scope, salary currency, source/verification timestamps, data provenance.
- Decide the single ranking/eligibility authority. Proposal to evaluate:
  **backend computes facts and evidence; the client renders and may re-order
  only within a declared band**. If the team prefers local ranking, the backend
  must stop emitting a competing score. This decision belongs to Phase 1, not
  now.
- Migration plan: Room v7 → v8 (additive columns only, no destructive migration),
  Postgres additive columns, API versioning (`/api/v1` stays backward compatible).
- Contract tests: extend `backend/tests/test_openapi_android_contract.py` and
  add Kotlin codec tests for the new fields.
- Refuse any change that writes a positive eligibility value for unknown data.

### Phase 2 — Eligibility, remote scope, sponsorship
- Implement the three eligibility states and evidence lists in `core` and reuse
  them from `RadarRanker`; remove the defaulted boolean.
- Wire or delete `backend/app/services/search.py`: if kept, make it the backend
  authority and return its decision + evidence in the search payload.
- Model `WORLDWIDE / REGION / COUNTRY / UNCLEAR`; expand regions by explicit
  country sets in one shared data file (no assumption that EMEA includes every
  country).
- Parse sponsorship language with phrase + source URL + location + confidence +
  verified-at; support UK sponsor register as an optional verified source,
  clearly separating "licensed employer" from "this vacancy sponsors".
- Tests: the 7 acceptance scenarios listed for Phase 9 that concern eligibility.

### Phase 3 — Skills intelligence and ranking
- Build a taxonomy with exact / synonym / related / transferable links
  (SQL/PostgreSQL, Spark/PySpark, Airflow/orchestration, BigQuery…).
- Split mandatory vs preferred requirements; add experience and seniority.
- One deterministic score with tier mapping
  (`STRONG_FIT / GOOD_FIT / POSSIBLE_FIT / SKILL_GAP`) and explanations.
- Remove the "NN% Match" wording in favour of a tier plus reasons, or make the
  order equal the displayed score (whichever Phase 1 decides).
- Golden ranking tests: score order equals display order; mandatory gap lowers
  the tier; Spark does not claim PySpark as exact experience.

### Phase 4 — CV parsing and profile intelligence — complete

### Phase 5 — Global job discovery — complete
- Audited in `docs/CV_PARSING.md`. `LayoutCvExtractor` positional reading and
  the 3-pass repair are kept.
- `CvFileParser` now routes PDF/DOCX through `LayoutCvExtractor`, so there is
  one extractor. DOCX gains page breaks, real table rows, run sizes and bold
  flags. PDF stays page-by-page with the existing two-column rule.
- `StructuredCvProfile` carries per-field provenance (page, section, pass,
  explicit or inferred) and OCR pages plus low-confidence line count. Quick
  Review shows both; the 0.70 threshold is a display choice.
- German, French and Spanish section headings and date ranges (`bis`, `heute`)
  are recognised.
- Corpus: five anonymised files under `app/src/test/resources/cv`, generated by
  `tools/make_cv_fixtures.py` (two-page DOCX with a table, two-column PDF, English
  and German text, image-only scan). `CvCorpusTest` reads them.
- P2-6 resolved by removal: the unused `CvImportClient.import` upload path and
  its parser are gone. The backend route stays server-side but has no client
  caller, so the on-device privacy claim is true.
- Limits: DOCX pages depend on breaks or Word's hint; tables are flattened; OCR
  itself needs a device.

### Phase 5 — Global job discovery
- Registry of connectors with declared coverage, rate limits, health and last
  success, replacing implicit lists.
- Normalise employer, description, employment type, salary currency and source
  URL end-to-end (fixes P1-5).
- Deduplicate across sources; implement `dead_at`/expiry sweeps and surfaced
  verification dates (fixes P1-1).
- Enforce robots.txt `Disallow` before crawling; document the terms position of
  every board connector and keep paid sources optional.
- Connector failure must keep previous results and report health, never empty the
  feed silently.

### Phase 6 — Feedback, sync and reliability
- Fix the sticky 401 pause: clear the pause on sign-in and successful refresh;
  re-schedule pending work; cap retries; keep the outbox intact.
- Idempotency end-to-end: local `event_id` → server dedupe; verify repeated
  replays create no duplicates.
- Observable sync states (pending, paused-auth, conflict, retrying, done) in UI
  and logs without PII.
- Tests for network loss, expired token, 409, partial ack, process restart.

### Phase 7 — Security, privacy, production
- Move Android tokens to Keystore-backed encrypted storage (P1-6).
- Replace in-memory production state or document single-instance deployment
  (P2-7); verify RLS with the skipped integration tests against a real Postgres.
- Review upload limits, SSRF guard, CV storage, consent before any external
  processing, log redaction, secrets, backups and recovery.
- Add login throttling/lockout (P2-12) and move Google verification to offline
  JWKS validation if plus-and-play (P2-11).
- Run dependency and container scans; record results.

### Phase 8 — Android UX and product quality
- Radar: tier, eligibility, sponsorship, remote scope badges with evidence;
  filters for country/remote scope/type/seniority/date.
- CV Lab: parse status, evidence, corrections, OCR confidence.
- Deep Dive: original description, employer/source, match reasons, missing
  mandatory skills, eligibility and sponsorship evidence, tracking.
- Settings: residence, work authorisation, sponsorship need, preferred
  countries, remote preference, job types, salary currency, privacy controls.
- Material 3 consistency, accessibility, loading/error/empty states, screenshots.

### Phase 9 — Integration and release validation — complete
- Regression suites run: backend 230 passed (2 skipped), core and Android tests
  green, lint and debug build green.
- `docs/TESTING_REPORT.md` produced with checklist, limitations, deployment and
  rollback steps.
- No production deployment performed.

## 4. Cross-phase dependencies

- Phase 1 must land before Phase 2/3/5, because they all consume the canonical
  models.
- Phase 2 and 3 both change `RadarRanker`; sequence them so ranking is touched
  once per phase and tests are updated with each change.
- Phase 4's provenance fields are consumed by Phase 3 (CV evidence) and Phase 8
  (display). Do not add them twice.
- Phase 6 depends on the sync contract; if Phase 1 changes the outbox payload,
  Phase 6 must test the new shape.
- Phase 7's Postgres RLS verification needs a real database; plan for a
  `DATABASE_URL` in the project secrets before that phase.

## 5. Explicit non-goals for this roadmap

- No rebuild of the UI or the parser from scratch.
- No mandatory paid job API or aggregator.
- No claims of worldwide coverage.
- No "AI probability of being hired" metric.
- No feature additions beyond the listed phases without approval.

## 6. Phase status

### Phase 0 — complete

Audit and roadmap written, baseline builds and tests run, no source code
changed.

### Phase 1 — complete

- Canonical vocabulary and value types in `core/.../contracts/JobContracts.kt`
  and `backend/app/contracts.py`, compared by a contract test.
- Contract fields added to the search payload, the Android `Listing` model and
  the Room cache: sponsorship, remote scope, eligibility, salary currency,
  provenance timestamps.
- Room v7 -> v8 additive migration with a migration test.
- Authority decision recorded in `docs/CORE_DATA_CONTRACTS.md`: backend owns
  facts, Android owns display order and the displayed match value.
- No eligibility, sponsorship or ranking logic changed. Phase 2 starts from
  this contract.

### Phase 2 — complete

- `services/search.py:evaluate_eligibility` is wired into `/api/v1/jobs/search`
  and returns the three states plus blockers and evidence. The policy comes
  from optional request facts (`needs_sponsorship`, `residence_country`,
  `work_authorisations`).
- `services/sponsorship.py` reads sponsorship statements with phrase, place,
  URL, confidence and observation time. A contradicted posting is `UNKNOWN`.
- `services/sponsor_register.py` adds the optional UK register as an employer
  fact (`sponsor_licence`), never as a vacancy promise.
- `services/remote_scope.py` and `services/regions.txt` model
  `WORLDWIDE/REGION/COUNTRY/UNCLEAR` with explicit region country sets. The
  country filter keeps worldwide-remote rows and applies the precise rule in
  `ranking.rank_search_results`.
- Android: the defaulted `visaSponsorship` boolean no longer reaches `Listing`.
  Room v8 → v9 is additive and keeps the old column, so no cached row is put
  at risk for a column nothing reads. `RadarRanker` reads the backend decision,
  the blocked badge shows the backend reason codes instead of a fixed work
  authorisation message, and the client parses sponsorship, licence, scope and
  blockers.
- P2-9 (stale/closed trust states on the device) is **not** resolved; it needs
  the discovery expiry sweep in Phase 5. Provenance timestamps and evidence are
  carried now.

### Phase 3 — complete, awaiting approval

- `core/match/SkillTaxonomy.kt`: exact, synonym, related and transferable links
  with fixed weights. Only exact and synonym links meet a mandatory requirement.
  `Spark` links to `PySpark` as transferable, never as exact (P1-3).
- `core/match/FitScoring.kt`: `RequirementExtractor` splits mandatory from
  preferred requirements by cue and section heading and reads experience and
  seniority. `FitScorer` produces one deterministic score, one tier
  (`STRONG_FIT / GOOD_FIT / POSSIBLE_FIT / SKILL_GAP`) and explanations. A
  mandatory gap or a missed stated experience lowers the tier.
- `RadarRanker` uses that score as both the displayed value and the order key
  through `FitRanking`, so the order cannot disagree with the number (P1-2).
  The RRF order and the "NN% Match" wording are gone; cards show the tier and
  the deep dive shows the score, the tier and the reasons.
- `HIGH_MATCH` now means `STRONG_FIT`.
- Tests: `SkillTaxonomyTest` and `FitScoringTest`, including a golden order test,
  a mandatory-gap tier test and a `Spark`/`PySpark` test.
- Limitation: requirement extraction runs on the device because the posting text
  is there and the client owns the score. The backend `match_score` stays
  advisory and unread. See `docs/SKILLS_AND_RANKING.md`.
- The deep dive gap list reads `FitResult` (`matchedSkills`, `partialSkills`,
  `gapSkills`) and `FitNarrative`, so the app has one matcher. `SkillGapAnalyzer`
  and `JobSkillExtractor` were removed. Phase 8 still owns the richer CV
  evidence display.

### Phase 4 — complete

CV parsing improvements, provenance, OCR warning, dead upload path removed.

### Phase 5 — complete

Connector registry, normalised fields, robots.txt enforcement, dead_at/expiry
sweeps, connector health.

### Phase 6 — complete

Sticky 401 pause cleared on sign-in and refresh; retries capped; outbox kept.
Idempotent replay dedupes acked ids; observable sync states added.

### Phase 7 — complete

Login throttling/lockout added (5 failures / 15 min) in AuthStore and
PostgresAuthStore, surfaced as HTTP 429. Google verification prefers offline
JWKS (RS256) with tokeninfo fallback. Android tokens moved to Keystore-backed
encrypted storage (AuthTokenCrypto) with legacy plaintext migration. Production
deployment notes, RLS verification instructions and scan results recorded in
`docs/PRODUCTION_DEPLOYMENT.md`.

### Phase 8 — complete

Badges for tier, eligibility, sponsorship, licence and remote scope added to feed
 cards and the deep dive, with eligibility evidence and blockers shown. CV Lab
surfaces OCR confidence and parse evidence. Settings gains a job-preferences
section (residence, work authorisation, sponsorship need, remote preference, job
types, salary currency) wired to the profile and persona. Material 3 badge
styling uses existing theme tokens; screenshot and contrast tests still pass.

### Phase 9 — complete

Regression suites run and recorded in `docs/TESTING_REPORT.md`. No production
deployment performed.

### Strategic phases 3–6 — complete

The strategic baseline (`docs/STRATEGIC_IMPLEMENTATION_BASELINE.md`) defines a
second set of phases after privacy and eligibility. They are done and recorded
in `docs/STRATEGIC_PHASES_3_6_REPORT.md`:

- Phase 3 — Fact-Diff 2.0: 18 claim categories, four claim statuses, evidence
  ids, seniority and leadership semantic checks, and export protection.
- Phase 4 — ATS preflight: `CRITICAL` severity, evidence-based findings,
  extracted-PDF content check and Fact-Diff recheck before export.
- Phase 5 — Evidence-first UI: CV audit findings first, diagnostic score
  de-emphasised, fit stated as separate from eligibility.
- Phase 6 — Regression and audit: tests and CI result recorded in the report.
