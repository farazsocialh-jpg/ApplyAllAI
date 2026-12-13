from __future__ import annotations

import os
import uuid

import pytest

from backend.app.auth import AuthStore, create_auth_store
from backend.app.db import (
    RLS_SCHEMA_SQL,
    TenantStore,
    _normalize_tenant_uuid,
    create_tenant_store,
)


def test_rls_schema_enables_rls_and_policies():
    assert "ENABLE ROW LEVEL SECURITY" in RLS_SCHEMA_SQL
    assert "CREATE POLICY" in RLS_SCHEMA_SQL
    for table in ("outbox_events", "tenant_feeds", "master_profiles"):
        assert table in RLS_SCHEMA_SQL
    # Policy names for the three tenant-scoped tables.
    assert "outbox_tenant_isolation" in RLS_SCHEMA_SQL
    assert "feed_tenant_isolation" in RLS_SCHEMA_SQL
    assert "profile_tenant_isolation" in RLS_SCHEMA_SQL


TENANT_SCOPED_TABLES = (
    "master_profiles",
    "profile_versions",
    "career_personas",
    "applications",
    "application_events",
    "outbox_events",
    "jobs",
    "tenant_feeds",
    "user_preferences",
    "entitlements",
    "budget_ledger",
    "consent_records",
    "fractional_engagements",
    "capacity_allocations",
    "person_identity_clusters",
    "tenant_documents",
    "job_versions",
    "job_trust_assessments",
    "job_duplicate_clusters",
    "outreach_drafts",
    "outreach_events",
    "interviews",
    "offers",
    "conflict_assessments",
    "audit_events",
    "deletion_requests",
)


def test_v24_annex_tables_are_forced_rls_scoped():
    annex_tables = TENANT_SCOPED_TABLES
    assert len(annex_tables) == 26
    for table in annex_tables:
        assert f"CREATE TABLE IF NOT EXISTS {table}" in RLS_SCHEMA_SQL
        assert f"ALTER TABLE {table} ENABLE ROW LEVEL SECURITY" in RLS_SCHEMA_SQL
        assert f"ALTER TABLE {table} FORCE ROW LEVEL SECURITY" in RLS_SCHEMA_SQL
        assert f"CREATE POLICY" in RLS_SCHEMA_SQL and f" ON {table}\n" in RLS_SCHEMA_SQL, (
            f"missing RLS policy on {table}"
        )
    # Every policy must apply the tenant predicate to reads and writes.
    assert "USING (user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid)" in RLS_SCHEMA_SQL
    assert "WITH CHECK (user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid)" in RLS_SCHEMA_SQL


def test_factories_return_in_memory_stores_when_database_url_unset(monkeypatch):
    monkeypatch.delenv("DATABASE_URL", raising=False)
    tenant_store = create_tenant_store()
    auth_store = create_auth_store()
    assert isinstance(tenant_store, TenantStore)
    assert isinstance(auth_store, AuthStore)


def test_normalize_tenant_uuid_produces_stable_valid_uuids():
    raw_uuid = str(uuid.uuid4())
    assert _normalize_tenant_uuid(raw_uuid) == raw_uuid
    assert uuid.UUID(_normalize_tenant_uuid(raw_uuid))

    user_str = "user:alice"
    first = _normalize_tenant_uuid(user_str)
    second = _normalize_tenant_uuid(user_str)
    assert first == second
    assert uuid.UUID(first)

    prefixed_uuid = f"user:{raw_uuid}"
    assert _normalize_tenant_uuid(prefixed_uuid) == raw_uuid
