"""Multi-engine job search: normalization, dedup, JSON-LD, breaker and API."""

from __future__ import annotations

import uuid
from datetime import datetime, timezone
from decimal import Decimal

import pytest

from backend.app.services.engines import boards_engine, pro_api_engine
from backend.app.services.engines.boards_engine import BoardCircuitBreaker, BlockedBoard
from backend.app.services.engines.common import TTLCache
from backend.app.services.engines.web_crawler_engine import extract_jobpostings
from backend.app.services.job_index import (
    InMemoryJobIndex,
    NormalizedJob,
    canonicalize_url,
    compute_fingerprint,
    dedupe_jobs,
)


def _job(**overrides) -> NormalizedJob:
    base = dict(
        source="jobspy_linkedin",
        title="Senior Backend Engineer",
        company="Acme",
        location_text="Berlin, DE",
        country="DE",
        work_mode="hybrid",
        employment_type="full-time",
        job_url="https://jobs.example.com/acme/backend?utm_source=feed",
    )
    base.update(overrides)
    return NormalizedJob(**base)


# ---------------------------------------------------------------------------
# URL canonicalization + fingerprint
# ---------------------------------------------------------------------------


def test_canonicalize_url_strips_tracking_and_normalizes_host():
    url = "http://Jobs.Example.COM/acme/backend/?utm_source=x&ref=y&team=core#apply"
    assert canonicalize_url(url) == "https://jobs.example.com/acme/backend?team=core"
    assert canonicalize_url("https://jobs.example.com/acme/backend") == "https://jobs.example.com/acme/backend"


def test_compute_fingerprint_is_case_and_whitespace_insensitive():
    posted = datetime(2026, 12, 1, tzinfo=timezone.utc)
    first = compute_fingerprint("Acme  Corp", "Backend   Engineer", "Berlin", posted)
    second = compute_fingerprint("acme corp", "backend engineer", " berlin ", posted)
    assert first == second
    assert first != compute_fingerprint("acme corp", "backend engineer", "berlin", None)


# ---------------------------------------------------------------------------
# Deduplication prefers direct ATS over aggregator mirrors
# ---------------------------------------------------------------------------


def test_dedupe_prefers_direct_ats_and_keeps_mirror_details():
    mirror = _job(source="jobspy_linkedin", description="Mirror description")
    direct = _job(
        source="ats_greenhouse",
        description=None,
        job_url="https://boards.greenhouse.io/acme/jobs/42",
    )
    assert mirror.fingerprint == direct.fingerprint

    deduped = dedupe_jobs([mirror, direct])
    assert len(deduped) == 1
    winner = deduped[0]
    assert winner.source == "ats_greenhouse"
    assert winner.job_url == "https://boards.greenhouse.io/acme/jobs/42"
    assert winner.description == "Mirror description"

    # Order must not matter.
    assert dedupe_jobs([direct, mirror])[0].source == "ats_greenhouse"


def test_in_memory_index_replaces_mirror_when_direct_arrives():
    index = InMemoryJobIndex()
    index.upsert([_job(source="api_jsearch")])
    assert index.count() == 1
    index.upsert([_job(source="ats_lever", job_url="https://jobs.lever.co/acme/123")])
    assert index.count() == 1
    stored = index.query(limit=10)[0]
    assert stored.source == "ats_lever"


# ---------------------------------------------------------------------------
# Schema.org JobPosting extraction
# ---------------------------------------------------------------------------

JSONLD_HTML = """
<html><head>
<script type="application/ld+json">
{
  "@context": "https://schema.org",
  "@type": "JobPosting",
  "title": "Staff Platform Engineer",
  "hiringOrganization": {"@type": "Organization", "name": "Globex"},
  "jobLocation": {"@type": "Place", "address": {
      "addressLocality": "Lisbon", "addressCountry": "PT"}},
  "jobLocationType": "TELECOMMUTE",
  "employmentType": "FULL_TIME",
  "description": "<p>Kubernetes and Go at scale.</p>",
  "datePosted": "2026-11-20",
  "validThrough": "2027-01-20",
  "baseSalary": {"@type": "MonetaryAmount", "currency": "EUR",
                 "value": {"@type": "QuantitativeValue", "minValue": 90000, "maxValue": 120000}},
  "url": "https://careers.globex.example/jobs/staff-platform"
}
</script>
</head><body>Apply now</body></html>
"""


