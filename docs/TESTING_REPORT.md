# ApplyAllAI — Testing Report and Release Notes (Phase 9)

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

## 1. Scope

Phase 9 runs the regression suites and records release readiness. It does not
deploy production. The 16 user-brief scenarios are covered by the automated
suites listed below; the eligibility subset is `test_phase2_eligibility.py`
(20 tests). Items that could not be run in this environment are listed in
section 6.

## 2. Test results

| Suite | Command | Result |
| --- | --- | --- |
| Backend full suite | `.venv/bin/pytest backend/ -o addopts="" -q` | 230 passed, 2 skipped |
| Core unit tests | `./gradlew :core:test` | BUILD SUCCESSFUL |
| Android unit tests | `./gradlew :app:testDebugUnitTest` | BUILD SUCCESSFUL (66 tests) |
| Android lint | `./gradlew :app:lintDebug` | BUILD SUCCESSFUL |
| Android debug build | `./gradlew :app:assembleDebug` | BUILD SUCCESSFUL |
| Android compile | `./gradlew :app:compileDebugKotlin` | BUILD SUCCESSFUL |

Skipped tests: `test_postgres_rls_isolation.py` and `test_db_rls.py` (need
`DATABASE_URL`).

## 3. Scenarios covered by automated tests

- Eligibility, remote scope and sponsorship: 20 tests in
  `backend/tests/test_phase2_eligibility.py`.
- Core data contract vocabulary: `backend/tests/test_core_data_contracts.py`
  (10 tests) and `test_openapi_android_contract.py` (3 tests).
- Discovery and trust: `test_multi_engine_search.py`, `test_discovery_trust.py`,
  `test_ingest_jobs.py`, `test_hf_memory_guard.py`.
- Skills and ranking: `core` match tests plus `test_ranking_relevance.py`.
- CV parsing: `test_cv_parser.py`, `test_cv_parser_contacts.py`.
- Feedback and sync: `test_auth_and_outbox.py`, `test_v24_gap_closure.py`.
- Security: `test_api_security.py`, `test_auth_and_outbox.py`.

## 4. Release checklist

- [x] Backend pytest green (230 passed, 2 skipped).
- [x] Core and Android unit tests green.
- [x] Android lint green.
- [x] Android debug APK builds.
- [x] Single-worker deployment documented.
- [x] Secrets list documented (`JWT_SECRET`, `DATABASE_URL`, `API_AUTH_TOKEN`,
  `GOOGLE_CLIENT_ID`, `UK_SPONSOR_REGISTER_PATH`).
- [ ] Postgres RLS integration tests against a real database.
- [ ] Container image scan (Trivy/Syft) — not run.
- [ ] Release R8 build (minification) — not run.
- [ ] Instrumented/UI tests on a device — not run.
- [ ] Screenshots and accessibility review — not done.

## 5. Deployment steps

1. Set environment variables in the host: `APP_ENV=production`, `JWT_SECRET`,
   `DATABASE_URL`, optional `API_AUTH_TOKEN`, `GOOGLE_CLIENT_ID`,
   `UK_SPONSOR_REGISTER_PATH`.
2. Run database migrations (Postgres) and verify RLS policies.
3. Start the backend with a single worker:
   `uvicorn backend.app.main:app --workers 1`.
4. Build the Android release APK/AAB with the production API base URL.
5. Smoke-test login, feed search, job deep dive and CV Lab.

## 6. Rollback steps

1. Stop the new backend process.
2. Restore the previous backend image or checkout.
3. Restart with the previous `DATABASE_URL` (data is backward compatible:
   additive columns only).
4. Reinstall the previous Android APK if needed; Keystore-bound tokens from the
   new build will not carry over, so users sign in again.

## 7. Known limitations

- Postgres RLS tests need a reachable `DATABASE_URL`; not run here.
- No emulator or device: instrumented and UI tests, release R8 build, real ML
  Kit OCR, PDF/DOCX rendering and visual checks not run.
- Room migrations tested only under Robolectric with framework SQLite, not
  SQLCipher on device.
- No UK sponsor register configured, so `sponsor_licence` stays `UNKNOWN`.
- In-memory state (rate limiter, idempotency, profile ETag, login throttle) is
  per process when `REDIS_URL` is unset; single worker required in that case.
- CV parsing limits: DOCX pages depend on breaks; tables are flattened; OCR
  needs a device.
- Preferred countries field not modelled in job preferences.
- Feed filters for remote scope, seniority and date are applied on the client
  over fetched listings; they are not pushed to the backend.

## 8. Phase 10 hardening run (2026-12-15)

| Suite | Command | Result |
| --- | --- | --- |
| Backend suite (no live PostgreSQL) | `.venv/bin/python -m pytest backend --ignore=backend/tests/test_postgres_rls_isolation.py --ignore=backend/tests/test_job_index_postgres.py --ignore=backend/tests/test_db_rls.py -q -o addopts=""` | 239 passed, 1 skipped |
| New discovery + multi-worker tests | `.venv/bin/python -m pytest backend/tests/test_global_discovery_regression.py backend/tests/test_production_multiworker.py -q` | 11 passed |
| Android unit tests, lint, release build | `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:bundleRelease` | Not run here (no Android SDK or device in this environment) |

Changes covered by this run: fail-closed token crypto with in-place migration,
session wipe on sign-out, NER entity deduplication and non-destructive merge,
`CvDomainConsensus` wiring, unconditional expired-job filtering, HF country →
region → GLOBAL_REMOTE fallback, Redis-backed idempotency, Redis-backed login
throttle, ONNX ProGuard keep rules and Play ABI splits. The Android tests in
`AuthTokenCryptoTest.kt` and `GoldStandardCvMetricsTest.kt` still need a local
Gradle run.

## 9. Commit

Phase 9 closes the roadmap. Commit locally; do not push or deploy without
approval.
## 10. CV parsing refactor verification (2026-12-15)

Commands run:

```bash
export JAVA_HOME=/tmp/tools/jdk17
export ANDROID_HOME=/tmp/tools/android-sdk
export ANDROID_SDK_ROOT=/tmp/tools/android-sdk
export PATH=$JAVA_HOME/bin:$PATH
./gradlew :core:test :app:testDebugUnitTest --console=plain
./gradlew :app:compileDebugKotlin --console=plain
```

Results:

- `:core:test`: passed.
- `:app:testDebugUnitTest`: passed on the final two full runs. One earlier
  full run failed `DeleteEverythingTest` at `AuthTokenCrypto.keyProvider.getKey()`,
  but the same test passed alone and the full suite passed on rerun.
- `:app:compileDebugKotlin`: passed.
- `CvBenchmarkTest`: 14 cases, all measured metrics at 100.00% on the fixed
  synthetic corpus. See `docs/CV_PARSING_BENCHMARK.md`.
- `CvSequentialPipelineTest`: passed, including the degraded NER case.
- `CodecRoundTripTest`: passed after persisting the new CV fields.

Scope of the refactor:

- Deep mode removed from UI, enums, config, backend contracts, docs and tests.
- One sequential pipeline: Fast -> NER -> reconciliation -> verified profile.
- Cross-profession domain taxonomy and 14-case CV benchmark added.
- Field states, evidence, conflicts, degraded stages, stage timings persisted.
- Job matching uses evidence-backed skills and the reconciled career domain.

No production deployment was performed.
