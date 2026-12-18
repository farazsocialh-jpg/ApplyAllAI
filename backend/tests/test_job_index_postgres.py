"""Batched Postgres job index upsert behaviour (no live database)."""

from __future__ import annotations

import sys
import types
from datetime import datetime, timezone

import pytest

from backend.app.services.job_index import NormalizedJob, PostgresJobIndex, dedupe_jobs


def _job(i: int, *, source: str = "public_arbeitnow") -> NormalizedJob:
    return NormalizedJob(
        source=source,
        source_job_id=str(i),
        title=f"Backend Engineer {i}",
        company="Acme",
        location_text="Berlin, DE",
        country="DE",
        job_url=f"https://acme.test/jobs/{i}",
        posted_at=datetime(2026, 12, 1, tzinfo=timezone.utc),
    )


class FakeCursor:
    def __init__(self) -> None:
        self.rowcount = 0
        self.executemany_calls: list[tuple[str, list]] = []
        self.execute_calls: list[tuple[str, object]] = []

    def executemany(self, sql: str, params) -> None:
        params = list(params)
        self.executemany_calls.append((sql, params))
        self.rowcount = len(params)

    def execute(self, sql: str, params=None):
        self.execute_calls.append((sql, params))
        return self

    def fetchone(self):
        return (0,)

    def fetchall(self):
        return []


class FakeConn:
    def __init__(self, cursor: FakeCursor) -> None:
        self._cursor = cursor
        self.commit_calls = 0
        self.closed = False

    def cursor(self):
        return self._cursor

    def execute(self, sql, params=None):
        return self._cursor.execute(sql, params)

    def commit(self) -> None:
        self.commit_calls += 1

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


def _install_psycopg(monkeypatch, conn: FakeConn) -> dict:
    calls: dict[str, object] = {"connect": 0}

    def connect(dsn, autocommit=True, connect_timeout=None, **kwargs):
        calls["connect"] += 1
        calls["autocommit"] = autocommit
        calls["connect_timeout"] = connect_timeout
        return conn

    module = types.ModuleType("psycopg")
    module.connect = connect
    monkeypatch.setitem(sys.modules, "psycopg", module)
    return calls


def test_connect_timeout_is_set() -> None:
    cursor = FakeCursor()
    conn = FakeConn(cursor)
    mp = pytest.MonkeyPatch()
    calls = _install_psycopg(mp, conn)
    idx = PostgresJobIndex("postgresql://example/test")
    idx._schema_ready = True
    # Force a connection attempt via upsert with no jobs (still inits schema? already ready).
    # Trigger _connect directly:
    with idx._connect() as c:
        assert c is conn
    assert calls["connect_timeout"] == 15
    assert calls["autocommit"] is True
    mp.undo()


def test_upsert_uses_single_connection_and_batches(monkeypatch) -> None:
    cursor = FakeCursor()
    conn = FakeConn(cursor)
    calls = _install_psycopg(monkeypatch, conn)

    idx = PostgresJobIndex("postgresql://example/test")
    idx._schema_ready = True

    jobs = [_job(i) for i in range(600)]
    result = idx.upsert(jobs)

    # Single connection for the whole upsert.
    assert calls["connect"] == 1
    # Insert executemany called in chunks of <= 400.
    insert_calls = [c for c in cursor.executemany_calls if c[0].startswith("INSERT INTO job_index")]
    assert len(insert_calls) == 2
    assert len(insert_calls[0][1]) == 400
    assert len(insert_calls[1][1]) == 200
    # Commit at least once.
    assert conn.commit_calls >= 1
    # Returns aggregated rowcount.
    assert result == 600


def test_upsert_applies_dedupe_jobs(monkeypatch) -> None:
    cursor = FakeCursor()
    conn = FakeConn(cursor)
    _install_psycopg(monkeypatch, conn)

    idx = PostgresJobIndex("postgresql://example/test")
    idx._schema_ready = True

    # Two mirrors of the same posting collapse to one.
    mirror = _job(1)
    direct = _job(1)
    direct.source = "ats_greenhouse"
    direct.job_url = "https://boards.greenhouse.io/acme/jobs/1"
    # make fingerprints match
    assert mirror.fingerprint == direct.fingerprint

    result = idx.upsert([mirror, direct])
    insert_calls = [c for c in cursor.executemany_calls if c[0].startswith("INSERT INTO job_index")]
    assert len(insert_calls) == 1
    assert len(insert_calls[0][1]) == 1
    assert result == 1


def test_upsert_direct_source_cleans_mirrors(monkeypatch) -> None:
    cursor = FakeCursor()
    conn = FakeConn(cursor)
    _install_psycopg(monkeypatch, conn)

    idx = PostgresJobIndex("postgresql://example/test")
    idx._schema_ready = True

    direct = _job(5, source="ats_greenhouse")
    direct.job_url = "https://boards.greenhouse.io/acme/jobs/5"
    idx.upsert([direct])

    delete_calls = [c for c in cursor.executemany_calls if c[0].startswith("DELETE FROM job_index")]
    assert len(delete_calls) == 1
    assert delete_calls[0][1] == [(direct.fingerprint, direct.canonical_url)]


def test_upsert_empty_returns_zero(monkeypatch) -> None:
    cursor = FakeCursor()
    conn = FakeConn(cursor)
    calls = _install_psycopg(monkeypatch, conn)

    idx = PostgresJobIndex("postgresql://example/test")
    idx._schema_ready = True

    assert idx.upsert([]) == 0
    assert calls["connect"] == 0
    assert cursor.executemany_calls == []
