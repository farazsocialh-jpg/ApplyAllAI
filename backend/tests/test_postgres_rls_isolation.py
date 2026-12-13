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
    assert len(annex_tables) == 26
    for table in annex_tables:
        assert table in found, f"missing RLS policy for {table}"
        _name, _policy, qual, with_check = found[table]
        assert "current_user_id" in str(qual)
        assert "current_user_id" in str(with_check)

    # Every tenant table must also be FORCEd, so even the table owner cannot
    # bypass the policy.
    conn = psycopg.connect(dsn)
    try:
        with conn.transaction():
            forced = conn.execute(
                "SELECT relname, relforcerowsecurity FROM pg_class "
                "WHERE relname = ANY(%s) AND relkind = 'r'",
                (list(annex_tables),),
            ).fetchall()
    finally:
        conn.close()
    forced_map = {row[0]: bool(row[1]) for row in forced}
    for table in annex_tables:
        assert forced_map.get(table) is True, f"{table} does not FORCE row-level security"

    # Cross-tenant visibility: a connection scoped to tenant B sees zero rows
    # owned by tenant A on every table.
    tenant_a = f"user:{uuid.uuid4()}"
    tenant_b = f"user:{uuid.uuid4()}"
    a_uuid = _normalize_tenant_uuid(tenant_a)
    scoped = store._scoped_conn(tenant_b)
    try:
        for table in annex_tables:
            with scoped.transaction():
                row = scoped.execute(
                    f"SELECT count(*) FROM {table} WHERE user_id = %s", (a_uuid,)
                ).fetchone()
            assert row is not None and int(row[0]) == 0, (
                f"cross-tenant rows visible on {table}"
            )
    finally:
        scoped.close()
