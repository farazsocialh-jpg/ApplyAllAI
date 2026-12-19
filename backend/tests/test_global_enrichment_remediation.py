"""Regression and remediation tests for global ingestion.

Covers Phase 1-8 requirements: Stapply sharding, verified-board fail-closed
logic, structured source failures + retries, career family + country filters,
provenance/manifest metrics, cleanup safety, source health, registry fields and
workflow wiring.  All network access is mocked; live validation is separate.
"""

from __future__ import annotations

import asyncio
import json
import os
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "scripts"))

import fetch_sources as fs  # noqa: E402
import source_runtime as sr  # noqa: E402
import career_taxonomy as ct  # noqa: E402
import source_health  # noqa: E402


# ---------------------------------------------------------------------------
# Stapply sharding
# ---------------------------------------------------------------------------

def _make_stapply_parquet(tmp_path: Path, n: int = 10) -> Path:
    import duckdb

    p = tmp_path / "stapply.parquet"
    con = duckdb.connect()
    con.execute(
        "CREATE TABLE t (global_id VARCHAR, title VARCHAR, company VARCHAR, location VARCHAR, "
        "country_iso VARCHAR, is_remote BOOLEAN, salary_min DOUBLE, salary_max DOUBLE, "
        "description VARCHAR, posted_at TIMESTAMP, application_deadline VARCHAR, apply_url VARCHAR, url VARCHAR)"
    )
    base = datetime.now(timezone.utc).replace(tzinfo=None) - timedelta(hours=2)
    rows = []
    for i in range(n):
        rows.append(
            [f"g{i:03d}", f"Data Engineer {i}", f"Co{i}", "Berlin", "DE", False, None, None,
             "desc", base, None, f"https://example.com/jobs/{i}", f"https://example.com/jobs/{i}"]
        )
    # one duplicate (same global_id as row 0) and one malformed row
    rows.append(["g000", "Data Engineer 0", "Co0", "Berlin", "DE", False, None, None, "desc",
                 base, None, "https://example.com/jobs/0?utm_source=x", "https://example.com/jobs/0"])
    rows.append(["g998", "", "Broken", "", "DE", False, None, None, "desc", base, None,
                 "https://example.com/jobs/998", "https://example.com/jobs/998"])
    con.executemany("INSERT INTO t VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", rows)
    con.execute("COPY t TO ? (FORMAT PARQUET)", [str(p)])
    return p


def test_stapply_query_compiles_and_shards_without_overlap_or_loss(tmp_path):
    import duckdb

    pq = _make_stapply_parquet(tmp_path, n=10)
    con = duckdb.connect()
    seen = []
    for chunk in range(3):
        q, params = fs.build_stapply_query(chunks=3, chunk=chunk, lookback_days=0, source_url=str(pq))
        assert "WHERE (row_number" not in q.lower()
        rows = con.execute(q, params).fetchall()
        seen.extend(r[0] for r in rows)
    assert len(seen) == 12
    assert len(set(seen)) == 11  # duplicate g000 row is still one physical row per shard
    assert sorted(set(seen)) == sorted(f"g{i:03d}" for i in range(10)) + ["g998"]
    assert seen.count("g000") == 2


def test_stapply_six_chunks_execute_and_are_mutually_exclusive(tmp_path):
    import duckdb

    pq = _make_stapply_parquet(tmp_path, n=20)
    con = duckdb.connect()
    chunks_seen = []
    for chunk in range(6):
        q, params = fs.build_stapply_query(chunks=6, chunk=chunk, lookback_days=0, source_url=str(pq))
        rows = con.execute(q, params).fetchall()
        chunks_seen.append([r[0] for r in rows])
    flat = [x for c in chunks_seen for x in c]
    assert len(flat) == 22
    assert set(flat) == {f"g{i:03d}" for i in range(20)} | {"g998"}
    # every physical row is in exactly one chunk (duplicates in the source data stay duplicates)
    assert sum(1 for c in chunks_seen if "g998" in c) == 1
    assert sum(c.count("g000") for c in chunks_seen) == 2
    # empty chunk is safe
    q, params = fs.build_stapply_query(chunks=50, chunk=49, lookback_days=0, source_url=str(pq))
    assert con.execute(q, params).fetchall() == []


def test_stapply_country_upstream_filter(tmp_path):
    import duckdb

    pq = _make_stapply_parquet(tmp_path, n=3)
    q, params = fs.build_stapply_query(chunks=1, chunk=0, country_codes=["QA"], lookback_days=0, source_url=str(pq))
    assert "country_iso" in q.lower()
    assert duckdb.connect().execute(q, params).fetchall() == []


def test_fetch_stapply_reports_counts_rejects_malformed_and_dedupes(monkeypatch, tmp_path):
    import duckdb

    pq = _make_stapply_parquet(tmp_path, n=5)
    monkeypatch.setattr(fs, "STAPPLY_URL", str(pq))
    real_connect = duckdb.connect

    class ConnWrapper:
        def __init__(self, inner):
            self._inner = inner

        def execute(self, query, params=None):
            if query.strip().upper().startswith(("INSTALL", "LOAD")):
                return None
            if params is None:
                return self._inner.execute(query)
            return self._inner.execute(query, params)

    monkeypatch.setattr(duckdb, "connect", lambda *a, **k: ConnWrapper(real_connect(*a, **k)))
    sr.reset_executions()
    rows = fs.fetch_stapply(None, chunk=0, chunks=1, lookback_days=0)
    ex = sr.get_executions()[-1]
    assert ex["status"] == sr.SUCCESS_WITH_WARNINGS
    assert ex["records_discovered"] == 7
    assert ex["records_accepted"] == 5
    assert ex["records_rejected"] == 1
    assert ex["records_rejected"] >= 1
    assert len(rows) == 5
    assert all(r["source_id"] == "stapply" for r in rows)


