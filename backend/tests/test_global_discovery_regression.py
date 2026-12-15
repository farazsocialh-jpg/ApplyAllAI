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
    from backend.app.services.engines.common import get_search_cache

    get_search_cache().clear()


@pytest.mark.parametrize(
    "country,expected_cc",
    [
        ("Germany", "DE"),
        ("Qatar", "QA"),
        ("Pakistan", "PK"),
        ("UK", "GB"),
        ("", "GLOBAL_REMOTE"),
    ],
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


def test_wrong_country_or_keyword_rows_are_rejected(monkeypatch):
    def fake_hf(partitions, query=None, **kwargs):
        cc, _cat = partitions[0]
        if cc == "DE":
            # Wrong country and wrong keyword in the requested country shard.
            return [
                _hf_row("wrong-country", "Data Analyst", "OtherCo", "QA"),
                _hf_row("wrong-keyword", "Nurse", "Clinic", "DE"),
            ]
        return []

    monkeypatch.setattr(job_search, "search_hf_partitions", fake_hf)
    request = job_search.JobSearchRequest(
        query="Data Analyst", country="DE", mode="all", limit=10
    )
    result = job_search.search_jobs(request, index=InMemoryJobIndex())
    assert result["listings"] == []


def test_region_and_worldwide_fallback_are_labelled_and_constrained(monkeypatch):
    partition_calls: list[str] = []

    def fake_hf(partitions, query=None, **kwargs):
        cc, _cat = partitions[0]
        partition_calls.append(cc)
        if cc == "DE":
            return []
        if cc == "GLOBAL_REMOTE":
            row = _hf_row("worldwide", "Data Analyst Worldwide", "GlobalCo", "GLOBAL_REMOTE")
            return [row]
        if cc != "DE":
            non_remote_sibling = _hf_row("sibling-onsite", "Data Analyst Onsite", "SiblingCo", cc)
            regional_remote = _hf_row("regional", "Data Analyst Europe", "RegionCo", cc)
            regional_remote["location"] = "Remote - Europe"
            regional_remote["remote"] = True
            return [non_remote_sibling, regional_remote]
        return []

    monkeypatch.setattr(job_search, "search_hf_partitions", fake_hf)
    request = job_search.JobSearchRequest(
        query="Data Analyst", country="DE", mode="all", limit=10
    )
    result = job_search.search_jobs(request, index=InMemoryJobIndex())
    by_id = {item["job_url"].rsplit("/", 1)[-1]: item for item in result["listings"]}

    assert "sibling-onsite" not in by_id
    assert "regional" in by_id
    assert "worldwide" in by_id
    assert by_id["regional"]["discovery_scope"] == "region"
    assert by_id["regional"]["remote_scope"] == "REGION"
    assert "DE" in by_id["regional"]["remote_countries"]
    assert by_id["worldwide"]["discovery_scope"] == "worldwide"
    assert by_id["worldwide"]["remote_scope"] == "WORLDWIDE"
    # Every returned row satisfies the Germany constraint through its own
    # country or its explicit remote reach, never through a silent fallback.
    for item in result["listings"]:
        assert item.get("country") in {None, "DE"}
        assert item["remote_scope"] in {"REGION", "WORLDWIDE", "COUNTRY"}
    assert "DE" in partition_calls and "GLOBAL_REMOTE" in partition_calls


def test_worldwide_country_remote_hybrid_and_onsite_are_distinguished(monkeypatch):
    def fake_hf(partitions, query=None, **kwargs):
        cc, _cat = partitions[0]
        if cc != "GB":
            return []
        hybrid = _hf_row("hybrid", "Data Analyst Hybrid", "HybridCo", "GB")
        hybrid.update({"work_mode": "hybrid", "remote": False, "location": "London, UK"})
        onsite = _hf_row("onsite", "Data Analyst Onsite", "OfficeCo", "GB")
        onsite.update({"work_mode": "onsite", "remote": False, "location": "London, UK"})
        remote = _hf_row("country-remote", "Data Analyst Remote", "RemoteCo", "GB")
        remote.update({"remote": True, "work_mode": "remote", "location": "Remote, UK"})
        worldwide = _hf_row("ww-remote", "Data Analyst WW", "WorldCo", "GLOBAL_REMOTE")
        return [hybrid, onsite, remote, worldwide]

    monkeypatch.setattr(job_search, "search_hf_partitions", fake_hf)
    request = job_search.JobSearchRequest(
        query="Data Analyst", country="GB", mode="all", limit=10
    )
    result = job_search.search_jobs(request, index=InMemoryJobIndex())
    by_id = {item["job_url"].rsplit("/", 1)[-1]: item for item in result["listings"]}

    assert by_id["hybrid"]["work_mode"] == "hybrid"
    assert by_id["hybrid"]["remote_scope"] == "UNCLEAR"
    assert by_id["onsite"]["work_mode"] == "onsite"
    assert by_id["onsite"]["remote_scope"] == "UNCLEAR"
    assert by_id["country-remote"]["work_mode"] == "remote"
    assert by_id["country-remote"]["remote_scope"] == "COUNTRY"
    assert by_id["country-remote"]["remote_countries"] == ["GB"]
    assert by_id["ww-remote"]["work_mode"] == "remote"
    assert by_id["ww-remote"]["remote_scope"] == "WORLDWIDE"
    for item in result["listings"]:
        assert item["title"].startswith("Data Analyst")
        if item["work_mode"] == "remote":
            assert item["remote_scope"] in {"WORLDWIDE", "REGION", "COUNTRY"}
