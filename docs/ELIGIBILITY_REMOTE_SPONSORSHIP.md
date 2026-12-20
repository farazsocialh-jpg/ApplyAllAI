# ApplyAllAI — Eligibility, Remote Scope and Sponsorship (Phase 2)

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

Status: Phase 2 deliverable.
Depends on: `docs/CORE_DATA_CONTRACTS.md` (vocabulary and fields),
`docs/REPOSITORY_AUDIT.md` (P0-1, P0-2, P0-3, P2-9),
`docs/IMPLEMENTATION_ROADMAP.md`.

This document says what the code now decides, where it decides it, and which
evidence it records. It does not claim accuracy beyond the tests listed in
section 8.

---

## 1. Who decides

| Fact | Authority | Client behaviour |
| --- | --- | --- |
| Eligibility state, blockers, evidence | Ingestion `scripts/remote_eligibility.py` | Reads `eligibility`; only `NOT_ELIGIBLE` marks the card blocked |
| Sponsorship state and evidence | Ingestion `scripts/remote_eligibility.py` | Reads `sponsorship`; there is no default `true` |
| Employer sponsor licence | Optional register read at ingestion | Reads `sponsor_licence`; never shown as a vacancy promise |
| Remote scope and covered countries | Ingestion `scripts/geo_eligibility.py` | Reads `remote_scope` and `remote_countries`; never expands a label |

`RadarRanker` no longer derives a work-authorisation gate. It passes
`listing.eligibility != NOT_ELIGIBLE` and `listing.eligibilityBlockers` to
`HardGates`, so an `UNCLEAR` job stays visible and a `NOT_ELIGIBLE` job is
marked blocked, not hidden. The blocked badge names the reason code
(for example `Blocked: No visa sponsorship`); it only falls back to
`Eligibility rule not met` when a cached row carries no code.

## 2. Eligibility states

Three states, from the Phase 1 contract:

| State | Meaning | Requires |
| --- | --- | --- |
| `ELIGIBLE` | Every fact the decision needs is known and none blocks the user | no blocker, no unknown |
| `UNCLEAR` | A fact the decision needs is missing | at least one unknown |
| `NOT_ELIGIBLE` | At least one rule excludes the user | at least one blocker |

Rules, in order:

1. **Existing authorisation.** The posting demands an existing right to work
   and the candidate needs sponsorship, and the vacancy does not state
   sponsorship → `NOT_ELIGIBLE` (`existing_work_authorisation_required`).
2. **No sponsorship.** The candidate needs sponsorship and the vacancy states
   it provides none → `NOT_ELIGIBLE` (`sponsorship_not_provided`).
3. **Location and remote reach.**
   - remote, `WORLDWIDE`: every country is covered;
   - remote, `REGION`/`COUNTRY`: only the listed countries are covered;
   - remote, `UNCLEAR`: `UNCLEAR` (`remote_scope_unknown`);
   - onsite with a known country: the country is the reach;
   - onsite with no country: `UNCLEAR` (`job_country_unknown`).
   A candidate may work in a covered country when their residence or a stated
   work authorisation is in the set, or when the vacancy states sponsorship.
   Otherwise the decision is `NOT_ELIGIBLE` (`location_not_authorised` or
   `remote_scope_excludes_residence`). When the candidate stated no residence
   and no authorisation, the decision stays `UNCLEAR`
   (`work_authorisation_unknown`) instead of rejecting the job.
4. **Legacy constraints** keep their behaviour: location names, remote
   acceptance, seniority window, salary floor, hard exclusions, languages.

Every blocker and unknown adds an evidence object with a source, a quote where
the source is text, the place it was found, the source URL, the observation
time and the method (`SOURCE`, `DERIVED` or `UNKNOWN`).

## 3. Request facts

`POST /api/v1/jobs/search` accepts three optional fields:

| Field | Type | Default | Meaning |
| --- | --- | --- | --- |
| `needs_sponsorship` | boolean | `false` | The candidate needs a new work permit |
| `residence_country` | ISO 3166-1 alpha-2 | `null` | Where the candidate lives now |
| `work_authorisations` | list of ISO codes | `[]` | Countries the candidate may already work in |