def test_extract_schema_jobposting_jsonld():
    jobs = extract_jobpostings(JSONLD_HTML, "https://careers.globex.example/jobs/staff-platform")
    assert len(jobs) == 1
    job = jobs[0]
    assert job.source == "schema_jsonld"
    assert job.title == "Staff Platform Engineer"
    assert job.company == "Globex"
    assert job.work_mode == "remote"
    assert job.employment_type == "full-time"
    assert job.location_text == "Lisbon, PT"
    assert job.country == "PT"
    assert job.salary_min == Decimal("90000")
    assert job.salary_max == Decimal("120000")
    assert job.salary_currency == "EUR"
    assert job.posted_at is not None and job.posted_at.year == 2026
    assert "Kubernetes" in (job.description or "")


def test_extract_ignores_non_jobposting_jsonld():
    html = '<script type="application/ld+json">{"@type":"Organization","name":"Globex"}</script>'
    assert extract_jobpostings(html, "https://example.com") == []


# ---------------------------------------------------------------------------
# Board circuit breaker
# ---------------------------------------------------------------------------


def test_boards_breaker_opens_on_429_and_returns_empty_without_crashing():
    breaker = BoardCircuitBreaker(failure_threshold=3, open_seconds=600)
    calls: list[str] = []

    def blocked(url: str) -> str:
        calls.append(url)
        raise BlockedBoard(429)

    jobs = boards_engine.search_boards(
        "backend engineer",
        "Berlin",
        boards=("linkedin",),
        cache=TTLCache(),
        breaker=breaker,
        jitter=(0.0, 0.0),
        linkedin_fetch=blocked,
    )
    assert jobs == []
    assert breaker.is_open("linkedin")
    assert len(calls) == 1

    # An open breaker short-circuits before the network is touched again.
    again = boards_engine.search_boards(
        "backend engineer",
        "Berlin",
        boards=("linkedin",),
        cache=TTLCache(),
        breaker=breaker,
        jitter=(0.0, 0.0),
        linkedin_fetch=blocked,
    )
    assert again == []
    assert len(calls) == 1


# ---------------------------------------------------------------------------
# Paid tier gate, cache and budget
# ---------------------------------------------------------------------------


class _Budget:
    def __init__(self, allowed: bool) -> None:
        self.allowed = allowed

    def circuit_status(self):
        return {"metered_actions_allowed": self.allowed}


def test_pro_requires_tier_key_and_budget(monkeypatch):
    monkeypatch.delenv("JSEARCH_API_KEY", raising=False)
    monkeypatch.delenv("SERPAPI_KEY", raising=False)
    assert pro_api_engine.pro_allowed("pro") is False

    monkeypatch.setenv("JSEARCH_API_KEY", "test-key")
    assert pro_api_engine.pro_allowed("free") is False
    assert pro_api_engine.pro_allowed("pro") is True
    assert pro_api_engine.pro_allowed("pro", _Budget(False)) is False
    assert pro_api_engine.pro_allowed("pro", _Budget(True)) is True


def test_pro_search_uses_twelve_hour_cache(monkeypatch):
    monkeypatch.setenv("JSEARCH_API_KEY", "test-key")
    calls: list[str] = []

    def get_json(url: str, headers):
        calls.append(url)
        assert headers["X-RapidAPI-Key"] == "test-key"
        return {
            "data": [
                {
                    "job_id": "j1",
                    "job_title": "Backend Engineer",
                    "employer_name": "Initech",
                    "job_city": "Berlin",
                    "job_country": "DE",
                    "job_is_remote": True,
                    "job_employment_type": "FULLTIME",
                    "job_description": "Python services",
                    "job_apply_link": "https://initech.example/jobs/1",
                    "job_posted_at_datetime_utc": "2026-11-30T10:00:00Z",
                }
            ]
        }

    cache = TTLCache()
    first, source = pro_api_engine.search_pro(
        "backend engineer",
        tier="pro",
        budget=_Budget(True),
        cache=cache,
        get_json=get_json,
    )
    second, source_again = pro_api_engine.search_pro(
        "backend engineer",
        tier="pro",
        budget=_Budget(True),
        cache=cache,
        get_json=get_json,
    )
    assert source == source_again == "api_jsearch"
    assert len(calls) == 1
    assert len(first) == len(second) == 1
    assert first[0].company == "Initech"
    assert first[0].work_mode == "remote"
    assert first[0].employment_type == "full-time"


# ---------------------------------------------------------------------------
# Endpoint: free and pro tiers
# ---------------------------------------------------------------------------


