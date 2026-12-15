"""Postgres RLS isolation and backup/restore integration tests.

These tests run against a real PostgreSQL instance when DATABASE_URL is set.
Set REQUIRE_POSTGRES=1 in CI so a missing/unreachable database fails instead
of skipping. They prove two tenants cannot read, update, delete or claim each
other's rows, and that tenant data survives a pg_dump/pg_restore cycle.
"""
from __future__ import annotations

import hashlib
import os
import shutil
import subprocess
import tempfile
import uuid
from pathlib import Path

import pytest

try:  # psycopg is installed by the backend[prod] extra.
    import psycopg
except Exception:  # pragma: no cover - exercised only without prod extras
    psycopg = None  # type: ignore[assignment]

from backend.app.db import PostgresTenantStore, _normalize_tenant_uuid


def _require_enabled() -> bool:
    return os.environ.get("REQUIRE_POSTGRES", "").strip().lower() in {"1", "true", "yes"}


@pytest.fixture(scope="module")
def pg():
    dsn = os.environ.get("DATABASE_URL", "").strip()
    if not dsn.startswith(("postgres://", "postgresql://")):
        if _require_enabled():
            pytest.fail("REQUIRE_POSTGRES=1 but DATABASE_URL is not a Postgres DSN")
        pytest.skip("DATABASE_URL Postgres DSN required for RLS integration tests")
    if psycopg is None:
        if _require_enabled():
            pytest.fail("psycopg is required when REQUIRE_POSTGRES=1")
        pytest.skip("psycopg is not installed")
    store = PostgresTenantStore(dsn)
    try:
        store.init_schema()
    except Exception as exc:  # noqa: BLE001
        if _require_enabled():
            pytest.fail(f"REQUIRE_POSTGRES=1 but Postgres schema init failed: {exc}")
        pytest.skip(f"Postgres unavailable: {exc}")
    return dsn, store


def _admin(dsn: str):
    return psycopg.connect(dsn)


def _seed_tenant(dsn: str, tenant: str) -> str:
    """Insert the users row that tenant tables reference; return UUID text."""
    uid = _normalize_tenant_uuid(tenant)
    email_hash = hashlib.sha256(tenant.encode("utf-8")).hexdigest()
    admin = _admin(dsn)
    try:
        with admin.transaction():
            admin.execute(
                "INSERT INTO users (user_id, email_hash, password_hash) "
                "VALUES (%s, %s, %s) ON CONFLICT (user_id) DO NOTHING",
                (uid, email_hash, "test-password-hash"),
            )
    finally:
        admin.close()
    return uid


def _cleanup_tenants(dsn: str, tenants: list[str]) -> None:
    admin = _admin(dsn)
    try:
        with admin.transaction():
            for tenant in tenants:
                admin.execute(
                    "DELETE FROM users WHERE user_id = %s",
                    (_normalize_tenant_uuid(tenant),),
                )
    finally:
        admin.close()


def _new_tenant(prefix: str) -> str:
    return f"{prefix}:{uuid.uuid4()}"


def test_cross_tenant_rows_are_isolated_under_rls(pg):
    dsn, store = pg
    tenant_a = _new_tenant("user")
    tenant_b = _new_tenant("user")
    event_id = str(uuid.uuid4())
    _seed_tenant(dsn, tenant_a)
    _seed_tenant(dsn, tenant_b)
    try:
        store.replay_outbox(
            tenant_a,
            [{
                "event_id": event_id,
                "type": "save_job",
                "job_id": "job-1",
                "created_at": 1700000000000,
            }],
        )
        assert event_id in store.get_outbox_ids(tenant_a)
        assert store.get_outbox_ids(tenant_b) == []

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
    finally:
        _cleanup_tenants(dsn, [tenant_a, tenant_b])


def test_two_tenants_cross_read_update_delete_and_applications_rejected(pg):
    dsn, store = pg
    tenant_a = _new_tenant("user")
    tenant_b = _new_tenant("user")
    event_id = str(uuid.uuid4())
    _seed_tenant(dsn, tenant_a)
    _seed_tenant(dsn, tenant_b)
    app: dict | None = None
    try:
        store.replay_outbox(
            tenant_a,
            [{
                "event_id": event_id,
                "type": "save_job",
                "job_id": "job-1",
                "created_at": 1700000000000,
            }],
        )
        store.save_feed(tenant_a, [{"id": "feed-1", "title": "Data Analyst"}])
        app = store.create_application(
            tenant_a,
            job_id="job-1",
            company="Acme",
            title="Data Analyst",
            stage="Discovered",
        )
        app_id = app["application_id"]

        # Cross-tenant reads.
        assert store.get_outbox_ids(tenant_b) == []
        assert store.get_feed(tenant_b) == []
        assert store.list_applications(tenant_b) == []
        assert store.get_application(tenant_b, app_id) is None

        # Cross-tenant update/delete methods must not touch tenant A.
        assert store.update_application_stage(tenant_b, app_id, "Applied") is None
        assert store.get_application(tenant_a, app_id)["stage"] == "Discovered"
        deleted = store.delete_user_data(tenant_b)
        assert all(int(count) == 0 for count in deleted.values())
        assert store.get_application(tenant_a, app_id)["stage"] == "Discovered"
        assert event_id in store.get_outbox_ids(tenant_a)
        assert len(store.get_feed(tenant_a)) == 1

        # Direct SQL as tenant B: UPDATE/DELETE affect zero rows on every
        # tenant table and SELECT cannot see tenant A rows.
        conn = store._scoped_conn(tenant_b)
        try:
            with conn.transaction():
                upd_app = conn.execute(
                    "UPDATE applications SET title = %s WHERE application_id = %s",
                    ("HACKED", app_id),
                )
                assert (upd_app.rowcount or 0) == 0
                dele_app = conn.execute(
                    "DELETE FROM applications WHERE application_id = %s",
                    (app_id,),
                )
                assert (dele_app.rowcount or 0) == 0
                upd_outbox = conn.execute(
                    "UPDATE outbox_events SET job_id = %s WHERE event_id = %s",
                    ("hacked", event_id),
                )
                assert (upd_outbox.rowcount or 0) == 0
                dele_outbox = conn.execute(
                    "DELETE FROM outbox_events WHERE event_id = %s",
                    (event_id,),
                )
                assert (dele_outbox.rowcount or 0) == 0
                visible = conn.execute(
                    "SELECT (SELECT count(*) FROM applications), "
                    "(SELECT count(*) FROM outbox_events), "
                    "(SELECT count(*) FROM tenant_feeds), "
                    "(SELECT count(*) FROM jobs)"
                ).fetchone()
                assert visible == (0, 0, 0, 0)
        finally:
            conn.close()

        # Tenant A rows still intact after tenant B's update/delete attempts.
        preserved = store.get_application(tenant_a, app_id)
        assert preserved is not None
        assert preserved["title"] == "Data Analyst"
        assert preserved["stage"] == "Discovered"
        assert event_id in store.get_outbox_ids(tenant_a)
        assert len(store.get_feed(tenant_a)) == 1
    finally:
        _cleanup_tenants(dsn, [tenant_a, tenant_b])