The policy is built only when at least one of them is stated. Without them the
stored eligibility value is returned unchanged, so an anonymous browse never
invents a decision. All three are part of the search cache key.

## 4. Remote scope

`services/remote_scope.py` reads the posting's location text first, then the
first 4,000 characters of the description.

* A region label (`EU`, `EMEA`, `APAC`, `LATAM`, `Europe`, `EEA`,
  `NORTH_AMERICA`, `MIDDLE_EAST`, `AFRICA`) gives `REGION`, the canonical label
  and the expanded country set.
* A worldwide phrase (`worldwide`, `work from anywhere`, `remote anywhere`, …)
  gives `WORLDWIDE` with no country list.
* A single country name or code gives `COUNTRY` with one code.
* A remote posting that names no reach stays `UNCLEAR` with no countries.
* A worldwide or regional claim that is qualified (`except`, `excluding`,
  `outside of`, …) stays `UNCLEAR`. The parser does not try to subtract sets.

Region sets come from `scripts/geo_eligibility.py`. That module is the only
region data. A country is in a region only when it lists it, and a region may
include an earlier region with `@NAME`. The Android client never expands a
label, so the two sides cannot disagree.

Country filters no longer drop worldwide-remote rows. The index prefilter keeps
remote rows with no country, and `ranking.rank_search_results` applies the
precise rule: `WORLDWIDE` covers every country, a region or country list covers
only its members, and an unknown reach is kept only when no country filter is
active.

## 5. Sponsorship

`services/sponsorship.py` reads the title and description:

* a negative phrase (`no visa sponsorship`, `unable to sponsor`,
  `sponsorship is not available`, …) gives `NOT_PROVIDED`;
* a positive phrase (`visa sponsorship available`, `we sponsor`,
  `skilled worker sponsorship`, …) gives `PROVIDED`;
* both kinds of phrase give `UNKNOWN` with both pieces of evidence;
* no phrase gives `UNKNOWN` with no evidence.

The parser also records whether the posting demands an existing right to work.
That flag is separate from the sponsorship state and feeds eligibility rule 1.

A stored decision is trusted only when it arrives with evidence. A bare
`PROVIDED` string with no evidence is downgraded to `UNKNOWN`.

## 6. UK sponsor register (optional)

`services/sponsor_register.py` loads the Home Office register when
`UK_SPONSOR_REGISTER_PATH` points to it (CSV with the organisation name in the
first column, or one name per line). Names are compared after lowercasing,
removing punctuation and dropping legal suffixes.

A hit sets `sponsor_licence: LICENSED` and adds register evidence. It never sets
`sponsorship: PROVIDED`: a licence is an employer fact, not a statement about
this vacancy. Without a loaded file every employer is `UNKNOWN`.

Limitation: the register is a snapshot, not a live check, and name matching is
normalised exact matching. A near-match is `NOT_LISTED`, which means "absent
from this snapshot", not "cannot sponsor".

## 7. Android storage

Room goes from v8 to v9:

* `visaSponsorship` is removed. The column was never evidence and defaulted to
  `true`; the field is gone from `Listing` as well.
* `sponsorLicence` and `eligibilityBlockersCsv` are added.
* Because SQLite below 3.35 has no `DROP COLUMN`, v8 → v9 rebuilds
  `listing_cache` and copies every row. No row is lost.
* `milestone 9.json` is exported; `ListingCacheMigration89Test` runs the
  migration on a real v8 table and checks every surviving value.

## 8. Verification

| Check | Command |
| --- | --- |
| Python syntax | `python3 -m py_compile scripts/*.py` |
| Core + app tests, build, lint | `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` |

## 9. Not done in Phase 2

- P2-9 (stale and closed trust states on the device) still needs the discovery
  expiry sweep in Phase 5. The provenance timestamps are carried and shown
  through evidence, but `TrustEngine` still receives the hard-coded activity in
  `DiscoveryClient.parseListing`.
- Live board scans (`DiscoveryClient.parseListing`) still drop the new fields;
  Phase 5 normalises connectors.
- No register file is shipped, so `sponsor_licence` is `UNKNOWN` in production
  until one is configured.
- The eligibility decision is not stored back into the job index; it is
  computed per request.