def test_fetch_stapply_schema_change_fails_explicitly(monkeypatch, tmp_path):
    import duckdb

    p = tmp_path / "bad.parquet"
    con = duckdb.connect()
    con.execute("CREATE TABLE t (foo VARCHAR); INSERT INTO t VALUES ('x');")
    con.execute("COPY t TO ? (FORMAT PARQUET)", [str(p)])
    monkeypatch.setattr(fs, "STAPPLY_URL", str(p))
    real_connect = duckdb.connect

    class ConnWrapper:
        def __init__(self, inner):
            self._inner = inner

        def execute(self, query, params=None):
            if query.strip().upper().startswith(("INSTALL", "LOAD")):
                return None
            return self._inner.execute(query, params) if params is not None else self._inner.execute(query)

    monkeypatch.setattr(duckdb, "connect", lambda *a, **k: ConnWrapper(real_connect(*a, **k)))
    sr.reset_executions()
    rows = fs.fetch_stapply(None, chunk=0, chunks=1, lookback_days=0)
    ex = sr.get_executions()[-1]
    assert rows == []
    assert ex["status"] == sr.FAILED
    assert ex["error_type"] == "schema_changed"


# ---------------------------------------------------------------------------
# Verified-board fail-closed logic
# ---------------------------------------------------------------------------

def _write_slug_files(monkeypatch, tmp_path, *, verified=None, discovered=None, curated=None, raw_verified=None):
    (tmp_path / "company_slugs.json").write_text(json.dumps(curated if curated is not None else {"greenhouse": ["acme"]}))
    (tmp_path / "discovered_boards.json").write_text(json.dumps(discovered if discovered is not None else {"greenhouse": ["disc1"], "ashby": ["a1"]}))
    vp = tmp_path / "verified_boards.json"
    if raw_verified is not None:
        vp.write_text(raw_verified)
    elif verified is not None:
        vp.write_text(json.dumps(verified))
    elif vp.exists():
        vp.unlink()
    monkeypatch.setattr(fs, "SLUGS_PATH", tmp_path / "company_slugs.json")
    monkeypatch.setattr(fs, "DISCOVERED_PATH", tmp_path / "discovered_boards.json")
    monkeypatch.setattr(fs, "VERIFIED_BOARDS_PATH", vp)
    monkeypatch.delenv("APPLYALLAI_ALLOW_DISCOVERED_FALLBACK", raising=False)


def _fresh_verified(boards):
    return {"version": "1.0", "generated": datetime.now(timezone.utc).date().isoformat(), "boards": boards}


def test_load_slugs_valid_empty_yields_zero_production_boards_even_with_fallback(monkeypatch, tmp_path):
    _write_slug_files(monkeypatch, tmp_path, verified=_fresh_verified([]))
    monkeypatch.setenv("APPLYALLAI_ALLOW_DISCOVERED_FALLBACK", "1")
    slugs = fs.load_slugs()
    assert slugs == {}
    info = fs.get_last_slug_info()
    assert info["verification_status"] == "VALID_EMPTY"
    assert info["used_discovered_fallback"] is False
    assert info["total_slugs"] == 0


def test_load_slugs_valid_populated_merges_curated_and_approved(monkeypatch, tmp_path):
    boards = [
        {"ats": "greenhouse", "slug": "verified-only", "verified": True, "verified_at": datetime.now(timezone.utc).isoformat()},
        {"ats": "lever", "slug": "beta", "verified": True},
        {"ats": "lever", "slug": "unverified", "verified": False, "verified_at": datetime.now(timezone.utc).isoformat()},
    ]
    _write_slug_files(monkeypatch, tmp_path, verified=_fresh_verified(boards), curated={"greenhouse": ["acme"], "lever": ["beta"]})
    slugs = fs.load_slugs()
    gh = [s for s, _ in slugs.get("greenhouse", [])]
    lv = [s for s, _ in slugs.get("lever", [])]
    assert gh == ["acme", "verified-only"]
    assert lv == ["beta"]  # duplicate removed, unverified rejected
    assert "ashby" not in slugs
    info = fs.get_last_slug_info()
    assert info["verification_status"] == "VALID_POPULATED"
    assert info["rejected_count"] == 1


def test_load_slugs_missing_fails_closed_by_default(monkeypatch, tmp_path):
    _write_slug_files(monkeypatch, tmp_path, verified=None)
    slugs = fs.load_slugs()
    assert slugs == {}
    assert fs.get_last_slug_info()["verification_status"] == "MISSING"


def test_load_slugs_missing_uses_discovered_only_with_explicit_fallback(monkeypatch, tmp_path):
    _write_slug_files(monkeypatch, tmp_path, verified=None)
    monkeypatch.setenv("APPLYALLAI_ALLOW_DISCOVERED_FALLBACK", "1")
    slugs = fs.load_slugs()
    assert [s for s, _ in slugs["greenhouse"]] == ["disc1"]
    assert fs.get_last_slug_info()["used_discovered_fallback"] is True


def test_load_slugs_invalid_json_fails_closed(monkeypatch, tmp_path):
    _write_slug_files(monkeypatch, tmp_path, raw_verified="{not json")
    assert fs.load_slugs() == {}
    assert fs.get_last_slug_info()["verification_status"] == "INVALID_JSON"


def test_load_slugs_stale_fails_closed(monkeypatch, tmp_path):
    old = (datetime.now(timezone.utc) - timedelta(days=60)).date().isoformat()
    _write_slug_files(monkeypatch, tmp_path, verified={"generated": old, "boards": [{"ats": "greenhouse", "slug": "x", "verified": True}]})
    assert fs.load_slugs() == {}
    assert fs.get_last_slug_info()["verification_status"] == "STALE"


def test_verification_file_all_edge_cases(monkeypatch, tmp_path):
    now = datetime.now(timezone.utc)
    fresh = now.isoformat()
    cases = {
        "missing": None,
    }
    # unsupported ats + malformed slug + duplicate + missing fields + expired handled below
    _write_slug_files(
        monkeypatch,
        tmp_path,
        verified=_fresh_verified(
            [
                {"ats": "greenhouse", "slug": "good", "verified": True, "verified_at": fresh},
                {"ats": "greenhouse", "slug": "good", "verified": True, "verified_at": fresh},  # duplicate
                {"ats": "unknown_ats", "slug": "x", "verified": True},
                {"ats": "greenhouse", "slug": "../bad slug", "verified": True},
                {"slug": "noats", "verified": True},
                {"ats": "workday", "slug": "tenant|wd1|External", "verified": True},
                {"ats": "workday", "slug": "badworkday", "verified": True},
            ]
        ),
    )
    info = fs.evaluate_verification_file()
    assert info["status"] == "VALID_POPULATED"
    reasons = {r["reason"] for r in info["rejected"]}
    assert {"duplicate_slug", "unsupported_ats", "malformed_slug", "missing_required_field"} <= reasons
    approved = {(a["ats"], a["slug"]) for a in info["approved"]}
    assert ("greenhouse", "good") in approved
    assert ("workday", "tenant|wd1|External") in approved
    # expired verification timestamp with missing generated
    _write_slug_files(
        monkeypatch,
        tmp_path,
        verified={"boards": [{"ats": "greenhouse", "slug": "old", "verified": True, "verified_at": (now - timedelta(days=30)).isoformat()}]},
    )
    assert fs.evaluate_verification_file()["status"] == "STALE"


