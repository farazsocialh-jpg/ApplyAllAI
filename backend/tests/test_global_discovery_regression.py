"""Global discovery: country -> region -> GLOBAL_REMOTE fallback and expiry."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone

import pytest

from backend.app.services import job_search
from backend.app.services.job_index import InMemoryJobIndex


def _hf_row(
    job_id: str,
    title: str,
    company: str,
    country: str,
    *,
    days_ago: int = 1,
    expired: bool = False,
):
    now = datetime.now(timezone.utc)
    return {
        "job_id": job_id,
        "title": title,
        "company": company,
        "country": country,
        "location": country,
        "remote": country == "GLOBAL_REMOTE",
        "posted_at": (now - timedelta(days=days_ago)).isoformat(),
        "closing_date": (
            now - timedelta(days=1) if expired else now + timedelta(days=14)
        ).isoformat(),
        "apply_url": (
            f"https://careers.example.com/{company.lower().replace(' ', '-')}/{job_id}"
        ),
    }


@pytest.fixture(autouse=True)
def _offline(monkeypatch):
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "0")
    monkeypatch.setenv("JOB_DISCOVERY_LIVE", "0")


@pytest.mark.parametrize(
    "country,expected_cc",
    [("Germany", "DE"), ("Qatar", "QA"), ("Pakistan", "PK"), ("", "GLOBAL_REMOTE")],
)
def test_country_and_keyword_search_preserves_employer_and_url(
    monkeypatch, country, expected_cc
):
    calls = []

    def fake_hf(partitions, query=None, **kwargs):
        calls.append((partitions, query))
        cc, _cat = partitions[0]
        if cc == expected_cc:
            return [_hf_row("j1", "Data Analyst", "RealEmployer GmbH", expected_cc)]
        return []

    monkeypatch.setattr(job_search, "search_hf_partitions", fake_hf)

    request = job_search.JobSearchRequest(
        query="Data Analyst",
        country=country or None,
        mode="all",
        limit=10,
    )
    result = job_search.search_jobs(request, index=InMemoryJobIndex())

    assert len(result["listings"]) == 1
    listing = result["listings"][0]
    assert listing["company"] == "RealEmployer GmbH"
    assert listing["job_url"].startswith("https://careers.example.com/realemployer-gmbh/")
    assert any(partitions[0][0] == expected_cc and query for partitions, query in calls)


def test_country_to_region_to_global_remote_fallback(monkeypatch):
    visited = []

    def fake_hf(partitions, query=None, **kwargs):
        cc, _cat = partitions[0]
        visited.append(cc)
        if cc == "GLOBAL_REMOTE":
            return [_hf_row("g1", "Backend Engineer", "RemoteCorp", "GLOBAL_REMOTE")]
        return []

    monkeypatch.setattr(job_search, "search_hf_partitions", fake_hf)

    request = job_search.JobSearchRequest(
        query="Backend Engineer", country="PK", mode="all", limit=10
    )
    result = job_search.search_jobs(request, index=InMemoryJobIndex())

    assert "PK" in visited
    assert "GLOBAL_REMOTE" in visited
    assert any(item["title"] == "Backend Engineer" for item in result["listings"])


def test_expired_exclusion_dedup_pagination_and_eligibility(monkeypatch):
    rows = [
        _hf_row("a1", "ML Engineer", "Alpha", "DE"),
        _hf_row("a1_dup", "ML Engineer", "Alpha", "DE"),
        _hf_row("a2_exp", "Expired Role", "Beta", "DE", expired=True),
        _hf_row("a3", "Data Engineer", "Gamma", "DE"),
    ]
    rows[1]["apply_url"] = rows[0]["apply_url"]

    monkeypatch.setattr(job_search, "search_hf_partitions", lambda *a, **k: rows)

    request = job_search.JobSearchRequest(
        country="DE",
        mode="all",
        limit=1,
        offset=0,
        residence_country="PK",
        work_authorisations=[],
        needs_sponsorship=True,
    )
    page = job_search.search_jobs(request, index=InMemoryJobIndex())

    assert page["total"] == 2
    assert page["has_more"] is True
    assert page["next_cursor"] == 1
    assert all(item["title"] != "Expired Role" for item in page["listings"])
    assert page["listings"][0]["eligibility"] in {"ELIGIBLE", "UNCLEAR", "NOT_ELIGIBLE"}
