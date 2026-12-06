from __future__ import annotations

import json
import threading
import time
import uuid
from typing import Any

#: Tenant predicate shared by every row-level-security policy.  ``NULLIF`` keeps
#: policies permissive-but-empty when the GUC is unset, so a connection without
#: ``app.current_user_id`` sees no tenant rows instead of erroring on the cast.
_RLS_PREDICATE = (
    "user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid"
)

RLS_SCHEMA_SQL = f"""
-- Extensions -------------------------------------------------------------
CREATE EXTENSION IF NOT EXISTS vector;

-- Roles ------------------------------------------------------------------
-- app_user reads the shared catalog only; the workers and saga admin own it.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_user') THEN
        CREATE ROLE app_user NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'worker_role') THEN
        CREATE ROLE worker_role NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'saga_admin_role') THEN
        CREATE ROLE saga_admin_role NOLOGIN;
    END IF;
END
$$;

-- Identity ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS users (
    user_id UUID PRIMARY KEY,
    email_hash CHAR(64) UNIQUE NOT NULL,
    password_hash TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS master_profiles (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    profile_json JSONB NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE master_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE master_profiles FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS profile_tenant_isolation ON master_profiles;
CREATE POLICY profile_tenant_isolation ON master_profiles
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Profile versions (Spec: dual embeddings for coarse + fine retrieval) ---
CREATE TABLE IF NOT EXISTS profile_versions (
    version_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    version INTEGER NOT NULL CHECK (version > 0),
    profile_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    embedding_384 vector(384),
    embedding_1024 vector(1024),
    soft_deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, version)
);
ALTER TABLE profile_versions ADD COLUMN IF NOT EXISTS embedding_384 vector(384);
ALTER TABLE profile_versions ADD COLUMN IF NOT EXISTS embedding_1024 vector(1024);
ALTER TABLE profile_versions ADD COLUMN IF NOT EXISTS soft_deleted_at TIMESTAMPTZ;
CREATE UNIQUE INDEX IF NOT EXISTS profile_versions_user_version_idx
    ON profile_versions (user_id, version);
CREATE INDEX IF NOT EXISTS profile_versions_embedding_384_idx
    ON profile_versions USING hnsw (embedding_384 vector_cosine_ops)
    WHERE embedding_384 IS NOT NULL AND soft_deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS profile_versions_embedding_1024_idx
    ON profile_versions USING hnsw (embedding_1024 vector_cosine_ops)
    WHERE embedding_1024 IS NOT NULL AND soft_deleted_at IS NULL;
ALTER TABLE profile_versions ENABLE ROW LEVEL SECURITY;
ALTER TABLE profile_versions FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS profile_versions_tenant_isolation ON profile_versions;
CREATE POLICY profile_versions_tenant_isolation ON profile_versions
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Career personas --------------------------------------------------------
CREATE TABLE IF NOT EXISTS career_personas (
    persona_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    target_titles JSONB NOT NULL DEFAULT '[]'::jsonb,
    seniority TEXT,
    locations JSONB NOT NULL DEFAULT '[]'::jsonb,
    work_mode TEXT,
    employment_types JSONB NOT NULL DEFAULT '[]'::jsonb,
    salary_floor NUMERIC(12,2),
    currency CHAR(3),
    hard_exclusions JSONB NOT NULL DEFAULT '[]'::jsonb,
    preferred_tone TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    soft_deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS career_personas_user_active_idx
    ON career_personas (user_id, is_active) WHERE soft_deleted_at IS NULL;
ALTER TABLE career_personas ENABLE ROW LEVEL SECURITY;
ALTER TABLE career_personas FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS persona_tenant_isolation ON career_personas;
CREATE POLICY persona_tenant_isolation ON career_personas
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Applications and their audited stage transitions ----------------------
CREATE TABLE IF NOT EXISTS applications (
    application_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    job_id TEXT,
    persona_id UUID REFERENCES career_personas(persona_id) ON DELETE SET NULL,
    company TEXT,
    title TEXT,
    stage TEXT NOT NULL DEFAULT 'Discovered' CHECK (stage IN (
        'Discovered', 'Shortlisted', 'Researching', 'CV Draft', 'Ready to Apply',
        'Applied', 'Acknowledged', 'Screening', 'Interview', 'Assessment',
        'Final Interview', 'Offer', 'Negotiation', 'Accepted', 'Declined',
        'Rejected', 'Withdrawn', 'Closed'
    )),
    metadata_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    soft_deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS applications_user_stage_idx
    ON applications (user_id, stage) WHERE soft_deleted_at IS NULL;
ALTER TABLE applications ENABLE ROW LEVEL SECURITY;
ALTER TABLE applications FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS applications_tenant_isolation ON applications;
CREATE POLICY applications_tenant_isolation ON applications
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS application_events (
    event_id UUID PRIMARY KEY,
    application_id UUID NOT NULL REFERENCES applications(application_id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    from_stage TEXT NOT NULL,
    to_stage TEXT NOT NULL,
    actor TEXT NOT NULL DEFAULT 'user',
    metadata_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS application_events_application_idx
    ON application_events (application_id, created_at);
ALTER TABLE application_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE application_events FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS application_events_tenant_isolation ON application_events;
CREATE POLICY application_events_tenant_isolation ON application_events
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Outbox: idempotent per tenant ------------------------------------------
CREATE TABLE IF NOT EXISTS outbox_events (
    event_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    type TEXT NOT NULL,
    job_id TEXT NOT NULL,
    reason TEXT,
    created_at BIGINT NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS outbox_events_user_event_idx
    ON outbox_events (user_id, event_id);
ALTER TABLE outbox_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE outbox_events FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS outbox_tenant_isolation ON outbox_events;
CREATE POLICY outbox_tenant_isolation ON outbox_events
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Jobs, feed cache and settings -----------------------------------------
CREATE TABLE IF NOT EXISTS jobs (
    job_id TEXT PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    payload_json JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE jobs FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS jobs_tenant_isolation ON jobs;
CREATE POLICY jobs_tenant_isolation ON jobs
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS tenant_feeds (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    listings_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE tenant_feeds ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_feeds FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS feed_tenant_isolation ON tenant_feeds;
CREATE POLICY feed_tenant_isolation ON tenant_feeds
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS user_preferences (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    preferences_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE user_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_preferences FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS preferences_tenant_isolation ON user_preferences;
CREATE POLICY preferences_tenant_isolation ON user_preferences
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Plans, entitlements and the daily budget ledger ------------------------
CREATE TABLE IF NOT EXISTS entitlements (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    plan_tier TEXT NOT NULL DEFAULT 'free'
        CHECK (plan_tier IN ('free', 'pro', 'fractional_pro')),
    quotas_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    period_start TIMESTAMPTZ NOT NULL,
    reset_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE entitlements ENABLE ROW LEVEL SECURITY;
ALTER TABLE entitlements FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS entitlements_tenant_isolation ON entitlements;
CREATE POLICY entitlements_tenant_isolation ON entitlements
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS budget_ledger (
    entry_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    action TEXT NOT NULL CHECK (action IN ('tailor', 'inside_track', 'cv_upload')),
    quantity INTEGER NOT NULL DEFAULT 1 CHECK (quantity > 0),
    period_date DATE NOT NULL DEFAULT (now() AT TIME ZONE 'utc')::date,
    metadata_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS budget_ledger_usage_idx
    ON budget_ledger (user_id, action, period_date);
CREATE UNIQUE INDEX IF NOT EXISTS budget_ledger_tenant_entry_idx
    ON budget_ledger (user_id, entry_id);
ALTER TABLE budget_ledger ENABLE ROW LEVEL SECURITY;
ALTER TABLE budget_ledger FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS budget_ledger_tenant_isolation ON budget_ledger;
CREATE POLICY budget_ledger_tenant_isolation ON budget_ledger
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Global shared source catalog: readable by app_user, written by workers --
CREATE TABLE IF NOT EXISTS source_registry_entries (
    source_id TEXT PRIMARY KEY,
    domain TEXT NOT NULL UNIQUE,
    tier SMALLINT NOT NULL CHECK (tier BETWEEN 1 AND 4),
    connector_type TEXT NOT NULL,
    robots_checked_at TIMESTAMPTZ,
    terms_status TEXT NOT NULL DEFAULT 'unknown',
    health_status TEXT NOT NULL DEFAULT 'unknown',
    last_success_at TIMESTAMPTZ,
    failure_streak INTEGER NOT NULL DEFAULT 0 CHECK (failure_streak >= 0),
    rate_limit_rps NUMERIC(6,3) CHECK (rate_limit_rps >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- No RLS: the catalog is shared, not tenant-scoped.  Least privilege instead.
GRANT SELECT ON source_registry_entries TO app_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON source_registry_entries TO worker_role, saga_admin_role;
"""


