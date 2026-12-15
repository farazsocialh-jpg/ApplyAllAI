# Production deployment notes (Phase 7)

## In-memory state (P2-7)

When `REDIS_URL` is set, these are shared across workers:

- `rate_limiter` (`main.py`) — one fixed window per caller, so the 30 req/min
  limit is global.
- `idempotency_store` (`main.py`) — `RedisIdempotencyStore`, so a replay hits
  any worker.
- `LoginThrottle` (`auth_store.login_throttle`) — failure counts and locks are
  shared by every worker.
- `_CURRENT_PROFILE_ETAG` and `_DELETION_STATUS` — `SharedKeyValue` on Redis.

When `REDIS_URL` is unset, or Redis fails, each store falls back to process
memory and marks itself degraded (`backend == "memory"`, `degraded == True`
where exposed). That fallback is correct only for one worker: multi-worker
protection (shared idempotency, rate limit and login lockout) is **not** claimed
while shared storage is unavailable. Deploy as a **single uvicorn worker**
(`--workers 1`) in that case, or alert on degraded Redis state. CI provisions
real Redis and Postgres services and runs the integration tests with
`REQUIRE_REDIS=1` and `REQUIRE_POSTGRES=1` so missing shared storage fails.
The `AuthStore`/`TenantStore` factories select the Postgres-backed
implementations when `DATABASE_URL` is set, so user accounts, revoked tokens,
feeds and outbox rows survive restarts.

## Secrets and configuration

- `JWT_SECRET` is mandatory when `APP_ENV=production` (auth.py raises otherwise).
- `DATABASE_URL` selects Postgres stores; unset → in-memory (dev only).
- `API_AUTH_TOKEN` optional service token; when set, anonymous dev fallback is
  disabled.
- `GOOGLE_CLIENT_ID` pins the Google ID token audience (JWKS + tokeninfo).
- Never commit `.env`; secrets are injected via the host environment.

## Login throttling (P2-12)

`/api/v1/auth/login` is limited to 5 failed attempts per normalised e-mail
within 15 minutes, then locked for 15 minutes (HTTP 429 with `Retry-After`).
Counts are shared through Redis when `REDIS_URL` is set; otherwise per process.

## Google verification (P2-11)

`verify_google_id_token` prefers offline JWKS (RS256) validation via PyJWT and
falls back to the tokeninfo endpoint. `GOOGLE_CLIENT_ID` pins the audience.

## Uploads, SSRF and CV storage

- Uploads capped at 10 MiB and validated by extension, MIME and magic bytes
  (`validate_upload`); documents are sanitised (`sanitize_document`).
- Outbound URLs pass `assert_public_url` (blocks private/reserved ranges and
  metadata hosts) before any fetch; `guard_source_url` allow-lists connector
  hosts.
- CV files are parsed on the device; the backend `/api/v1/profiles/import`
  route exists but has no Android caller. Consent is implicit in the user
  starting an explicit export/tailoring action.

## Log redaction

`safe_log_fields` allow-lists only non-PII keys and drops values that look like
free text or contain `@`/newlines. CV text, names, e-mails, phones and
filenames are never logged.

## Tokens on Android (P1-6)

Access/refresh tokens are encrypted with a non-exportable AES-256 key in the
Android Keystore (`AuthTokenCrypto`) before being written to SharedPreferences.
A legacy plaintext value is migrated in place on first read. Migration is
fail-closed: if the Keystore key is missing, encryption fails, or stored
ciphertext is corrupted, `readAndMigrate()` deletes the unsafe stored value
and returns an empty token so the app requires reauthentication. Sign-out and
"Delete everything" remove the access token, refresh token and Keystore key.

## Backups and recovery

- `allowBackup=false` in the manifest; tokens are Keystore-bound and will not
  restore on a new device.
- SQLCipher passphrase is Keystore-bound (`DbKeyStore`); a Keystore
  invalidation makes the database unreadable rather than silently re-keying.
- Postgres is the system of record for accounts/feeds/outbox; back it up with
  standard `pg_dump`. RLS policies are defined in `RLS_SCHEMA_SQL`.

## RLS verification (P2-7)

`test_postgres_rls_isolation.py` and `test_db_rls.py` run when `DATABASE_URL`
points at a reachable Postgres; the CI backend job provisions
`pgvector/pgvector:pg16` and sets `REQUIRE_POSTGRES=1` so these tests fail
instead of skipping when the database is missing. The suite covers two
tenants, cross-tenant reads/updates/deletes, application records, forced RLS
policies, persistence across store instances and a real `pg_dump`/`pg_restore`
backup round-trip.

## Dependency and container scans

- Backend: `pip check` reported no broken requirements; `pip list --outdated`
  reported no outdated packages in the pinned venv.
- Android/Gradle: no automated CVE scan tooling is present in CI (Trivy/Syft
  steps exist only for the backend image). Record a follow-up to add a scan
  step before release. No container image was built in this environment.