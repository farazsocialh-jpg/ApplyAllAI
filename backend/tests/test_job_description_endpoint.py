"""Tests for the lazy /api/v1/jobs/description endpoint."""

import pytest


def test_job_description_endpoint_returns_row(monkeypatch):
    pytest.importorskip("fastapi")
    from fastapi.testclient import TestClient

    from backend.app import main
    from backend.app.services import job_search

    monkeypatch.delenv("API_AUTH_TOKEN", raising=False)
    monkeypatch.setenv("APP_ENV", "test")
    main.rate_limiter.reset()
    monkeypatch.setattr(
        job_search,
        "get_hf_job_description",
        lambda country, category, job_id: {
            "job_id": job_id,
            "description_text": "full description text",
            "description": "full description text",
        },
    )

    client = TestClient(main.create_app())
    response = client.get(
        "/api/v1/jobs/description",
        params={"country": "us", "category": "data_ai", "job_id": "j1"},
    )
    assert response.status_code == 200
    body = response.json()
    assert body["job_id"] == "j1"
    assert body["description"] == "full description text"

    # Second call should be served from cache without invoking the worker again.
    calls = {"n": 0}

    def counting(country, category, job_id):
        calls["n"] += 1
        return None

    monkeypatch.setattr(job_search, "get_hf_job_description", counting)
    cached = client.get(
        "/api/v1/jobs/description",
        params={"country": "US", "category": "data_ai", "job_id": "j1"},
    )
    assert cached.status_code == 200
    assert calls["n"] == 0


def test_job_description_endpoint_returns_404(monkeypatch):
    pytest.importorskip("fastapi")
    from fastapi.testclient import TestClient

    from backend.app import main
    from backend.app.services import job_search

    monkeypatch.delenv("API_AUTH_TOKEN", raising=False)
    monkeypatch.setenv("APP_ENV", "test")
    main.rate_limiter.reset()
    monkeypatch.setattr(job_search, "get_hf_job_description", lambda *a, **k: None)

    client = TestClient(main.create_app())
    response = client.get(
        "/api/v1/jobs/description",
        params={"country": "US", "category": "data_ai", "job_id": "missing"},
    )
    assert response.status_code == 404