"""Memory guards for the HF DuckDB path and live-refresh single-flight locks."""

from __future__ import annotations

import pytest

from backend.app.services import job_search
from backend.app.services.job_index import InMemoryJobIndex


class _FakeResult:
    def __init__(self, columns: list[str], rows: list[tuple]) -> None:
        self.description = [(name,) for name in columns]
        self._rows = rows

    def fetchall(self) -> list[tuple]:
        return self._rows

    def fetchone(self):
        return self._rows[0] if self._rows else None


class _FakeConnection:
    def __init__(self) -> None:
        self.statements: list[str] = []
        self.params: list[object] = []
        self.closed = False

    def execute(self, sql: str, params=None) -> _FakeResult:
        self.statements.append(sql)
        self.params.append(params)
        if sql.startswith("SELECT job_id, description_text"):
            return _FakeResult(["job_id", "description_text"], [("j1", "Full description")])
        if sql.startswith("SELECT job_id, title"):
            return _FakeResult(list(job_search.HF_INDEX_COLUMNS), [])
        return _FakeResult([], [])

    def close(self) -> None:
        self.closed = True


class _FakeDuckDB:
    def __init__(self) -> None:
        self.connections: list[_FakeConnection] = []

    def connect(self) -> _FakeConnection:
        con = _FakeConnection()
        self.connections.append(con)
        return con


@pytest.fixture
def fake_duckdb(monkeypatch):
    fake = _FakeDuckDB()
    monkeypatch.setattr(job_search, "_hf_duckdb", lambda: fake)
    monkeypatch.setattr(job_search, "_HF_CONN", None)
    monkeypatch.setattr(job_search, "_HF_HTTPFS_LOADED", False)
    monkeypatch.setattr(job_search, "_HF_SECRET_TOKEN", None)
    yield fake
    for con in fake.connections:
        con.close()
    monkeypatch.setattr(job_search, "_HF_CONN", None)
    monkeypatch.setattr(job_search, "_HF_HTTPFS_LOADED", False)


def _statements(fake: _FakeDuckDB) -> list[str]:
    return [sql for con in fake.connections for sql in con.statements]


def test_search_hf_jobs_caps_duckdb_memory_and_threads(fake_duckdb):
    job_search.search_hf_jobs("US", "data_ai", query="python", limit=5)

    statements = _statements(fake_duckdb)
    assert "SET memory_limit = '128MB'" in statements
    assert "SET threads = 1" in statements
    assert "SET preserve_insertion_order = false" in statements
    assert any("INSTALL httpfs" in sql for sql in statements)


def test_search_hf_jobs_projects_explicit_columns(fake_duckdb):
    job_search.search_hf_jobs("US", "data_ai", limit=5)

    select = next(sql for sql in _statements(fake_duckdb) if "read_parquet" in sql and sql.startswith("SELECT"))
    assert "SELECT *" not in select
    for column in job_search.HF_INDEX_COLUMNS:
        assert column in select


def test_hf_connection_and_httpfs_are_reused(fake_duckdb):
    job_search.search_hf_jobs("US", "data_ai", limit=5)
    job_search.search_hf_jobs("US", "general", limit=5)
    job_search.get_hf_job_description("US", "data_ai", "j1")

    assert len(fake_duckdb.connections) == 1
    installs = [sql for sql in _statements(fake_duckdb) if "INSTALL httpfs" in sql]
    assert len(installs) == 1
    pragmas = [sql for sql in _statements(fake_duckdb) if sql.startswith("SET memory_limit")]
    assert len(pragmas) == 1


def test_get_hf_job_description_uses_the_capped_connection(fake_duckdb):
    row = job_search.get_hf_job_description("US", "data_ai", "j1")

    assert row == {"job_id": "j1", "description_text": "Full description", "description": "Full description"}
    statements = _statements(fake_duckdb)
    assert "SET memory_limit = '128MB'" in statements
    assert "SET threads = 1" in statements
    select = next(sql for sql in statements if sql.startswith("SELECT job_id, description_text"))
    assert "SELECT *" not in select


def _request(**overrides) -> "job_search.JobSearchRequest":
    base = dict(roles=["Backend Engineer"], query="backend engineer", tier="free", limit=10)
    base.update(overrides)
    return job_search.JobSearchRequest(**base)


def test_live_query_is_single_flight(monkeypatch):
    calls: list[str] = []

    def fake_feeds(*args, **kwargs):
        calls.append("feeds")
        return [], []

    monkeypatch.setattr(job_search, "fetch_public_feeds", fake_feeds)
    monkeypatch.setattr(job_search, "sync_ats", lambda *a, **k: ([], []))
    monkeypatch.setattr(job_search, "search_hf_jobs", lambda *a, **k: [])
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "1")

    assert job_search._LIVE_QUERY_IN_FLIGHT.acquire(blocking=False)
    try:
        result = job_search.search_jobs(_request(), index=InMemoryJobIndex())
    finally:
        job_search._LIVE_QUERY_IN_FLIGHT.release()

    assert calls == []
    assert result["total"] == 0


def test_hf_fetch_is_single_flight(monkeypatch):
    calls: list[str] = []

    def fake_hf(*args, **kwargs):
        calls.append("hf")
        return []

    monkeypatch.setattr(job_search, "search_hf_jobs", fake_hf)
    monkeypatch.setattr(job_search, "fetch_public_feeds", lambda *a, **k: ([], []))
    monkeypatch.setattr(job_search, "sync_ats", lambda *a, **k: ([], []))
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "0")

    assert job_search._HF_FETCH_IN_FLIGHT.acquire(blocking=False)
    try:
        job_search.search_jobs(_request(), index=InMemoryJobIndex())
    finally:
        job_search._HF_FETCH_IN_FLIGHT.release()

    assert calls == []


def test_live_refresh_env_disables_synchronous_feeds(monkeypatch):
    calls: list[str] = []

    def fake_feeds(*args, **kwargs):
        calls.append("feeds")
        return [], []

    monkeypatch.setattr(job_search, "fetch_public_feeds", fake_feeds)
    monkeypatch.setattr(job_search, "sync_ats", lambda *a, **k: ([], []))
    monkeypatch.setattr(job_search, "search_hf_jobs", lambda *a, **k: [])
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "0")

    job_search.search_jobs(_request(), index=InMemoryJobIndex())

    assert calls == []


def test_hf_fan_out_is_capped(monkeypatch):
    calls: list[tuple[str, str]] = []

    def fake_hf(country, category, **kwargs):
        calls.append((country, category))
        return []

    monkeypatch.setattr(job_search, "search_hf_jobs", fake_hf)
    monkeypatch.setattr(job_search, "fetch_public_feeds", lambda *a, **k: ([], []))
    monkeypatch.setattr(job_search, "sync_ats", lambda *a, **k: ([], []))
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "0")

    job_search.search_jobs(_request(query=None), index=InMemoryJobIndex())

    assert 0 < len(calls) <= job_search.HF_MAX_PARTITION_SCANS
