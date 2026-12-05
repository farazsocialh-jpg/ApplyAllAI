from __future__ import annotations

import json
import os
import threading
import uuid
from typing import Any

RLS_SCHEMA_SQL = """
CREATE EXTENSION IF NOT EXISTS vector;
CREATE TABLE IF NOT EXISTS users (
    user_id UUID PRIMARY KEY,
    email_hash CHAR(64) UNIQUE NOT NULL,
    password_hash TEXT NOT NULL,
    full_name TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE users ADD COLUMN IF NOT EXISTS full_name TEXT NOT NULL DEFAULT '';
CREATE TABLE IF NOT EXISTS revoked_tokens (
    jti TEXT PRIMARY KEY,
    revoked_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS master_profiles (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    profile_json JSONB NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE master_profiles ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS master_profiles_tenant_isolation ON master_profiles;
CREATE POLICY master_profiles_tenant_isolation ON master_profiles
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
DROP POLICY IF EXISTS outbox_tenant_isolation ON outbox_events;
CREATE POLICY outbox_tenant_isolation ON outbox_events
    USING (user_id = current_setting('app.current_user_id', true)::uuid);
CREATE TABLE IF NOT EXISTS jobs (
    job_id TEXT PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    payload_json JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE jobs ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS jobs_tenant_isolation ON jobs;
CREATE POLICY jobs_tenant_isolation ON jobs
    USING (user_id = current_setting('app.current_user_id', true)::uuid);
CREATE TABLE IF NOT EXISTS tenant_feeds (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    listings_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE tenant_feeds ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_feeds_tenant_isolation ON tenant_feeds;
CREATE POLICY tenant_feeds_tenant_isolation ON tenant_feeds
    USING (user_id = current_setting('app.current_user_id', true)::uuid);
"""


class TenantStore:
    def __init__(self) -> None:
        self._outbox_seen: dict[str, set[str]] = {}
        self._feeds: dict[str, list[dict[str, Any]]] = {}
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


def _normalize_tenant_uuid(user_id: str) -> str:
    """Map an opaque caller id to a stable UUID for the RLS session setting."""
    clean = str(user_id or "").strip()
    if clean.startswith("user:"):
        clean = clean[len("user:"):].strip()
    try:
        return str(uuid.UUID(clean))
    except ValueError:
        return str(uuid.uuid5(uuid.NAMESPACE_DNS, clean))


class PostgresTenantStore:
    """Tenant store backed by Postgres with row-level security.

    ``psycopg`` is imported lazily inside each method so this module (and the
    in-memory path used by CI) stays importable with only pydantic installed.
    """

    def __init__(self, dsn: str) -> None:
        self._dsn = dsn

    def _connect(self) -> Any:
        import psycopg

        return psycopg.connect(self._dsn)

    @staticmethod
    def _scope(conn: Any, user_id: str) -> uuid.UUID:
        tenant = uuid.UUID(_normalize_tenant_uuid(user_id))
        conn.execute(
            "SELECT set_config('app.current_user_id', %s, true)",
            (str(tenant),),
        )
        return tenant

    def init_schema(self) -> None:
        with self._connect() as conn:
            conn.execute(RLS_SCHEMA_SQL)

    def replay_outbox(self, user_id: str, events: list[dict[str, Any]]) -> list[str]:
        acked: list[str] = []
        rows: list[tuple[str, dict[str, Any]]] = []
        for ev in events:
            eid = str(ev.get("event_id", "")).strip()
            if not eid:
                continue
            try:
                event_uuid = str(uuid.UUID(eid))
            except ValueError:
                continue
            acked.append(eid)
            rows.append((event_uuid, ev))
        if not rows:
            return acked
        with self._connect() as conn:
            tenant = self._scope(conn, user_id)
            for event_uuid, ev in rows:
                reason = ev.get("reason")
                try:
                    created_at = int(ev.get("created_at") or 0)
                except (TypeError, ValueError):
                    created_at = 0
                conn.execute(
                    "INSERT INTO outbox_events "
                    "(event_id, user_id, type, job_id, reason, created_at) "
                    "VALUES (%s, %s, %s, %s, %s, %s) "
                    "ON CONFLICT (event_id) DO NOTHING",
                    (
                        event_uuid,
                        tenant,
                        str(ev.get("type") or ""),
                        str(ev.get("job_id") or ""),
                        None if reason is None else str(reason),
                        created_at,
                    ),
                )
        return acked

    def save_feed(self, user_id: str, listings: list[dict[str, Any]]) -> None:
        payload = json.dumps(list(listings))
        with self._connect() as conn:
            tenant = self._scope(conn, user_id)
            conn.execute(
                "INSERT INTO tenant_feeds (user_id, listings_json, updated_at) "
                "VALUES (%s, %s::jsonb, now()) "
                "ON CONFLICT (user_id) DO UPDATE "
                "SET listings_json = EXCLUDED.listings_json, updated_at = now()",
                (tenant, payload),
            )

    def get_feed(self, user_id: str) -> list[dict[str, Any]]:
        with self._connect() as conn:
            tenant = self._scope(conn, user_id)
            row = conn.execute(
                "SELECT listings_json FROM tenant_feeds WHERE user_id = %s",
                (tenant,),
            ).fetchone()
        if not row or row[0] is None:
            return []
        data = row[0]
        if isinstance(data, str):
            data = json.loads(data)
        return data if isinstance(data, list) else []


def create_tenant_store() -> TenantStore | PostgresTenantStore:
    dsn = os.environ.get("DATABASE_URL", "").strip()
    return PostgresTenantStore(dsn) if dsn else TenantStore()