@pytest.fixture
def client(monkeypatch):
    pytest.importorskip("fastapi")
    from fastapi.testclient import TestClient

    from backend.app import main

    monkeypatch.delenv("API_AUTH_TOKEN", raising=False)
    monkeypatch.setenv("APP_ENV", "test")
    monkeypatch.setenv("JOB_SEARCH_LIVE_REFRESH", "0")
    main.rate_limiter.reset()

    from backend.app.services import job_search
    from backend.app.services.job_index import get_job_index

    index = get_job_index()
    if hasattr(index, "clear"):
        index.clear()
    index.upsert(
        [
            _job(
                source="ats_greenhouse",
                title=f"Backend Engineer {i}",
                company=f"Company {i}",
                job_url=f"https://boards.greenhouse.io/company{i}/jobs/{i}",
                description="Python, FastAPI, Postgres and distributed systems.",
                posted_at=datetime(2026, 12, 1, tzinfo=timezone.utc),
            )
            for i in range(12)
        ]
    )
    yield TestClient(main.create_app())
    main.rate_limiter.reset()
    if hasattr(index, "clear"):
        index.clear()
    job_search._LAST_REFRESH = 0.0


def _headers() -> dict[str, str]:
    from backend.app.auth import issue_jwt

    token = issue_jwt(f"search-{uuid.uuid4().hex}", ttl_seconds=600, token_type="access")
    return {"Authorization": f"Bearer {token}"}


def test_search_endpoint_free_tier_uses_local_index(client):
    response = client.post(
        "/api/v1/jobs/search",
        headers=_headers(),
        json={
            "roles": ["Backend Engineer"],
            "skills": ["Python", "Postgres"],
            "work_modes": ["hybrid"],
            "employment_types": ["full-time"],
            "tier": "free",
            "limit": 10,
        },
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["tier"] == "free"
    assert body["total"] == 12
    assert "ats_greenhouse" in body["sources_used"]
    assert "api_jsearch" not in body["sources_used"]
    listing = body["listings"][0]
    assert listing["match_score"] > 0
    assert listing["match_reasons"]
    assert listing["source"] == "ats_greenhouse"
    assert listing["job_url"].startswith("https://boards.greenhouse.io/")
    assert listing["work_mode"] == "hybrid"
    assert listing["employment_type"] == "full-time"


def test_search_endpoint_pro_tier_merges_paid_results(client, monkeypatch):
    monkeypatch.setenv("JSEARCH_API_KEY", "test-key")
    from backend.app.services import job_search

    paid = _job(
        source="api_jsearch",
        title="Principal Backend Engineer",
        company="PaidCo",
        job_url="https://paidco.example/jobs/99",
        description="Python and Postgres leadership.",
        posted_at=datetime(2026, 12, 5, tzinfo=timezone.utc),
    )

    def fake_search_pro(*args, **kwargs):
        assert kwargs["tier"] == "pro"
        return [paid], "api_jsearch"

    monkeypatch.setattr(job_search, "search_pro", fake_search_pro)

    response = client.post(
        "/api/v1/jobs/search",
        headers=_headers(),
        json={
            "roles": ["Backend Engineer"],
            "skills": ["Python"],
            "tier": "pro",
            "limit": 20,
        },
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["tier"] == "pro"
    assert "api_jsearch" in body["sources_used"]
    paid_listing = next(item for item in body["listings"] if item["source"] == "api_jsearch")
    assert paid_listing["company"] == "PaidCo"
    assert "api_jsearch" in body["sources_used"]


def test_search_endpoint_get_form(client):
    response = client.get(
        "/api/v1/jobs/search?roles=Backend%20Engineer&skills=Python&tier=free&limit=5",
        headers=_headers(),
    )
    assert response.status_code == 200, response.text
    body = response.json()
    # The GET form maps onto the same request as the POST body.  Roles and
    # skills now rank the catalog instead of filtering it with plainto_tsquery,
    # so the page is ranked rather than reduced to the old AND-matched subset.
    assert body["total"] > 0
    assert len(body["listings"]) == 5
    assert body["limit"] == 5


def test_search_requires_auth(client, monkeypatch):
    monkeypatch.setenv("APP_ENV", "production")
    assert client.post("/api/v1/jobs/search", json={"roles": ["Engineer"], "tier": "free"}).status_code == 200
    assert client.post("/api/v1/jobs/search", json={"roles": ["Engineer"], "tier": "pro"}).status_code == 401
