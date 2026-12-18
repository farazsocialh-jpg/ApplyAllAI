"""Route tests for the newly wired services, settings, and privacy endpoints."""

from __future__ import annotations

import pytest

pytest.importorskip("fastapi")

from fastapi.testclient import TestClient

from backend.app import main
from backend.app.auth import issue_jwt


@pytest.fixture(autouse=True)
def _reset_rate_limiter():
    main.rate_limiter.reset()
    yield
    main.rate_limiter.reset()


@pytest.fixture
def client(monkeypatch):
    monkeypatch.delenv("API_AUTH_TOKEN", raising=False)
    monkeypatch.setenv("APP_ENV", "test")
    return TestClient(main.create_app())


@pytest.fixture
def auth_headers():
    token = issue_jwt("route-test-user", ttl_seconds=600, token_type="access")
    return {"Authorization": f"Bearer {token}"}


def test_auth_me_identifies_jwt_caller(client, auth_headers):
    response = client.get("/api/v1/auth/me", headers=auth_headers)
    assert response.status_code == 200
    body = response.json()
    assert body["authenticated"] is True
    assert body["caller_type"] == "user"
    assert body["user_id"] == "route-test-user"
    assert "access_token" not in body


def test_preferences_default_then_patch(client, auth_headers):
    defaults = client.get("/api/v1/settings/preferences", headers=auth_headers)
    assert defaults.status_code == 200
    assert defaults.json()["live_feed_interval_minutes"] == 15

    patched = client.patch(
        "/api/v1/settings/preferences",
        headers=auth_headers,
        json={"live_feed_interval_minutes": 30, "weekly_digest": True},
    )
    assert patched.status_code == 200
    assert patched.json()["live_feed_interval_minutes"] == 30
    assert patched.json()["weekly_digest"] is True
    # Defaults that were not patched survive.
    assert patched.json()["theme"] == "system"

    rejected = client.patch(
        "/api/v1/settings/preferences", headers=auth_headers, json={"unknown": 1}
    )
    assert rejected.status_code == 400


def test_preferences_reject_wrong_types(client, auth_headers):
    response = client.patch(
        "/api/v1/settings/preferences",
        headers=auth_headers,
        json={"email_notifications": "yes"},
    )
    assert response.status_code == 400


def test_privacy_export_and_deletion_roundtrip(client, auth_headers):
    client.patch(
        "/api/v1/settings/preferences",
        headers=auth_headers,
        json={"weekly_digest": True},
    )

    exported = client.get("/api/v1/privacy/export", headers=auth_headers)
    assert exported.status_code == 200
    assert exported.json()["preferences"]["weekly_digest"] is True
    assert "radar_feed" in exported.json()

    requested = client.post("/api/v1/privacy/deletion-request", headers=auth_headers)
    assert requested.status_code == 202
    assert requested.json()["status"] == "completed"

    status = client.get("/api/v1/privacy/deletion-status", headers=auth_headers)
    assert status.status_code == 200
    assert status.json()["requested_at"] == requested.json()["requested_at"]

    cleared = client.get("/api/v1/settings/preferences", headers=auth_headers)
    assert cleared.json()["weekly_digest"] is False


def test_ats_parse_check_accepts_pdf(client, auth_headers):
    payload = b"%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF"
    response = client.post(
        "/api/v1/ats/parse-check",
        headers=auth_headers,
        files={"file": ("cv.pdf", payload, "application/pdf")},
    )
    assert response.status_code == 200
    body = response.json()
    assert body["kind"] == "pdf"
    assert body["label"] == "Tested against internal parser checks"
    assert isinstance(body["findings"], list)


def test_ats_parse_check_rejects_spoofed_upload(client, auth_headers):
    response = client.post(
        "/api/v1/ats/parse-check",
        headers=auth_headers,
        files={"file": ("cv.pdf", b"not a pdf", "application/pdf")},
    )
    assert response.status_code == 415


def test_jobs_rank_returns_stable_fused_order(client, auth_headers):
    body = {
        "query": "senior android engineer",
        "jobs": [
            {"id": "j1", "text": "Senior Android Engineer with Kotlin"},
            {"id": "j2", "text": "Accountant with Excel"},
        ],
    }
    response = client.post("/api/v1/jobs/rank", headers=auth_headers, json=body)
    assert response.status_code == 200
    results = response.json()["results"]
    assert [item["job_id"] for item in results] == ["j1", "j2"]
    assert all(0 < item["score"] < 1 for item in results)


def test_jobs_rank_requires_query_and_jobs(client, auth_headers):
    assert client.post("/api/v1/jobs/rank", headers=auth_headers, json={}).status_code == 400
    assert (
        client.post(
            "/api/v1/jobs/rank", headers=auth_headers, json={"query": "x", "jobs": []}
        ).status_code
        == 400
    )