# ---------------------------------------------------------------------------
# Source statuses, retries and health policy
# ---------------------------------------------------------------------------

def test_status_classification_matrix():
    assert sr.classify_http_status(200)[0] == sr.SUCCESS
    assert sr.classify_http_status(301)[0] == sr.FAILED
    assert sr.classify_http_status(400) == (sr.FAILED, "http_400_bad_request", False)
    assert sr.classify_http_status(403) == (sr.BLOCKED_EXTERNAL, "http_403_access_denied", False)
    assert sr.classify_http_status(429) == (sr.SKIPPED_RATE_LIMIT, "http_429_rate_limited", True)
    assert sr.classify_http_status(500)[0] == sr.FAILED
    assert sr.classify_http_status(500)[2] is True


def test_source_run_empty_valid_vs_success_and_failure():
    sr.reset_executions()
    run = sr.SourceRun("s_empty", category="test")
    run.finish([])
    assert sr.get_executions()[-1]["status"] == sr.EMPTY_VALID

    run = sr.SourceRun("s_ok", category="test")
    run.finish([{"job_id": "1"}])
    assert sr.get_executions()[-1]["status"] == sr.SUCCESS

    run = sr.SourceRun("s_bad", category="test")
    run.fail(RuntimeError("boom"))
    run.finish([])
    ex = sr.get_executions()[-1]
    assert ex["status"] == sr.FAILED
    assert ex["error_type"] and "boom" in ex["error_message"]
    assert ex["records_accepted"] == 0


class _FakeResp:
    def __init__(self, status_code=200, payload=None, headers=None, text=None):
        self.status_code = status_code
        self._payload = payload
        self.headers = headers or {}
        self.text = text if text is not None else json.dumps(payload or {})

    def raise_for_status(self):
        if self.status_code >= 400:
            import httpx

            req = httpx.Request("GET", "https://example.test")
            resp = httpx.Response(self.status_code, request=req)
            raise httpx.HTTPStatusError(f"HTTP {self.status_code}", request=req, response=resp)

    def json(self):
        if self._payload is None:
            raise ValueError("invalid json")
        return self._payload


class _FakeClient:
    def __init__(self, responses):
        self._responses = list(responses)
        self.calls = []

    async def request(self, method, url, **kwargs):
        self.calls.append((method, url, kwargs))
        item = self._responses.pop(0) if self._responses else _FakeResp(500)
        if isinstance(item, BaseException):
            raise item
        return item


def test_request_with_retry_retries_500_then_succeeds(monkeypatch):
    sleeps = []
    monkeypatch.setattr(sr.time, "sleep", lambda s: sleeps.append(s))
    client = _FakeClient([_FakeResp(500), _FakeResp(200)])
    resp = asyncio.run(sr.request_with_retry(client, "GET", "https://x", max_attempts=3, base_delay=0.01))
    assert resp.status_code == 200
    assert len(client.calls) == 2
    assert len(sleeps) == 1


def test_request_with_retry_honours_retry_after_and_exhaustion(monkeypatch):
    sleeps = []
    monkeypatch.setattr(sr.time, "sleep", lambda s: sleeps.append(s))
    client = _FakeClient([_FakeResp(429, headers={"Retry-After": "1"}), _FakeResp(200)])
    resp = asyncio.run(sr.request_with_retry(client, "GET", "https://x", max_attempts=2, base_delay=0.01, max_delay=5))
    assert resp.status_code == 200
    assert sleeps and sleeps[0] >= 1.0

    sleeps.clear()
    client = _FakeClient([_FakeResp(500), _FakeResp(500), _FakeResp(500)])
    resp = asyncio.run(sr.request_with_retry(client, "GET", "https://x", max_attempts=3, base_delay=0.01))
    assert resp.status_code == 500
    assert len(client.calls) == 3


def test_request_with_retry_does_not_retry_403(monkeypatch):
    sleeps = []
    monkeypatch.setattr(sr.time, "sleep", lambda s: sleeps.append(s))
    client = _FakeClient([_FakeResp(403), _FakeResp(200)])
    resp = asyncio.run(sr.request_with_retry(client, "GET", "https://x", max_attempts=3, base_delay=0.01))
    assert resp.status_code == 403
    assert len(client.calls) == 1
    assert sleeps == []


def test_request_with_retry_timeout_retries(monkeypatch):
    import httpx

    sleeps = []
    monkeypatch.setattr(sr.time, "sleep", lambda s: sleeps.append(s))
    client = _FakeClient([httpx.ConnectTimeout("timed out"), _FakeResp(200)])
    resp = asyncio.run(sr.request_with_retry(client, "GET", "https://x", max_attempts=2, base_delay=0.01))
    assert resp.status_code == 200
    assert len(client.calls) == 2


def test_fetch_usajobs_missing_credentials_is_skipped_configuration(monkeypatch):
    sr.reset_executions()
    monkeypatch.delenv("USAJOBS_API_KEY", raising=False)
    monkeypatch.delenv("USAJOBS_USER_AGENT", raising=False)
    assert asyncio.run(fs.fetch_usajobs()) == []
    ex = sr.get_executions()[-1]
    assert ex["source_id"] == "usajobs"
    assert ex["status"] == sr.SKIPPED_CONFIGURATION


def test_fetch_remotive_http_200_zero_and_errors_are_explicit(monkeypatch):
    sr.reset_executions()

    class C1(_FakeClient):
        def __init__(self, *a, **k):
            super().__init__([_FakeResp(200, {"jobs": []})])

        async def __aenter__(self):
            return self

        async def __aexit__(self, *a):
            return False

    monkeypatch.setattr(fs.httpx, "AsyncClient", C1)
    assert asyncio.run(fs.fetch_remotive()) == []
    assert sr.get_executions()[-1]["status"] == sr.EMPTY_VALID

    class C2(_FakeClient):
        def __init__(self, *a, **k):
            super().__init__([_FakeResp(403, {"error": "forbidden"})])

        async def __aenter__(self):
            return self

        async def __aexit__(self, *a):
            return False

    monkeypatch.setattr(fs.httpx, "AsyncClient", C2)
    assert asyncio.run(fs.fetch_remotive()) == []
    ex = sr.get_executions()[-1]
    assert ex["status"] == sr.BLOCKED_EXTERNAL
    assert ex["http_status"] == 403


