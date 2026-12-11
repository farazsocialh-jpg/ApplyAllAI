"""Backend filters pushed down from the feed: remote scope, seniority, posted date."""

from __future__ import annotations

from datetime import datetime, timezone

from backend.app.services import ranking


def _job(job_id, title="Backend Engineer", **overrides):
    base = {
        "id": job_id,
        "title": title,
        "company": "ACME",
        "description": "",
        "skills": "",
        "location_text": "Remote",
        "work_mode": "remote",
        "employment_type": "full-time",
        "posted_at": None,
    }
    base.update(overrides)
    return base


def test_remote_scope_filter_keeps_matching_scope():
    jobs = [
        _job("w", title="Backend Engineer", remote_scope="WORLDWIDE"),
        _job("c", title="Backend Engineer", remote_scope="COUNTRY"),
    ]
    ranked = ranking.rank_search_results(
        query="",
        roles=[],
        skills=[],
        jobs=jobs,
        remote_scopes=["WORLDWIDE"],
        limit=25,
    )
    assert [r["id"] for r in ranked] == ["w"]


def test_remote_scope_filter_derives_scope_from_text():
    jobs = [
        _job("w", title="Backend Engineer", location_text="Remote - Worldwide"),
    ]
    ranked = ranking.rank_search_results(
        query="",
        roles=[],
        skills=[],
        jobs=jobs,
        remote_scopes=["WORLDWIDE"],
        limit=25,
    )
    assert [r["id"] for r in ranked] == ["w"]


def test_seniority_filter():
    jobs = [
        _job("senior", title="Senior Backend Engineer"),
        _job("junior", title="Junior Backend Engineer"),
    ]
    ranked = ranking.rank_search_results(
        query="",
        roles=[],
        skills=[],
        jobs=jobs,
        seniorities=["Senior"],
        limit=25,
    )
    assert [r["id"] for r in ranked] == ["senior"]


def test_posted_within_days_filter():
    now = datetime(2026, 12, 10, tzinfo=timezone.utc)
    jobs = [
        _job("recent", title="Backend Engineer", posted_at=datetime(2026, 12, 9, tzinfo=timezone.utc)),
        _job("old", title="Backend Engineer", posted_at=datetime(2026, 11, 1, tzinfo=timezone.utc)),
    ]
    ranked = ranking.rank_search_results(
        query="",
        roles=[],
        skills=[],
        jobs=jobs,
        posted_within_days=2,
        now=now,
        limit=25,
    )
    assert [r["id"] for r in ranked] == ["recent"]


def test_posted_within_days_treats_missing_as_24_hours():
    now = datetime(2026, 12, 10, tzinfo=timezone.utc)
    jobs = [
        _job("missing", title="Backend Engineer", posted_at=None),
    ]
    ranked = ranking.rank_search_results(
        query="",
        roles=[],
        skills=[],
        jobs=jobs,
        posted_within_days=1,
        now=now,
        limit=25,
    )
    assert [r["id"] for r in ranked] == ["missing"]


def test_seniority_label_matches_android():
    assert ranking.seniority_label("Staff Platform Engineer") == "Staff"
    assert ranking.seniority_label("Principal Data Scientist") == "Principal"
    assert ranking.seniority_label("Backend Engineer") == "Unspecified"
    assert ranking.seniority_label("VP of Engineering") == "VP"


def test_job_search_threads_filters_to_ranking(monkeypatch):
    from backend.app.services import job_search
    from backend.app.services.job_index import InMemoryJobIndex

    captured = {}

    def fake_rank(**kwargs):
        captured.update(kwargs)
        return []

    monkeypatch.setattr(job_search.ranking, "rank_search_results", fake_rank)
    monkeypatch.setattr(job_search, "search_hf_partitions", lambda *a, **k: [])
    monkeypatch.setattr(job_search, "fetch_public_feeds", lambda *a, **k: ([], []))
    monkeypatch.setattr(job_search, "sync_ats", lambda *a, **k: ([], []))
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "0")

    req = job_search.JobSearchRequest(
        roles=["Backend Engineer"],
        remote_scopes=["WORLDWIDE"],
        seniorities=["Senior"],
        posted_within_days=7,
        limit=10,
    )
    job_search.search_jobs(req, index=InMemoryJobIndex())
    assert captured["remote_scopes"] == ["WORLDWIDE"]
    assert captured["seniorities"] == ["Senior"]
    assert captured["posted_within_days"] == 7
