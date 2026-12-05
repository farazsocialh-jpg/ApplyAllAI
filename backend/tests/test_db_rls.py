"""RLS DDL, store factories and tenant-id normalization.

Only stdlib + pytest are required: the Postgres stores are constructed but
never connected to, and psycopg is imported lazily inside their methods.
"""

from __future__ import annotations

import re
import uuid

import pytest

from backend.app.auth import AuthStore, PostgresAuthStore, create_auth_store
from backend.app.db import (
    RLS_SCHEMA_SQL,
    PostgresTenantStore,
    TenantStore,
    _normalize_tenant_uuid,
    create_tenant_store,
)

TENANT_TABLES = ("outbox_events", "tenant_feeds", "master_profiles")


def _policy(table: str) -> str:
    match = re.search(
        rf"CREATE POLICY \w+ ON {table}\b.*?;",
        RLS_SCHEMA_SQL,
        flags=re.DOTALL,
    )
    assert match is not None, f"missing policy for {table}"
    return match.group(0)


@pytest.mark.parametrize("table", TENANT_TABLES)
def test_rls_schema_enables_row_level_security(table: str) -> None:
    assert f"CREATE TABLE IF NOT EXISTS {table}" in RLS_SCHEMA_SQL
    assert f"ALTER TABLE {table} ENABLE ROW LEVEL SECURITY" in RLS_SCHEMA_SQL


@pytest.mark.parametrize("table", TENANT_TABLES)
def test_rls_policies_are_scoped_to_the_current_user(table: str) -> None:
    policy = _policy(table)
    assert "current_setting('app.current_user_id', true)::uuid" in policy


def test_factories_default_to_in_memory_stores(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("DATABASE_URL", raising=False)

    assert isinstance(create_tenant_store(), TenantStore)
    assert isinstance(create_auth_store(), AuthStore)


def test_factories_select_postgres_stores_when_database_url_is_set(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setenv("DATABASE_URL", "postgresql://user:pass@localhost:5432/applyallai")

    assert isinstance(create_tenant_store(), PostgresTenantStore)
    assert isinstance(create_auth_store(), PostgresAuthStore)


def test_normalize_tenant_uuid_keeps_canonical_uuids() -> None:
    raw = str(uuid.uuid4())

    assert _normalize_tenant_uuid(raw) == raw
    assert _normalize_tenant_uuid(f"user:{raw}") == raw
    assert _normalize_tenant_uuid(raw.upper()) == raw
    assert uuid.UUID(_normalize_tenant_uuid(raw)) == uuid.UUID(raw)


def test_normalize_tenant_uuid_is_deterministic_for_non_uuid_ids() -> None:
    expected = str(uuid.uuid5(uuid.NAMESPACE_DNS, "user-42"))

    assert _normalize_tenant_uuid("user-42") == expected
    assert _normalize_tenant_uuid("user-42") == expected
    assert _normalize_tenant_uuid("user:user-42") == expected
    assert uuid.UUID(_normalize_tenant_uuid("user-42")) == uuid.UUID(expected)


def test_normalize_tenant_uuid_handles_empty_ids() -> None:
    expected = str(uuid.uuid5(uuid.NAMESPACE_DNS, ""))

    assert _normalize_tenant_uuid("") == expected
    assert _normalize_tenant_uuid("user:") == expected
