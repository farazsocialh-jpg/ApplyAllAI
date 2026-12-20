# ApplyAllAI — Core Data Contracts (Phase 1)

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Status: Phase 1 deliverable.
Depends on: `docs/REPOSITORY_AUDIT.md` (P0-2, P0-3 model part, P1-2 contract
part, P2-2, P2-3), `docs/IMPLEMENTATION_ROADMAP.md`.
This document defines the vocabulary both sides use. It does not change
behaviour yet; it adds fields, defaults and tests.

---

## 1. Decision: one authority per concern

The audit found two rankers and two eligibility implementations. Phase 1
settles that with one rule per concern.

| Concern | Authority | Other side |
| --- | --- | --- |
| Eligibility decision and its evidence | **Ingestion** (`scripts/remote_eligibility.py`) | Android renders the state and blockers; it never recomputes the decision |
| Sponsorship state and evidence | **Ingestion** (`scripts/fetch_sources.py`) | Android renders state + evidence; no default `true` |
| Remote scope and covered countries | **Ingestion** (`scripts/geo_eligibility.py`) | Android filters using the declared scope and countries |
| Salary currency | **Source, normalised at ingestion** | Android shows the currency; it never compares different currencies |
| Trust signals | **Ingestion** (`scripts/fetch_sources.py`) | Android evaluates the draft into a visibility state |
| Display order and displayed match value | **Android** (`RadarRanker` is the single ranker) | No server score exists |

Consequences:

- There is one ranker, on the device. No server `match_score` is produced or
  read.
- Android does not classify facts. It renders the eligibility, sponsorship and
  remote-scope values written at ingestion, and maps unknown values to the
  neutral state.

Rationale: ingestion sees the full catalog, the source text and the cross-source
dedupe, so it records the facts once. The device sees one page and the user's
profile, so it is the right place to score suitability.

## 2. Vocabulary (wire values are stable)

The values live in
`core/src/main/kotlin/com/jobradar/core/contracts/JobContracts.kt`. The Python
copy and its contract test were removed with the backend.

| Enum | Wire values | Neutral value |
| --- | --- | --- |
| `EligibilityState` | `ELIGIBLE`, `UNCLEAR`, `NOT_ELIGIBLE` | `UNCLEAR` |
| `SponsorshipState` | `PROVIDED`, `NOT_PROVIDED`, `UNKNOWN` | `UNKNOWN` |
| `SponsorLicence` (Phase 2) | `LICENSED`, `NOT_LISTED`, `UNKNOWN` | `UNKNOWN` |
| `RemoteScope` | `WORLDWIDE`, `REGION`, `COUNTRY`, `UNCLEAR` | `UNCLEAR` |
| `WorkArrangement` | `remote`, `hybrid`, `onsite`, `unknown` | `unknown` |
| `EmploymentTypeCanonical` | `full-time`, `part-time`, `contract`, `fractional`, `internship`, `unknown` | `unknown` |
| `FactSource` | `SOURCE`, `USER_CONFIRMED`, `DERIVED`, `UNKNOWN` | `UNKNOWN` |
| `RequirementStrength` | `MANDATORY`, `PREFERRED`, `UNKNOWN` | `UNKNOWN` |

Wire parsing is case-insensitive in both implementations. Any value that is not
in the list maps to the neutral value. It never maps to a positive one.

Employment type keeps the hyphenated form because the backend index already
stores `full-time`; the Android `Listing.employmentType` display string
(`Full-Time`) stays a presentation concern and is not a contract value.

## 3. Value types

| Type | Fields | Invariant |
| --- | --- | --- |
| `FieldEvidence` | `source`, `source_url`, `observed_at`, `confidence` 0..1, `method`, `quote` (Phase 2), `location` (Phase 2) | `source` is required |
| `SalaryRange` | `min`, `max`, `currency` (ISO 4217) | `min <= max`; a band without a currency is not comparable |
| `Sponsorship` | `state`, `evidence[]` | A stated state needs at least one evidence item |
| `RemoteEligibility` | `scope`, `countries[]` (ISO 3166-1 alpha-2), `region`, `evidence[]` | `COUNTRY` scope needs at least one country |
| `Eligibility` | `state`, `blockers[]`, `evidence[]` | `NOT_ELIGIBLE` needs at least one blocker |
| `Provenance` (Kotlin) | `first_seen_at`, `last_verified_at`, `source_label` | A null `last_verified_at` means "never checked", not "fresh" |

These rules are enforced in constructors/models, so a caller cannot create an
unexplained rejection or a stated sponsorship with no evidence.

## 4. API contract on `/api/v1/jobs/search`

The `/api/v1/jobs/search` HTTP endpoint was removed with the backend. The keys
below are now the Hugging Face Parquet and `DiscoveryClient` field vocabulary:

| Key | Type | Default |
| --- | --- | --- |
| `sponsorship` | enum | `UNKNOWN` |
| `sponsorship_evidence` | array of evidence objects | `[]` |
| `sponsor_licence` | enum (`LICENSED`/`NOT_LISTED`/`UNKNOWN`) | `UNKNOWN` |
| `sponsor_licence_evidence` | array of evidence objects | `[]` |
| `remote_scope` | enum | `UNCLEAR` |
| `remote_countries` | array of ISO country codes (uppercased) | `[]` |
| `remote_region` | region label or null (Phase 2) | `null` |
| `remote_scope_evidence` | array of evidence objects (Phase 2) | `[]` |
| `requires_existing_work_authorisation` | boolean (Phase 2) | absent |
| `eligibility` | enum | `UNCLEAR` |
| `eligibility_evidence` | array of evidence objects | `[]` |
| `eligibility_blockers` | array of reason codes (Phase 2) | `[]` |
| `eligibility_gates` | array of failed gate names (Phase 2) | `[]` |
| `salary_currency` | ISO 4217 or null | `null` |
| `first_seen_at` | ISO-8601 or null | `null` |
| `last_verified_at` | ISO-8601 or null | `null` |
| `match_score_advisory` | boolean | `true` |

Versioning rules for this phase and later:

- Additive fields only inside `/api/v1`. No key is renamed or removed.
- New enum members may be added without a version bump only if clients map
  unknown values to the neutral value (they do).
- A behaviour change to an existing key needs `/api/v2` or an explicit
  deprecation window.

The Kotlin `Listing` fields are the only definition. The Python validator and
its payload contract test were removed with the backend.

## 5. Android model and Room

`Listing` gains these fields, all with neutral defaults:

| Field | Type | Default |
| --- | --- | --- |
| `salaryCurrency` | `String?` | `null` |
| `sponsorship` | `SponsorshipState` | `UNKNOWN` |
| `remoteScope` | `RemoteScope` | `UNCLEAR` |
| `remoteCountries` | `List<String>` | `[]` |
| `eligibility` | `EligibilityState` | `UNCLEAR` |
| `eligibilityEvidence` | `List<String>` | `[]` |
| `firstSeenAt` | `String?` | `null` |
| `lastVerifiedAt` | `String?` | `null` |

`Persona` gains `salaryCurrency: String? = null` (P2-2 model part), persisted in
`ProfileCodec` as `salary_currency`.

Phase 2 removed `visaSponsorship` from `Listing`. The boolean was never evidence
and defaulted to `true`. The old cache column stays in the table but the entity
never reads it and always writes `false`; `sponsorshipState` is the only source
of truth. `Listing` carries `sponsorLicence` and `eligibilityBlockers` now.

`ListingCacheEntity` stores the same fields. The eligibility evidence and
blocker lists are joined with U+001F (unit separator) so commas inside a reason
are safe; remote countries are comma-joined ISO codes.

### Room v7 → v8

- Additive only: eight `ALTER TABLE listing_cache ADD COLUMN` statements.
- New `NOT NULL` columns carry SQL defaults (`'UNKNOWN'`, `'UNCLEAR'`, `''`) so
  existing rows stay valid.
- No table is rebuilt and no row is deleted. Old rows read back as neutral
  states, not as verified facts.
- Schema export writes `app/schemas/com.jobradar.app.data.RadarDatabase/8.json`.
- Test: `ListingCacheMigrationTest` builds a real v7 table, runs the migration
  and asserts an old row survives with neutral defaults.

### Room v8 → v9 (Phase 2)

- Additive only: two `ALTER TABLE listing_cache ADD COLUMN` statements
  (`sponsorLicence`, `eligibilityBlockersCsv`).
- The legacy `visaSponsorship` column is **kept**. Nothing reads it and the
  entity always writes `false`, but rebuilding the table would risk the user's
  cached rows for a column no code needs. Room still validates it, so the
  entity declares it as a storage-only field.
- No table is copied, dropped or renamed, and no row is deleted.
- Schema export writes `app/schemas/com.jobradar.app.data.RadarDatabase/9.json`.
- Test: `ListingCacheMigration89Test` runs the migration on a real v8 table,
  checks every cached value survives, the new columns exist with their
  defaults, the legacy column keeps its stored value and no rebuild table is
  left behind.

### Skills and fit score (Phase 3)

`Listing` carries no score field. The match value is derived on the device by
`core/match/FitScoring.kt` and is both displayed and used for the feed order, so
no server score exists. Requirements, strength, the
score, the tiers and the explanations are documented in
`docs/SKILLS_AND_RANKING.md`.

### Discovery parsing

`DiscoveryClient.parseSearchListing` now reads the contract keys. A missing or
unrecognised value becomes the neutral state. `parseListing` (live board scan)
is unchanged in Phase 1; Phase 5 fixes its data loss (P1-5).

Phase 2 behaviour is described in `docs/ELIGIBILITY_REMOTE_SPONSORSHIP.md`:
the eligibility rules, the region data file, the sponsorship parser and the
optional sponsor register.

## 6. What Phase 1 did not do

- It does not compute eligibility, sponsorship or remote scope anywhere.
- It does not change ranking, gates or the displayed percent.
- It does not change the outbox payload (Phase 6 tests its shape).
- It does not touch the CV parser or provenance per field (Phase 4).
- It does not deploy, migrate production data, or claim review coverage.

## 7. Verification for Phase 1

| Check | Command |
| --- | --- |
| Core contract tests | `./gradlew :core:test` |
| App cache + migration tests | `./gradlew :app:testDebugUnitTest` |
| Build + lint | `./gradlew :app:assembleDebug :app:lintDebug` |

Results are reported at the end of the phase, not asserted here.