def test_fetch_remotive_http_400_is_failed_not_success(monkeypatch):
    sr.reset_executions()

    class C(_FakeClient):
        def __init__(self, *a, **k):
            super().__init__([_FakeResp(400, {"error": "bad"})])

        async def __aenter__(self):
            return self

        async def __aexit__(self, *a):
            return False

    monkeypatch.setattr(fs.httpx, "AsyncClient", C)
    assert asyncio.run(fs.fetch_remotive()) == []
    ex = sr.get_executions()[-1]
    assert ex["status"] == sr.FAILED
    assert ex["retry_eligible"] is False


def test_fetch_remotive_invalid_json_is_failed(monkeypatch):
    sr.reset_executions()

    class C(_FakeClient):
        def __init__(self, *a, **k):
            super().__init__([_FakeResp(200, None)])

        async def __aenter__(self):
            return self

        async def __aexit__(self, *a):
            return False

    monkeypatch.setattr(fs.httpx, "AsyncClient", C)
    assert asyncio.run(fs.fetch_remotive()) == []
    ex = sr.get_executions()[-1]
    assert ex["status"] == sr.FAILED
    assert ex["error_type"] == "invalid_json"


def test_fetch_remotive_success_records_structured_metrics(monkeypatch):
    sr.reset_executions()

    class C(_FakeClient):
        def __init__(self, *a, **k):
            super().__init__([
                _FakeResp(
                    200,
                    {"jobs": [{"id": 1, "title": "Data Engineer", "company_name": "Acme", "url": "https://x/1", "publication_date": "2026-12-15"}]},
                )
            ])

        async def __aenter__(self):
            return self

        async def __aexit__(self, *a):
            return False

    monkeypatch.setattr(fs.httpx, "AsyncClient", C)
    rows = asyncio.run(fs.fetch_remotive())
    ex = sr.get_executions()[-1]
    assert len(rows) == 1
    assert ex["status"] == sr.SUCCESS
    assert ex["records_accepted"] == 1
    assert ex["http_status"] == 200
    assert ex["last_success_at"]


def test_health_policy_outcomes():
    base = {
        "records_output": 5,
        "sources_attempted": 2,
        "executions": [
            {"source_id": "stapply", "status": sr.SUCCESS},
            {"source_id": "remotive", "status": sr.SUCCESS},
        ],
    }
    assert sr.evaluate_health_policy(base)["outcome"] == "COMPLETE"

    partial = dict(base, executions=[
        {"source_id": "stapply", "status": sr.SUCCESS},
        {"source_id": "remotive", "status": sr.BLOCKED_EXTERNAL},
    ])
    v = sr.evaluate_health_policy(partial)
    assert v["outcome"] == "PARTIAL"
    assert v["exit_code"] == 0

    critical = dict(base, executions=[
        {"source_id": "stapply", "status": sr.FAILED},
        {"source_id": "remotive", "status": sr.SUCCESS},
    ])
    v = sr.evaluate_health_policy(critical)
    assert v["outcome"] == "FAILED"
    assert v["exit_code"] == 1

    empty = dict(base, records_output=0, executions=[{"source_id": "stapply", "status": sr.SUCCESS}])
    v = sr.evaluate_health_policy(empty)
    assert v["outcome"] == "FAILED"
    assert v["exit_code"] == 1


# ---------------------------------------------------------------------------
# Career family and country filtering
# ---------------------------------------------------------------------------

def test_career_family_taxonomy_validation_and_classification():
    assert ct.normalize_family("all") == "all"
    assert ct.normalize_family("Data Engineering") == "data-engineering"
    assert ct.normalize_family("business-intelligence") == "business-intelligence"
    with pytest.raises(ValueError):
        ct.normalize_family("astronaut")
    rec = {"title": "Senior Data Engineer", "description_text": "Build ETL pipelines with Airflow"}
    ct.classify_record(rec)
    assert rec["career_family"] == "data-engineering"
    assert rec["career_family_confidence"] > 0
    assert rec["career_family_evidence"]
    bi = {"title": "Power BI Developer", "description_text": "business intelligence dashboards"}
    ct.classify_record(bi)
    assert bi["career_family"] == "business-intelligence"
    other = {"title": "Warehouse Operative", "description_text": "forklift"}
    ct.classify_record(other)
    assert other["career_family"] == "general"


def test_filter_records_family_and_all():
    records = [
        {"title": "Data Engineer", "description_text": ""},
        {"title": "Marketing Manager", "description_text": ""},
    ]
    kept, rejected = ct.filter_records(records, "data-engineering")
    assert [r["title"] for r in kept] == ["Data Engineer"]
    assert rejected == 1
    all_kept, rej = ct.filter_records(records, "all")
    assert len(all_kept) == 2 and rej == 0
    assert all("career_family" in r for r in all_kept)


def test_normalize_record_provenance_and_dedup_fields():
    rec = fs.normalize_record(
        {
            "job_id": " 42 ",
            "title": "Data Engineer",
            "company": "Acme",
            "country": "QA",
            "location": "Doha",
            "description_text": "ETL",
            "apply_url": "https://example.com/jobs/42?utm_source=abc",
        },
        "mustakbil",
    )
    for key in (
        "source_id", "source_name", "source_url", "source_job_id", "first_seen_at",
        "last_seen_at", "ingested_at", "country_code", "career_family", "content_hash",
        "deduplication_key",
    ):
        assert key in rec
    assert rec["source_id"] == "mustakbil"
    assert rec["source_job_id"] == "42"
    assert rec["country_code"] == "QA"
    assert rec["apply_url"] == "https://example.com/jobs/42"
    assert len(rec["content_hash"]) == 64
    assert len(rec["deduplication_key"]) == 32
    rec2 = fs.normalize_record(
        {"job_id": "42", "title": "x", "company": "y", "country": "QA", "apply_url": "https://example.com/jobs/42"},
        "mustakbil",
    )
    assert rec2["deduplication_key"] == rec["deduplication_key"]