def test_v24_annex_tables_have_forced_rls_policies(pg):
    dsn, store = pg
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

    tenant_a = _new_tenant("user")
    tenant_b = _new_tenant("user")
    _seed_tenant(dsn, tenant_a)
    _seed_tenant(dsn, tenant_b)
    try:
        a_uuid = _normalize_tenant_uuid(tenant_a)
        scoped = store._scoped_conn(tenant_b)
        try:
            for table in annex_tables:
                with scoped.transaction():
                    row = scoped.execute(
                        f"SELECT count(*) FROM {table} WHERE user_id = %s",
                        (a_uuid,),
                    ).fetchone()
                assert row is not None and int(row[0]) == 0, (
                    f"cross-tenant rows visible on {table}"
                )
        finally:
            scoped.close()
    finally:
        _cleanup_tenants(dsn, [tenant_a, tenant_b])


def test_postgres_persistence_and_backup_restore(pg):
    dsn, store = pg
    tenant = _new_tenant("backup")
    event_id = str(uuid.uuid4())
    _seed_tenant(dsn, tenant)
    restore_db = f"applyallai_restore_{uuid.uuid4().hex[:12]}"
    admin = None
    restore_dsn = ""
    try:
        store.replay_outbox(
            tenant,
            [{
                "event_id": event_id,
                "type": "save_job",
                "job_id": "job-restore",
                "created_at": 1700000000000,
            }],
        )
        store.save_feed(tenant, [{"id": "feed-restore", "title": "Restored Role"}])
        app = store.create_application(
            tenant,
            job_id="job-restore",
            company="RestoreCo",
            title="Restored Role",
        )

        # Persistence across independent store instances (no in-memory state).
        reopened = PostgresTenantStore(dsn)
        assert event_id in reopened.get_outbox_ids(tenant)
        assert reopened.get_application(tenant, app["application_id"])["company"] == "RestoreCo"

        pg_dump = shutil.which("pg_dump")
        pg_restore = shutil.which("pg_restore")
        if not pg_dump or not pg_restore:
            if _require_enabled():
                pytest.fail("pg_dump and pg_restore are required when REQUIRE_POSTGRES=1")
            pytest.skip("pg_dump/pg_restore not installed")

        admin = psycopg.connect(dsn)
        admin.autocommit = True
        admin.execute(f'CREATE DATABASE "{restore_db}"')
        from psycopg.conninfo import conninfo_to_dict, make_conninfo

        params = conninfo_to_dict(dsn)
        restore_params = dict(params)
        restore_params["dbname"] = restore_db
        restore_dsn = make_conninfo(**restore_params)

        with tempfile.TemporaryDirectory() as tmp:
            dump_path = Path(tmp) / "applyallai.dump"
            subprocess.run(
                [pg_dump, "--dbname", dsn, "--format=custom", "--file", str(dump_path)],
                check=True,
                capture_output=True,
                text=True,
            )
            subprocess.run(
                [pg_restore, "--dbname", restore_dsn, "--no-owner", "--no-privileges", str(dump_path)],
                check=True,
                capture_output=True,
                text=True,
            )

        restored = PostgresTenantStore(restore_dsn)
        assert event_id in restored.get_outbox_ids(tenant)
        restored_app = restored.get_application(tenant, app["application_id"])
        assert restored_app is not None
        assert restored_app["company"] == "RestoreCo"
        feed = restored.get_feed(tenant)
        assert any(item.get("id") == "feed-restore" for item in feed)
    finally:
        if admin is not None:
            try:
                admin.execute(f'DROP DATABASE IF EXISTS "{restore_db}" WITH (FORCE)')
            except Exception:
                admin.execute(f'DROP DATABASE IF EXISTS "{restore_db}"')
            admin.close()
        _cleanup_tenants(dsn, [tenant])