def _normalize_tenant_uuid(user_id: str) -> str:
    uid = str(user_id).strip()
    if uid.startswith("user:"):
        uid = uid[len("user:"):].strip()
    try:
        uuid.UUID(uid)
        return uid
    except (ValueError, AttributeError, TypeError):
        return str(uuid.uuid5(uuid.NAMESPACE_DNS, uid))


class TenantStore:
    def __init__(self) -> None:
        self._outbox_seen: dict[str, set[str]] = {}
        self._feeds: dict[str, list[dict[str, Any]]] = {}
        self._preferences: dict[str, dict[str, Any]] = {}
        self._lock = threading.Lock()

    def replay_outbox(self, user_id: str, events: list[dict[str, Any]]) -> list[str]:
        acked: list[str] = []
        with self._lock:
            seen = self._outbox_seen.setdefault(user_id, set())
            for ev in events:
                eid = str(ev.get("event_id", "")).strip()
                if eid:
                    seen.add(eid)
                    acked.append(eid)
        return acked

    def save_feed(self, user_id: str, listings: list[dict[str, Any]]) -> None:
        with self._lock:
            self._feeds[user_id] = list(listings)

    def get_feed(self, user_id: str) -> list[dict[str, Any]]:
        with self._lock:
            return list(self._feeds.get(user_id, []))

    def get_preferences(self, user_id: str) -> dict[str, Any]:
        with self._lock:
            return dict(self._preferences.get(user_id, {}))

    def save_preferences(self, user_id: str, preferences: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._preferences[user_id] = dict(preferences)
            return dict(self._preferences[user_id])

    def get_outbox_ids(self, user_id: str) -> list[str]:
        with self._lock:
            return sorted(self._outbox_seen.get(user_id, set()))

    def delete_user_data(self, user_id: str) -> dict[str, int]:
        """Purge every in-memory record owned by the caller."""
        with self._lock:
            feed = len(self._feeds.pop(user_id, []))
            outbox = len(self._outbox_seen.pop(user_id, set()))
            preferences = 1 if self._preferences.pop(user_id, None) is not None else 0
        return {"feed_listings": feed, "outbox_events": outbox, "preferences": preferences}


class PostgresTenantStore:
    def __init__(self, dsn: str) -> None:
        self.dsn = dsn.strip()

    def init_schema(self) -> None:
        import psycopg

        with psycopg.connect(self.dsn) as conn:
            with conn.transaction():
                conn.execute(RLS_SCHEMA_SQL)

    def _scoped_conn(self, user_id: str):
        import psycopg

        conn = psycopg.connect(self.dsn)
        normalized = _normalize_tenant_uuid(user_id)
        conn.execute("SELECT set_config('app.current_user_id', %s, true)", (normalized,))
        return conn

    def replay_outbox(self, user_id: str, events: list[dict[str, Any]]) -> list[str]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        acked: list[str] = []
        try:
            with conn.transaction():
                for ev in events:
                    eid = str(ev.get("event_id", "")).strip()
                    if not eid:
                        continue
                    conn.execute(
                        "INSERT INTO outbox_events (event_id, user_id, type, job_id, reason, created_at) "
                        "VALUES (%s, %s, %s, %s, %s, %s) ON CONFLICT (event_id) DO NOTHING",
                        (
                            eid,
                            normalized,
                            str(ev.get("type", "")),
                            str(ev.get("job_id", "")),
                            ev.get("reason"),
                            int(ev.get("created_at", time.time())),
                        ),
                    )
                    acked.append(eid)
            return acked
        finally:
            conn.close()

    def save_feed(self, user_id: str, listings: list[dict[str, Any]]) -> None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO tenant_feeds (user_id, listings_json, updated_at) "
                    "VALUES (%s, %s, now()) "
                    "ON CONFLICT (user_id) DO UPDATE SET listings_json = EXCLUDED.listings_json, "
                    "updated_at = now()",
                    (normalized, json.dumps(listings)),
                )
        finally:
            conn.close()

    def get_feed(self, user_id: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT listings_json FROM tenant_feeds WHERE user_id = %s",
                    (normalized,),
                ).fetchone()
            if row is None or row[0] is None:
                return []
            value = row[0]
            if isinstance(value, str):
                import json as _json

                value = _json.loads(value)
            return list(value)
        finally:
            conn.close()

    def get_preferences(self, user_id: str) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT preferences_json FROM user_preferences WHERE user_id = %s",
                    (normalized,),
                ).fetchone()
            if row is None or row[0] is None:
                return {}
            value = row[0]
            if isinstance(value, str):
                value = json.loads(value)
            return dict(value)
        finally:
            conn.close()

    def save_preferences(self, user_id: str, preferences: dict[str, Any]) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO user_preferences (user_id, preferences_json, updated_at) "
                    "VALUES (%s, %s, now()) "
                    "ON CONFLICT (user_id) DO UPDATE SET preferences_json = EXCLUDED.preferences_json, "
                    "updated_at = now()",
                    (normalized, json.dumps(preferences)),
                )
            return dict(preferences)
        finally:
            conn.close()

    def get_outbox_ids(self, user_id: str) -> list[str]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT event_id FROM outbox_events WHERE user_id = %s ORDER BY created_at",
                    (normalized,),
                ).fetchall()
            return [str(row[0]) for row in rows]
        finally:
            conn.close()

    def delete_user_data(self, user_id: str) -> dict[str, int]:
        """Delete every tenant-scoped row for the caller inside one transaction."""
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        counts: dict[str, int] = {}
        try:
            with conn.transaction():
                for table in (
                    "application_events",
                    "applications",
                    "career_personas",
                    "budget_ledger",
                    "entitlements",
                    "profile_versions",
                    "outbox_events",
                    "jobs",
                    "master_profiles",
                    "tenant_feeds",
                    "user_preferences",
                ):
                    result = conn.execute(
                        f"DELETE FROM {table} WHERE user_id = %s", (normalized,)
                    )
                    counts[table] = max(0, result.rowcount or 0)
            return counts
        finally:
            conn.close()


def create_tenant_store():
    import os

    dsn = os.environ.get("DATABASE_URL", "").strip()
    if dsn:
        return PostgresTenantStore(dsn)
    return TenantStore()