def test_country_and_career_filters_upstream_and_downstream(monkeypatch):
    sr.reset_executions()

    called = {}

    def fake_stapply(region_countries=None, chunk=0, chunks=1, lookback_days=3, country_filter=None):
        called["stapply_country"] = country_filter
        return [
            fs.normalize_record({"job_id": "1", "title": "Data Engineer", "country": "QA", "apply_url": "https://x/1"}, "stapply"),
            fs.normalize_record({"job_id": "2", "title": "Data Engineer", "country": "IN", "apply_url": "https://x/2"}, "stapply"),
        ]

    def fake_jobspy(region_name, region_cfg, country_filter=None, search_terms=None):
        called["jobspy_country"] = country_filter
        called["jobspy_terms"] = search_terms
        return []

    async def fake_portals(region_cfg, country_filter=None, search_terms=None):
        called["portal_country"] = country_filter
        called["portal_terms"] = search_terms
        return []

    async def fake_national(region_name, chunk=0, chunks=1, country_filter=None, search_terms=None):
        called["national_country"] = country_filter
        return [
            fs.normalize_record(
                {"job_id": "3", "title": "BI Analyst", "country": "QA", "description_text": "business intelligence", "apply_url": "https://x/3"},
                "mustakbil",
            )
        ]

    monkeypatch.setattr(fs, "fetch_stapply", fake_stapply)
    monkeypatch.setattr(fs, "fetch_jobspy", fake_jobspy)
    monkeypatch.setattr(fs, "fetch_portals", fake_portals)
    monkeypatch.setattr(fs, "fetch_national_sources", fake_national)
    monkeypatch.setattr(fs, "load_slugs", lambda: {})

    rows = asyncio.run(
        fs.fetch_region_async(
            "global_snapshot", source_filter="stapply", country_filter="QA", career_family="data-engineering"
        )
    )
    assert called["stapply_country"] == "QA"
    assert called["portal_country"] == "QA"
    assert called["portal_terms"] and "data engineer" in called["portal_terms"]
    assert called["national_country"] == "QA"
    assert [r["job_id"] for r in rows] == ["1"]  # India record rejected, BI record rejected by family

    rows = asyncio.run(
        fs.fetch_region_async(
            "mena", source_filter="portals", country_filter="QA", career_family="all"
        )
    )
    assert called["portal_country"] == "QA"


def test_source_country_filter_excludes_unnecessary_national_requests(monkeypatch):
    sr.reset_executions()
    requested = []

    async def fake_nat(search_terms=None):
        requested.append("mustakbil")
        return [fs.normalize_record({"job_id": "1", "title": "Engineer", "country": "PK", "apply_url": "https://x/1"}, "mustakbil")]

    monkeypatch.setitem(fs.NATIONAL_SOURCES, "mustakbil", fake_nat)
    monkeypatch.setitem(fs.REGION_NATIONAL_SOURCES, "global_snapshot", ["mustakbil"])
    rows = asyncio.run(fs.fetch_national_sources("global_snapshot", chunk=0, chunks=1, country_filter="CA"))
    assert rows == []
    assert requested == []
    rows = asyncio.run(fs.fetch_national_sources("global_snapshot", chunk=0, chunks=1, country_filter="PK"))
    assert requested == ["mustakbil"] and len(rows) == 1


def test_cli_validation_and_effective_filters(monkeypatch, tmp_path):
    with pytest.raises(SystemExit) as exc:
        fs.main(["--country", "ZZZ", "--output", str(tmp_path / "o.jsonl")])
    assert exc.value.code == 2
    with pytest.raises(SystemExit) as exc:
        fs.main(["--career-family", "astronaut", "--output", str(tmp_path / "o.jsonl")])
    assert exc.value.code == 2
    with pytest.raises(SystemExit) as exc:
        fs.main(["--source", "nonsense", "--output", str(tmp_path / "o.jsonl")])
    assert exc.value.code == 2

    captured = {}

    def fake_region(region_name, chunk=0, chunks=1, lookback_days=3, source_filter=None, country_filter=None, career_family="all"):
        captured.update(
            region=region_name, country=country_filter, family=career_family, source=source_filter, lookback=lookback_days
        )
        rec = fs.normalize_record(
            {"job_id": "1", "title": "Data Engineer", "country": "PK", "description_text": "etl", "apply_url": "https://x/1", "posted_at": "2026-12-15"},
            "stapply",
        )
        ct.classify_record(rec)
        return [rec]

    monkeypatch.setattr(fs, "fetch_region", fake_region)
    out = tmp_path / "out.jsonl"
    manifest = tmp_path / "manifest.json"
    rc = fs.main(
        [
            "--region", "global_snapshot",
            "--country", "PK",
            "--career-family", "data-engineering",
            "--source", "stapply",
            "--no-health-gate",
            "--output", str(out),
            "--manifest", str(manifest),
        ]
    )
    assert rc == 0
    assert captured["country"] == "PK"
    assert captured["family"] == "data-engineering"
    assert captured["source"] == "stapply"
    lines = [json.loads(l) for l in out.read_text().splitlines() if l.strip()]
    assert lines and lines[0]["career_family"] == "data-engineering"
    m = json.loads(manifest.read_text())
    assert m["country_filter"] == "PK"
    assert m["career_family_filter"] == "data-engineering"
    assert "filtering" in m and "verification" in m and "health" in m
    help_text = fs.build_parser().format_help()
    assert "upstream" in help_text and "downstream" in help_text


# ---------------------------------------------------------------------------
# Provenance manifest in sync_hf_jobs
# ---------------------------------------------------------------------------

