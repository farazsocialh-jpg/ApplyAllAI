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


def test_load_slugs_prefers_verified_boards_and_skips_unverified(monkeypatch, tmp_path):
    import json
    import scripts.fetch_sources as fs

    company = {"greenhouse": ["acme"], "lever": ["beta"]}
    discovered = {"greenhouse": ["discovered1"], "ashby": ["ashby-disc"]}
    from datetime import datetime, timezone

    verified = {
        "generated": datetime.now(timezone.utc).date().isoformat(),
        "boards": [
            {"ats": "greenhouse", "slug": "acme", "verified_at": datetime.now(timezone.utc).isoformat(), "url": "https://x"},
            {"ats": "greenhouse", "slug": "verified-only", "verified": True},
            {"ats": "lever", "slug": "bad-unverified", "verified": False},
            {"ats": "ashby", "slug": ""},
            "not-a-dict",
        ],
    }
    (tmp_path / "company_slugs.json").write_text(json.dumps(company))
    (tmp_path / "discovered_boards.json").write_text(json.dumps(discovered))
    (tmp_path / "verified_boards.json").write_text(json.dumps(verified))

    monkeypatch.setattr(fs, "SLUGS_PATH", tmp_path / "company_slugs.json")
    monkeypatch.setattr(fs, "DISCOVERED_PATH", tmp_path / "discovered_boards.json")
    monkeypatch.setattr(fs, "VERIFIED_BOARDS_PATH", tmp_path / "verified_boards.json")

    slugs = fs.load_slugs()
    gh = [s for s, _ in slugs.get("greenhouse", [])]
    lv = [s for s, _ in slugs.get("lever", [])]
    ashby = [s for s, _ in slugs.get("ashby", [])]

    assert "acme" in gh
    assert "verified-only" in gh
    assert "discovered1" not in gh
    assert "beta" in lv
    assert "bad-unverified" not in lv
    assert ashby == []


def test_load_slugs_fails_closed_when_verified_missing(monkeypatch, tmp_path):
    import json
    import scripts.fetch_sources as fs

    (tmp_path / "company_slugs.json").write_text(json.dumps({"greenhouse": ["acme"]}))
    (tmp_path / "discovered_boards.json").write_text(json.dumps({"greenhouse": ["disc"], "ashby": ["a1"]}))

    monkeypatch.setattr(fs, "SLUGS_PATH", tmp_path / "company_slugs.json")
    monkeypatch.setattr(fs, "DISCOVERED_PATH", tmp_path / "discovered_boards.json")
    monkeypatch.setattr(fs, "VERIFIED_BOARDS_PATH", tmp_path / "verified_boards.json")
    monkeypatch.delenv("APPLYALLAI_ALLOW_DISCOVERED_FALLBACK", raising=False)

    # Fail closed by default: no verified approval file -> zero production boards.
    assert fs.load_slugs() == {}

    # Explicit safe policy allows a controlled discovered fallback.
    monkeypatch.setenv("APPLYALLAI_ALLOW_DISCOVERED_FALLBACK", "1")
    slugs = fs.load_slugs()
    assert [s for s, _ in slugs.get("greenhouse", [])] == ["disc"]
    assert [s for s, _ in slugs.get("ashby", [])] == ["a1"]


def test_fetch_sources_cli_accepts_workflow_inputs():
    from pathlib import Path
    root = Path(__file__).resolve().parents[2]
    src = (root / "scripts" / "fetch_sources.py").read_text(encoding="utf-8")
    for flag in ["--country", "--source", "--career-family", "--full-refresh", "--incremental"]:
        assert flag in src


def test_regions_include_us_ca_and_gcc_country_mappings():
    import json
    from pathlib import Path
    root = Path(__file__).resolve().parents[2]
    cfg = json.loads((root / "data" / "regions.json").read_text(encoding="utf-8"))
    amer = cfg["regions"]["americas"]["countries"]
    assert "US" in amer
    assert "CA" in amer
    feeds = cfg["regions"]["americas"].get("feeds", [])
    assert "usajobs" in feeds
    for cc in ["AE", "SA", "QA", "KW", "BH", "OM"]:
        assert cc in cfg["regions"]["mena"]["countries"]


def test_usajobs_fetch_uses_pagination_and_requires_credentials(monkeypatch):
    import asyncio
    import scripts.fetch_sources as fs

    calls = []

    class FakeResp:
        def __init__(self, payload, status_code=200):
            self._payload = payload
            self.status_code = status_code
        def raise_for_status(self):
            if self.status_code >= 400:
                raise RuntimeError(f"http {self.status_code}")
        def json(self):
            return self._payload

    class FakeClient:
        def __init__(self, *a, **k):
            pass
        async def __aenter__(self):
            return self
        async def __aexit__(self, exc_type, exc, tb):
            return False
        async def get(self, url, params=None, timeout=None):
            calls.append((url, params))
            page = (params or {}).get("Page")
            if page == 1:
                return FakeResp({
                    "SearchResult": {
                        "SearchResultCountAll": 200,
                        "SearchResultItems": [{
                            "MatchedObjectDescriptor": {
                                "PositionID": "A1",
                                "PositionTitle": "Analyst",
                                "OrganizationName": "Agency",
                                "PositionLocation": [{"LocationName": "Washington, DC"}],
                                "PositionRemuneration": [{"MinimumRange": "1", "MaximumRange": "2"}],
                                "PublicationStartDate": "2026-01-01",
                                "ApplicationCloseDate": "2026-12-31",
                                "PositionURI": "https://example.com/a1",
                                "UserArea": {"Details": {"JobSummary": "desc", "TeleworkEligible": True}}
                            }
                        }]
                    }
                })
            if page == 2:
                return FakeResp({
                    "SearchResult": {
                        "SearchResultCountAll": 200,
                        "SearchResultItems": [{
                            "MatchedObjectDescriptor": {
                                "PositionID": "A2",
                                "PositionTitle": "Engineer",
                                "OrganizationName": "Agency",
                                "PositionLocation": [{"LocationName": "Remote"}],
                                "PositionRemuneration": [{"MinimumRange": "3", "MaximumRange": "4"}],
                                "PublicationStartDate": "2026-01-02",
                                "ApplicationCloseDate": "2026-12-31",
                                "PositionURI": "https://example.com/a2",
                                "UserArea": {"Details": {"JobSummary": "desc2", "TeleworkEligible": False}}
                            }
                        }]
                    }
                })
            return FakeResp({"SearchResult": {"SearchResultCountAll": 200, "SearchResultItems": []}})

    monkeypatch.setattr(fs.httpx, "AsyncClient", FakeClient)
    monkeypatch.delenv("USAJOBS_API_KEY", raising=False)
    monkeypatch.delenv("USAJOBS_USER_AGENT", raising=False)
    assert asyncio.run(fs.fetch_usajobs()) == []

    monkeypatch.setenv("USAJOBS_API_KEY", "k")
    monkeypatch.setenv("USAJOBS_USER_AGENT", "test@example.com")
    rows = asyncio.run(fs.fetch_usajobs())
    assert len(rows) == 2
    assert rows[0]["source"] == "usajobs"
    assert rows[0]["country"] == "US"
    assert calls[0][1]["Page"] == 1
    assert any(p[1]["Page"] == 2 for p in calls)