def test_inside_track_research_and_company_snapshot(client, auth_headers):
    research = client.post(
        "/api/v1/jobs/job-9/research",
        headers=auth_headers,
        json={"company_domain": "acme.com", "contact_name": "Jane Doe"},
    )
    assert research.status_code == 200
    body = research.json()
    assert body["inferred_email"] == "jane.doe@acme.com"
    assert body["contact"]["verification"] == "pattern_inferred"
    assert body["contact"]["outreach_ready"] is False
    assert body["contact"]["requires_caution"] is True

    snapshot = client.get(
        "/api/v1/companies/acme/snapshot?company_domain=acme.com",
        headers=auth_headers,
    )
    assert snapshot.status_code == 200
    assert snapshot.json()["company_id"] == "acme"

    missing = client.get("/api/v1/companies/acme/snapshot", headers=auth_headers)
    assert missing.status_code == 400


def test_fractional_capacity_signals_and_conflict(client, auth_headers):
    capacity = client.post(
        "/api/v1/engagements/capacity",
        headers=auth_headers,
        json={"budget_hours": 40, "active_hours": [10, 5]},
    )
    assert capacity.status_code == 200
    assert capacity.json()["remaining_hours"] == 22.75

    via_query = client.get(
        "/api/v1/capacity?budget_hours=40&active_hours=10,5", headers=auth_headers
    )
    assert via_query.status_code == 200
    assert via_query.json()["buffered_committed_hours"] == 17.25

    signals = client.post(
        "/api/v1/engagements/signals",
        headers=auth_headers,
        json={"text": "Fractional CTO, advisory 10-15 hrs/wk"},
    )
    assert signals.status_code == 200
    assert "fractional" in signals.json()["signals"]

    conflict = client.post(
        "/api/v1/engagements/conflict-check",
        headers=auth_headers,
        json={
            "candidate": {"industry": "fintech", "product": "payments"},
            "active": [{"industry": "fintech", "product": "payments"}],
        },
    )
    assert conflict.status_code == 200
    assert conflict.json()["verdict"] == "Potential conflict — review required"


def test_intel_endpoints(client, auth_headers):
    salary = client.post(
        "/api/v1/intel/salary", headers=auth_headers, json={"salaries": [100, 200, 300]}
    )
    assert salary.status_code == 200
    assert salary.json()["p50"] == 200.0

    conversion = client.post(
        "/api/v1/intel/conversion",
        headers=auth_headers,
        json={"stages": ["APPLIED", "INTERVIEW", "OFFER"]},
    )
    assert conversion.status_code == 200
    assert conversion.json()["counts"]["offer"] == 1

    roi = client.post(
        "/api/v1/intel/skill-roi",
        headers=auth_headers,
        json={
            "user_skills": ["python"],
            "jobs": [{"skills": ["python", "sql"], "salary_mid": 100000}],
            "candidate_skill": "sql",
        },
    )
    assert roi.status_code == 200
    assert roi.json()["unlocked_jobs"] == 1

    companies = client.post(
        "/api/v1/intel/companies",
        headers=auth_headers,
        json={
            "jobs": [
                {"company": "Acme", "salary_mid": 100},
                {"company": "Acme", "salary_mid": 200},
                {"company": "Globex", "salary_mid": 300},
            ]
        },
    )
    assert companies.status_code == 200
    top = companies.json()["companies"][0]
    assert top["company"] == "Acme"
    assert top["job_count"] == 2


def test_ltr_exploration_and_drift(client, auth_headers):
    exploration = client.post(
        "/api/v1/ranking/exploration",
        headers=auth_headers,
        json={
            "primary": [{"id": f"p{i}"} for i in range(15)],
            "exploration": [{"id": "e1"}],
            "top_k": 10,
        },
    )
    assert exploration.status_code == 200
    ranked = exploration.json()["ranked"]
    assert [item["id"] for item in ranked[:10]] == [f"p{i}" for i in range(10)]
    assert ranked[10]["exploration"] is False
    assert ranked[-1]["exploration"] is True

    drift = client.post(
        "/api/v1/models/drift",
        headers=auth_headers,
        json={"expected": [50, 30, 20], "actual": [10, 20, 70]},
    )
    assert drift.status_code == 200
    assert drift.json()["rollback"] is True


def test_v1_prefix_aliases_serve_the_same_handlers(client, auth_headers):
    for path in ("/api/v1/auth/me", "/v1/auth/me"):
        response = client.get(path, headers=auth_headers)
        assert response.status_code == 200
        assert response.json()["user_id"] == "route-test-user"

    assert client.get("/v1/capacity?budget_hours=10&active_hours=1,2", headers=auth_headers).status_code == 200


def test_new_routes_require_auth_in_production(client, monkeypatch):
    monkeypatch.setenv("APP_ENV", "production")
    monkeypatch.setenv("API_AUTH_TOKEN", "expected-secret")
    app_client = TestClient(main.create_app())
    for path in (
        "/api/v1/auth/me",
        "/api/v1/settings/preferences",
        "/api/v1/privacy/export",
        "/api/v1/privacy/deletion-status",
    ):
        assert app_client.get(path).status_code == 401