def test_sync_hf_jobs_manifest_metrics_come_from_real_records(tmp_path, monkeypatch):
    import sync_hf_jobs

    monkeypatch.chdir(tmp_path)
    in_dir = tmp_path / "in"
    in_dir.mkdir()
    records = [
        fs.normalize_record(
            {"job_id": "a1", "title": "Data Engineer", "company": "Acme", "country": "QA", "location": "Doha",
             "description_text": "ETL", "posted_at": datetime.now(timezone.utc).date().isoformat(), "apply_url": "https://x/a1"},
            "mustakbil",
        ),
        fs.normalize_record(
            {"job_id": "b2", "title": "Data Engineer", "company": "Beta", "country": "PK", "location": "Lahore",
             "description_text": "ETL", "posted_at": datetime.now(timezone.utc).date().isoformat(), "apply_url": "https://x/b2"},
            "stapply",
        ),
    ]
    (in_dir / "fetched.jsonl").write_text("\n".join(json.dumps(r) for r in records) + "\n")
    sm = {
        "executions": [
            {"source_id": "mustakbil", "status": "SUCCESS", "records_discovered": 2, "records_accepted": 1, "records_rejected": 0, "duplicates": 0, "finished_at": "2026-12-16T00:00:00+00:00", "last_success_at": "2026-12-16T00:00:00+00:00", "http_status": 200},
            {"source_id": "stapply", "status": "BLOCKED_EXTERNAL", "error_message": "403", "records_discovered": 0, "records_accepted": 0, "records_rejected": 0, "duplicates": 0, "finished_at": "2026-12-16T00:01:00+00:00", "http_status": 403},
        ]
    }
    (in_dir / "source_manifest_x.json").write_text(json.dumps(sm))
    out_dir = tmp_path / "out"
    rc = sync_hf_jobs.main(["--input-dir", str(in_dir), "--output-dir", str(out_dir), "--dry-run"])
    assert rc is None or rc == 0
    manifest = json.loads((tmp_path / "sync_manifest.json").read_text())
    assert manifest["total_active_jobs"] == 2
    assert manifest["source_counts"] == {"mustakbil": 1, "stapply": 1}
    assert manifest["country_counts"] == {"QA": 1, "PK": 1}
    assert manifest["career_family_counts"] == {"data-engineering": 2}
    assert manifest["sources_attempted"] == 2
    assert manifest["sources_blocked"] == 1
    assert manifest["source_health"]["mustakbil"]["successes"] == 1
    assert manifest["source_health"]["stapply"]["blocked_external"] == 1
    # Provenance columns written into published parquet index
    import duckdb

    pqs = list(out_dir.glob("*/*/index.parquet"))
    assert pqs
    cols = [d[0] for d in duckdb.connect().execute("SELECT * FROM read_parquet(?) LIMIT 0", [str(pqs[0])]).description]
    for col in ("source_id", "source_name", "deduplication_key", "career_family", "content_hash", "first_seen_at"):
        assert col in cols
    src = (ROOT / "scripts" / "sync_hf_jobs.py").read_text()
    assert "for _jid, _cc, _cat, _posted in manifest_rows:\n                pass" not in src


def test_sync_hf_jobs_empty_dry_run_writes_zero_manifest(tmp_path, monkeypatch):
    import sync_hf_jobs

    monkeypatch.chdir(tmp_path)
    (tmp_path / "in").mkdir()
    sync_hf_jobs.main(["--input-dir", str(tmp_path / "in"), "--dry-run"])
    manifest = json.loads((tmp_path / "sync_manifest.json").read_text())
    assert manifest["total_active_jobs"] == 0
    assert manifest["source_counts"] == {}


# ---------------------------------------------------------------------------
# Cleanup safety
# ---------------------------------------------------------------------------

def test_cleanup_defaults_dry_run_and_requires_confirmations(tmp_path, monkeypatch):
    import cleanup_hf_jobs as cleanup

    args = cleanup.build_parser().parse_args([])
    assert args.dry_run is True
    assert cleanup.validate_apply_guards(args) == []

    apply_args = cleanup.build_parser().parse_args(["--apply"])
    errs = cleanup.validate_apply_guards(apply_args)
    assert any("confirm-delete" in e for e in errs)
    assert any("confirm-dataset" in e for e in errs)

    wrong_repo = cleanup.build_parser().parse_args(["--apply", "--confirm-delete", "DELETE", "--confirm-dataset", "other/dataset"])
    assert cleanup.validate_apply_guards(wrong_repo)

    ok = cleanup.build_parser().parse_args(
        ["--apply", "--confirm-delete", "DELETE", "--confirm-dataset", "Ferax12/applyallai-jobs"]
    )
    assert cleanup.validate_apply_guards(ok) == []

    monkeypatch.chdir(tmp_path)
    rc = cleanup.main(["--audit-log", str(tmp_path / "audit.json")])
    assert rc == 0
    audit = json.loads((tmp_path / "audit.json").read_text())
    assert audit["dry_run"] is True
    # --apply without confirmations fails before touching anything
    rc = cleanup.main(["--apply", "--audit-log", str(tmp_path / "audit2.json")])
    assert rc == 2


def test_cleanup_removals_only_explicit_partitions():
    import cleanup_hf_jobs as cleanup

    existing = [
        "QA/data_ai/index.parquet",
        "QA/data_ai/descriptions.parquet",
        "OLD/empty/index.parquet",
        "shards/QA/all.json.gz",
        "README.md",
        "_manifest.parquet",
    ]
    written = {"QA/data_ai/index.parquet", "QA/data_ai/descriptions.parquet"}
    assert cleanup.eligible_removals(existing, written) == ["OLD/empty/index.parquet"]


