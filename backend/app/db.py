from __future__ import annotations

import json
import threading
import time
import uuid
from typing import Any

RLS_SCHEMA_SQL = """
CREATE EXTENSION IF NOT EXISTS vector;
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
CREATE POLICY profile_tenant_isolation ON master_profiles
    USING (user_id = current_setting('app.current_user_id', true)::uuid);
CREATE TABLE IF NOT EXISTS outbox_events (
    event_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    type TEXT NOT NULL,
    job_id TEXT NOT NULL,
    reason TEXT,
    created_at BIGINT NOT NULL
);
ALTER TABLE outbox_events ENABLE ROW LEVEL SECURITY;
CREATE POLICY outbox_tenant_isolation ON outbox_events
    USING (user_id = current_setting('app.current_user_id', true)::uuid);
CREATE TABLE IF NOT EXISTS jobs (
    job_id TEXT PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    payload_json JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE jobs ENABLE ROW LEVEL SECURITY;
CREATE POLICY jobs_tenant_isolation ON jobs
    USING (user_id = current_setting('app.current_user_id', true)::uuid);
CREATE TABLE IF NOT EXISTS tenant_feeds (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    listings_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE tenant_feeds ENABLE ROW LEVEL SECURITY;
CREATE POLICY feed_tenant_isolation ON tenant_feeds
    USING (user_id = current_setting('app.current_user_id', true)::uuid);
CREATE TABLE IF NOT EXISTS user_preferences (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    preferences_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE user_preferences ENABLE ROW LEVEL SECURITY;
CREATE POLICY preferences_tenant_isolation ON user_preferences
    USING (user_id = current_setting('app.current_user_id', true)::uuid);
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
                for table in ("outbox_events", "jobs", "master_profiles", "tenant_feeds", "user_preferences"):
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
