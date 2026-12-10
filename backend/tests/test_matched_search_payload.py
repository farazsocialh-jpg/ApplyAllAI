"""Matched-mode index lookup and response size guards.

The Matched tab used to send roles + query + skills to ``plainto_tsquery``
(every word must match, so the local index came back empty and every search
fell through to DuckDB) and returned the duplicated ``raw`` payload per
listing.
"""

from __future__ import annotations

import pytest

from backend.app.services import job_search
from backend.app.services.job_index import InMemoryJobIndex


def _request(**overrides) -> "job_search.JobSearchRequest":
    base = dict(
        roles=["Backend Engineer"],
        skills=["Python", "PostgreSQL"],
        query="backend engineer",
        tier="free",
        limit=10,
    )
    base.update(overrides)
    return job_search.JobSearchRequest(**base)


def test_matched_mode_sends_only_the_typed_query_to_the_index(monkeypatch):
    index_queries: list[str] = []
    ranking_calls: list[dict] = []

    def fake_query_index(index, query_text, **kwargs):
        index_queries.append(query_text)
        return []

    def fake_rank(**kwargs):
        ranking_calls.append(kwargs)
        return []

    monkeypatch.setattr(job_search, "_query_index", fake_query_index)
    monkeypatch.setattr(job_search.ranking, "rank_search_results", fake_rank)
    monkeypatch.setattr(job_search, "search_hf_partitions", lambda *a, **k: [])
    monkeypatch.setattr(job_search, "fetch_public_feeds", lambda *a, **k: ([], []))
    monkeypatch.setattr(job_search, "sync_ats", lambda *a, **k: ([], []))
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "0")

    job_search.search_jobs(
        _request(
            roles=["Backend Engineer", "Platform Engineer"],
            skills=["Python", "PostgreSQL"],
            query="backend engineer paypal interview",
        ),
        index=InMemoryJobIndex(),
    )

    assert index_queries == ["backend engineer paypal interview"]
    for sent in index_queries:
        assert "Python" not in sent
        assert "PostgreSQL" not in sent
        assert "Platform Engineer" not in sent

    assert len(ranking_calls) == 1
    assert list(ranking_calls[0]["roles"]) == ["Backend Engineer", "Platform Engineer"]
    assert list(ranking_calls[0]["skills"]) == ["Python", "PostgreSQL"]
    assert ranking_calls[0]["query"] == "backend engineer paypal interview"


def test_matched_mode_with_roles_only_queries_the_index_without_a_query():
    seen: list[str] = []

    class _Index:
        def query(self, **kwargs):
            seen.append(kwargs.get("query", ""))
            return []

        def count(self):
            return 0

    monkeypatch = pytest.MonkeyPatch()
    monkeypatch.setattr(job_search, "search_hf_partitions", lambda *a, **k: [])
    monkeypatch.setattr(job_search, "fetch_public_feeds", lambda *a, **k: ([], []))
    monkeypatch.setattr(job_search, "sync_ats", lambda *a, **k: ([], []))
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "0")
    try:
        job_search.search_jobs(
            _request(roles=["Data Analyst"], skills=["SQL"], query=None),
            index=_Index(),
        )
    finally:
        monkeypatch.undo()

    # An empty lexical filter returns the whole catalog; roles and skills are
    # applied by the ranker, not by plainto_tsquery.
    assert seen == [""]


def test_listing_omits_the_raw_payload():
    listing = job_search._listing(
        {
            "title": "Backend Engineer",
            "company": "Acme",
            "description": "Build APIs.",
            "raw": {"html": "<p>duplicated body</p>", "text": "Build APIs."},
        }
    )

    assert "raw" not in listing
    assert listing["title"] == "Backend Engineer"
    assert "org_chart" in listing


def test_search_response_listings_have_no_raw_payload(monkeypatch):
    class _Index:
        def query(self, **kwargs):
            from backend.app.services.job_index import NormalizedJob

            return [
                NormalizedJob(
                    source="test",
                    title="Backend Engineer",
                    company="Acme",
                    job_url="https://example.com/jobs/1",
                    raw={"html": "<p>duplicated body</p>"},
                )
            ]

        def upsert(self, jobs):
            return 0

        def count(self):
            return 1

    monkeypatch.setattr(job_search, "search_hf_partitions", lambda *a, **k: [])
    monkeypatch.setattr(job_search, "fetch_public_feeds", lambda *a, **k: ([], []))
    monkeypatch.setattr(job_search, "sync_ats", lambda *a, **k: ([], []))
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "0")

    result = job_search.search_jobs(_request(), index=_Index())

    assert result["listings"], "the catalog row should survive ranking"
    assert all("raw" not in item for item in result["listings"])
    assert all("raw" not in item for item in result["items"])