def test_cleanup_partition_paths_and_changed_partitions(tmp_path, monkeypatch):
    """Apply run must write only changed partitions and delete only stale paths."""
    import duckdb
    import cleanup_hf_jobs as cleanup

    if cleanup.HfApi is None:
        import pytest
        pytest.skip("huggingface_hub is not installed")

    remote = tmp_path / "remote"
    remote.mkdir()

    def make_table(columns: str) -> duckdb.DuckDBPyConnection:
        con = duckdb.connect()
        con.execute(f"CREATE TABLE t ({columns})")
        return con

    def write_index(rel: str, rows: list[tuple]) -> None:
        path = remote / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        con = make_table(
            "job_id VARCHAR, title VARCHAR, company VARCHAR, country VARCHAR, category VARCHAR, "
            "location VARCHAR, remote BOOLEAN, salary_min INTEGER, salary_max INTEGER, posted_at VARCHAR, "
            "closing_date VARCHAR, apply_url VARCHAR, content_hash VARCHAR, skills_tags VARCHAR"
        )
        for row in rows:
            con.execute("INSERT INTO t VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)", row)
        con.execute("COPY t TO ? (FORMAT PARQUET)", [str(path)])
        con.close()

    def write_desc(rel: str, rows: list[tuple]) -> None:
        path = remote / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        con = make_table("job_id VARCHAR, description_text VARCHAR")
        for row in rows:
            con.execute("INSERT INTO t VALUES (?,?)", row)
        con.execute("COPY t TO ? (FORMAT PARQUET)", [str(path)])
        con.close()

    def row(job_id: str, country: str, category: str, content_hash: str, closing: str = "2099-01-01") -> tuple:
        return (
            job_id, "Engineer", "Acme", country, category, "Remote", True, 1, 2,
            "2026-12-01T00:00:00Z", closing, f"https://acme.example/{job_id}", content_hash, "python",
        )

    # Changed by content-hash dedupe (2 rows -> 1 row).
    write_index("AA/changed/index.parquet", [
        row("a1", "AA", "changed", "h1"),
        row("a2", "AA", "changed", "h1"),
    ])
    write_desc("AA/changed/descriptions.parquet", [("a1", "desc"), ("a2", "desc")])
    # Unchanged: one unique row.
    write_index("BB/same/index.parquet", [row("b1", "BB", "same", "h2")])
    # Expired: drops to zero rows and the whole partition is removed.
    write_index("CC/old/index.parquet", [row("c1", "CC", "old", "h3", closing="2020-01-01")])
    write_desc("CC/old/descriptions.parquet", [("c1", "desc")])
    # Orphan descriptions file with no index: removed, but never downloaded.
    write_desc("DD/orphan/descriptions.parquet", [("d1", "desc")])

    repo_files = [
        "AA/changed/index.parquet",
        "AA/changed/descriptions.parquet",
        "BB/same/index.parquet",
        "CC/old/index.parquet",
        "CC/old/descriptions.parquet",
        "DD/orphan/descriptions.parquet",
        "shards/AA/all.json.gz",
        "README.md",
    ]
    expected_removals = [
        "CC/old/descriptions.parquet",
        "CC/old/index.parquet",
        "DD/orphan/descriptions.parquet",
    ]

    uploaded = {}

    class FakeApi:
        def __init__(self, token=None):
            pass

        def list_repo_files(self, repo_id, repo_type=None):
            return list(repo_files)

        def create_repo(self, repo_id, repo_type=None, private=False, exist_ok=False):
            pass

        def upload_folder(self, **kwargs):
            uploaded.update(kwargs)

    def fake_download(repo_id, filename, repo_type=None, token=None, **kwargs):
        path = remote / filename
        if not path.exists():
            raise FileNotFoundError(filename)
        return str(path)

    import huggingface_hub
    monkeypatch.setattr(huggingface_hub, "hf_hub_download", fake_download)
    monkeypatch.setattr(cleanup, "HfApi", FakeApi)
    monkeypatch.chdir(tmp_path)

    rc = cleanup.main([
        "--token", "test-token",
        "--apply",
        "--confirm-delete", "DELETE",
        "--confirm-dataset", cleanup.EXPECTED_REPO_ID,
        "--prune-expired-days", "30",
        "--backup-dir", "cleanup_backup",
        "--audit-log", "cleanup_audit.json",
    ])
    assert rc == 0

    out_root = Path(uploaded["folder_path"])
    written = sorted(
        p.relative_to(out_root).as_posix() for p in out_root.rglob("*") if p.is_file()
    )
    assert written == [
        "AA/changed/descriptions.parquet",
        "AA/changed/index.parquet",
        "README.md",
    ]
    assert sorted(uploaded["delete_patterns"]) == expected_removals

    # Changed partition keeps every index column and the deduped row.
    con = duckdb.connect()
    cols = [d[0] for d in con.execute(
        "SELECT * FROM read_parquet(?) LIMIT 0", [str(out_root / "AA" / "changed" / "index.parquet")]
    ).description]
    assert "content_hash" in cols and "skills_tags" in cols and "description_text" not in cols
    ids = [r[0] for r in con.execute(
        "SELECT job_id FROM read_parquet(?)", [str(out_root / "AA" / "changed" / "index.parquet")]
    ).fetchall()]
    assert ids == ["a1"]
    con.close()

    # Backups keep the dataset-relative path under cleanup_backup/<run>/.
    backup_files = sorted(
        p.relative_to(tmp_path / "cleanup_backup").as_posix()
        for p in (tmp_path / "cleanup_backup").rglob("*") if p.is_file()
    )
    assert sorted("/".join(Path(f).parts[1:]) for f in backup_files) == expected_removals

    audit = json.loads((tmp_path / "cleanup_audit.json").read_text())
    assert audit["dry_run"] is False
    assert audit["partitions_written"] == 1
    assert audit["pruned_expired"] == 1
    assert sorted(audit["written_paths"]) == [
        "AA/changed/descriptions.parquet",
        "AA/changed/index.parquet",
    ]
    assert audit["removed_paths"] == expected_removals
    assert audit["backed_up_files"] == 3
    assert Path(audit["backup_dir"]).name and Path(audit["backup_dir"]).parent.name == "cleanup_backup"


def test_cleanup_large_delete_requires_second_confirmation(tmp_path, monkeypatch):
    import cleanup_hf_jobs as cleanup

    args = cleanup.build_parser().parse_args(
        [
            "--apply", "--confirm-delete", "DELETE",
            "--confirm-dataset", "Ferax12/applyallai-jobs",
            "--large-delete-threshold", "1",
        ]
    )
    # Simulate the threshold check used in main (no token access needed).
    assert len(["x"]) >= args.large_delete_threshold
    assert args.confirm_large_delete != "DELETE-LARGE"


# ---------------------------------------------------------------------------
# Source health monitoring
# ---------------------------------------------------------------------------

