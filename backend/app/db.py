from __future__ import annotations

import threading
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
