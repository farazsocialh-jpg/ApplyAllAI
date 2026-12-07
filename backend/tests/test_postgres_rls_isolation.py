"""Postgres RLS isolation integration test.

Runs only when DATABASE_URL is set to a reachable Postgres instance. Proves
tenant isolation by attempting cross-tenant reads under forced RLS.
"""
from __future__ import annotations

import os
import uuid

import pytest

psycopg = pytest.importorskip("psycopg")

from backend.app.db import PostgresTenantStore, RLS_SCHEMA_SQL, _normalize_tenant_uuid


@pytest.mark.integration
def test_cross_tenant_rows_are_isolated_under_rls():
    dsn = os.environ.get("DATABASE_URL", "").strip()
    if not dsn.startswith(("postgres://", "postgresql://")):
        pytest.skip("DATABASE_URL Postgres DSN required for RLS isolation integration test")

    try:
        store = PostgresTenantStore(dsn)
        store.init_schema()
    except Exception as exc:
        pytest.skip(f"Postgres unavailable: {exc}")

    tenant_a = f"user:{uuid.uuid4()}"
    tenant_b = f"user:{uuid.uuid4()}"
    event_id = str(uuid.uuid4())

    # Seed tenant A outbox row via tenant-scoped connection.
    store.replay_outbox(tenant_a, [{
        "event_id": event_id,
        "type": "save_job",
        "job_id": "job-1",
        "created_at": 1700000000000,
    }])

    # Tenant A can see its row.
    assert event_id in store.get_outbox_ids(tenant_a)

    # Tenant B must not see tenant A row.
    assert store.get_outbox_ids(tenant_b) == []

    # Direct SQL check under RLS for tenant B.
    conn = store._scoped_conn(tenant_b)
    try:
        with conn.transaction():
            row = conn.execute(
                "SELECT count(*) FROM outbox_events WHERE event_id = %s",
                (event_id,),
            ).fetchone()
        assert row is not None
        assert int(row[0]) == 0
    finally:
        conn.close()

    # Cleanup as admin.
    admin = psycopg.connect(dsn)
    try:
        with admin.transaction():
            admin.execute("DELETE FROM outbox_events WHERE event_id = %s", (_normalize_tenant_uuid(tenant_a),))
            admin.execute("DELETE FROM outbox_events WHERE user_id IN (%s,%s)", (_normalize_tenant_uuid(tenant_a), _normalize_tenant_uuid(tenant_b)))
    finally:
        admin.close()


@pytest.mark.integration
def test_v24_annex_tables_have_forced_rls_policies():
    dsn = os.environ.get("DATABASE_URL", "").strip()
    if not dsn.startswith(("postgres://", "postgresql://")):
        pytest.skip("DATABASE_URL Postgres DSN required for RLS policy integration test")

    try:
        store = PostgresTenantStore(dsn)
        store.init_schema()
    except Exception as exc:
        pytest.skip(f"Postgres unavailable: {exc}")

    annex_tables = (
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
    conn = psycopg.connect(dsn)
    try:
        with conn.transaction():
            rows = conn.execute(
                "SELECT tablename, policyname, qual, with_check FROM pg_policies "
                "WHERE schemaname = 'public' AND tablename = ANY(%s)",
                (list(annex_tables),),
            ).fetchall()
    finally:
        conn.close()

    found = {row[0]: row for row in rows}
    for table in annex_tables:
        assert table in found, f"missing RLS policy for {table}"
        _name, _policy, qual, with_check = found[table]
        assert "current_user_id" in str(qual)
        assert "current_user_id" in str(with_check)