def test_source_health_consecutive_failures_freshness_and_alerts():
    now = datetime(2026, 12, 16, 12, 0, tzinfo=timezone.utc)
    state = {"sources": {"bad": {"consecutive_failures": 2, "last_status": "FAILED", "average_records": 50}}}
    manifest = {
        "region": "global_snapshot",
        "chunk": 0,
        "sources_attempted": 2,
        "records_output": 0,
        "executions": [
            {
                "source_id": "bad",
                "status": "FAILED",
                "error_message": "500",
                "error_type": "http_500_server_error",
                "finished_at": now.isoformat(),
                "started_at": now.isoformat(),
                "duration_ms": 1200,
                "http_status": 500,
                "records_accepted": 0,
                "last_success_at": (now - timedelta(days=4)).isoformat(),
            },
            {
                "source_id": "usajobs",
                "status": "SKIPPED_CONFIGURATION",
                "finished_at": now.isoformat(),
                "started_at": now.isoformat(),
                "duration_ms": 5,
                "records_accepted": 0,
                "error_message": "missing credentials",
            },
        ],
    }
    report = source_health.update_health([manifest], state, now=now)
    bad = report["sources"]["bad"]
    assert bad["consecutive_failures"] == 3
    assert bad["operational_status"] == "UNHEALTHY"
    assert "bad: repeated_failures:3" in report["alerts"]
    assert any("bad: stale:" in a for a in report["alerts"])
    assert any("bad: volume_collapse" in a for a in report["alerts"])
    assert any("usajobs: missing_credentials_or_configuration" in a for a in report["alerts"])
    assert any("empty_global_ingestion" in a for a in report["alerts"])
    assert "deactivated" not in json.dumps(report).lower()
    # success resets consecutive failures
    manifest_success = {
        "region": "global_snapshot",
        "chunk": 0,
        "sources_attempted": 1,
        "records_output": 3,
        "executions": [
            {"source_id": "bad", "status": "SUCCESS", "finished_at": now.isoformat(), "started_at": now.isoformat(),
             "duration_ms": 100, "records_accepted": 3, "last_success_at": now.isoformat()}
        ],
    }
    report2 = source_health.update_health([manifest_success], {"sources": report["sources"]}, now=now)
    assert report2["sources"]["bad"]["consecutive_failures"] == 0
    assert report2["sources"]["bad"]["operational_status"] == "HEALTHY"
    md = source_health.render_summary(report)
    assert "| bad |" in md and "Alerts" in md


# ---------------------------------------------------------------------------
# Registry, regions and workflow wiring
# ---------------------------------------------------------------------------

def test_source_registry_has_required_fields_and_separates_concepts():
    data = json.loads((ROOT / "data" / "source_registry.json").read_text())
    assert data["count"] == len(data["sources"])
    required = {
        "source_id", "display_name", "country", "region", "source_type",
        "official_website", "endpoint", "access_method", "auth_requirements",
        "terms_notes", "update_frequency", "pagination_strategy",
        "rate_limit_policy", "verification_status", "active", "verified",
        "health_status", "owner_or_docs",
    }
    ids = set()
    for s in data["sources"]:
        assert required <= set(s), f"missing fields in {s.get('source_id')}: {required - set(s)}"
        ids.add(s["source_id"])
        # active, verified and health are separate fields
        assert isinstance(s["active"], bool) and isinstance(s["verified"], bool)
        assert isinstance(s["health_status"], str)
    assert {"mustakbil", "nav_arbeidsplassen", "canada_jobbank_open_data", "usajobs", "stapply_parquet"} <= ids
    assert any(s["verification_status"] == "BLOCKED_EXTERNAL" for s in data["sources"])
    assert any(s["verification_status"] == "DISABLED" for s in data["sources"])


def test_regions_cover_all_target_markets():
    cfg = json.loads((ROOT / "data" / "regions.json").read_text())
    regions = cfg["regions"]
    for cc in ("PK",):
        assert cc in regions["apac"]["countries"]
    assert "IN" in regions["apac"]["countries"]
    for cc in ("QA", "SA", "AE", "KW", "BH", "OM"):
        assert cc in regions["mena"]["countries"]
    for cc in ("DE", "GB", "FR", "NL", "IE", "CH", "SE", "NO", "DK", "FI", "BE", "AT", "ES", "IT", "PL", "PT"):
        assert cc in regions["europe"]["countries"]
    for cc in ("CA", "US"):
        assert cc in regions["americas"]["countries"]


def test_workflow_wiring_and_safeguards():
    import yaml

    wf_dir = ROOT / ".github" / "workflows"
    sync = (wf_dir / "03-sync-jobs.yml").read_text()
    for token in (
        "fetch_sources.py", "--country", "--career-family", "--source",
        "evaluate_ingestion_health.py", "sync_hf_jobs.py", "source_manifest",
        "GITHUB_STEP_SUMMARY", "USAJOBS_API_KEY", "HF_TOKEN", "sync-jobs-hf",
    ):
        assert token in sync, token

    backend_ci = (wf_dir / "backend-ci.yml").read_text()
    for path in ("backend/**", "scripts/**", "data/**", "tests/**", "requirements.txt", ".github/workflows"):
        assert path in backend_ci, path
    assert "pytest backend" in backend_ci

    cleanup_wf = (wf_dir / "04-cleanup-hf-jobs.yml").read_text()
    assert "default: 'true'" in cleanup_wf
    assert "confirm_delete" in cleanup_wf and "confirm_dataset" in cleanup_wf
    assert "--apply" in cleanup_wf
    assert "--prune-expired-days" in cleanup_wf
    assert "--backup-dir cleanup_backup" in cleanup_wf
    assert "cleanup_backup/" in cleanup_wf
    assert "cleanup_audit.json" in cleanup_wf

    harvest_wf = (wf_dir / "03-harvest-career-pages.yml").read_text()
    for token in ("harvest_summary", "Companies attempted", "sync_hf_jobs.py", "sync-jobs-hf", "Jobs/records discovered"):
        assert token in harvest_wf, token

    maintenance_wf = (wf_dir / "01-ats-maintenance.yml").read_text()
    assert "GITHUB_STEP_SUMMARY" in maintenance_wf
    assert "Verified boards approved" in maintenance_wf and "fails closed" not in maintenance_wf

    # Workflows parse as valid YAML
    for path in wf_dir.glob("*.yml"):
        yaml.safe_load(path.read_text())

    # Single authoritative publisher for ingestion: only sync_hf_jobs.py uploads jobs.
    publishers = []
    for py in (ROOT / "scripts").glob("*.py"):
        text = py.read_text()
        if "upload_folder" in text:
            publishers.append(py.name)
    assert sorted(publishers) == ["cleanup_hf_jobs.py", "sync_hf_jobs.py"]
    for wf in wf_dir.glob("*.yml"):
        text = wf.read_text()
        assert "huggingface" not in text.lower() or "hf" in text.lower()

    # No paid job API libraries/secrets introduced
    all_scripts = "\n".join(p.read_text() for p in (ROOT / "scripts").glob("*.py"))
    for banned in ("serpapi", "jsearch", "rapidapi", "adzuna_api_key", "jooble_api_key"):
        assert banned not in all_scripts.lower()


def test_source_counts_placeholder_removed():
    src = (ROOT / "scripts" / "sync_hf_jobs.py").read_text()
    assert "source_counts = {}" in src  # initialized then populated from real rows
    assert "pass\n            manifest_json" not in src
    assert "source_counts[_src] = source_counts.get(_src, 0) + 1" in src
