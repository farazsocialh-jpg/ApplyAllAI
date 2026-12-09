"""v2.4 contract fixes: timezone preference and server-side cover-letter PDFs."""

from __future__ import annotations

import base64
import json
import uuid

import pytest

pytest.importorskip("fastapi")

from fastapi.testclient import TestClient

from backend.app import api_v24, main
from backend.app.auth import issue_jwt
from backend.app.services import typst_compiler
from backend.app.services.typst_compiler import CompileResult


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
    user = f"contract-{uuid.uuid4().hex}"
    token = issue_jwt(user, ttl_seconds=600, token_type="access")
    return {"Authorization": f"Bearer {token}"}


RESUME = {
    "full_name": "Ada Lovelace",
    "headline": "Staff Android Engineer",
    "email": "ada@example.com",
    "summary": "Platform engineer with 10 years of Android experience.",
    "skills": ["Kotlin", "Jetpack Compose"],
    "experience": [
        {
            "title": "Staff Engineer",
            "company": "Acme Robotics",
            "period": "2021 -- Present",
            "bullets": ["Led the platform migration to Compose."],
        }
    ],
    "education": [{"degree": "BSc Computer Science", "school": "Cambridge", "year": "2014"}],
}


COVER_LETTER = {
    "full_name": "Ada Lovelace",
    "company": "Acme Robotics",
    "role": "Staff Android Engineer",
    "body": (
        "I am applying for the Staff Android Engineer role at Acme Robotics.\n\n"
        "My analytical engine work maps directly to your platform roadmap."
    ),
}


def test_preferences_timezone_defaults_and_persists(client, auth_headers):
    defaults = client.get("/api/v1/settings/preferences", headers=auth_headers)
    assert defaults.status_code == 200
    assert defaults.json()["timezone"] == "UTC"

    patched = client.patch(
        "/api/v1/settings/preferences",
        headers=auth_headers,
        json={"timezone": "Asia/Qatar"},
    )
    assert patched.status_code == 200
    assert patched.json()["timezone"] == "Asia/Qatar"

    persisted = client.get("/api/v1/settings/preferences", headers=auth_headers)
    assert persisted.json()["timezone"] == "Asia/Qatar"


def test_preferences_reject_invalid_timezone(client, auth_headers):
    response = client.patch(
        "/api/v1/settings/preferences",
        headers=auth_headers,
        json={"timezone": "Mars/Olympus_Mons"},
    )
    assert response.status_code == 400
    assert "timezone" in response.json()["detail"]

    unchanged = client.get("/api/v1/settings/preferences", headers=auth_headers)
    assert unchanged.json()["timezone"] == "UTC"


def test_cover_letter_export_compiles_and_presigns(client, auth_headers, monkeypatch):
    pdf = b"%PDF-1.4\n% compiled cover letter\n"
    seen: list[str] = []

    def fake_compile(source: str, *, template: str = "") -> CompileResult:
        seen.append(template)
        return CompileResult(
            ok=True,
            reason="compiled",
            source_sha256="0" * 64,
            pdf_bytes=pdf,
            template=template,
        )

    monkeypatch.setattr(api_v24, "compile_pdf", fake_compile)
    response = client.post(
        "/api/v1/cover-letter-exports", headers=auth_headers, json=COVER_LETTER
    )
    assert response.status_code == 201
    body = response.json()
    assert body["kind"] == "cover_letter"
    assert body["compile"]["ok"] is True
    assert body["compile"]["reason"] == "compiled"
    assert body["compile"]["pdf_size"] == len(pdf)
    assert body["presigned"]["url"]
    assert main._v24_deps().object_store.get(body["presigned"]["key"]) == pdf
    assert seen == ["classic"]


def test_cover_letter_export_falls_back_without_typst(client, auth_headers, monkeypatch):
    monkeypatch.setattr(typst_compiler, "typst_binary", lambda: None)
    response = client.post(
        "/api/v1/cover-letter-exports", headers=auth_headers, json=COVER_LETTER
    )
    assert response.status_code == 201
    body = response.json()
    assert body["compile"]["ok"] is False
    assert body["compile"]["reason"] == "typst_unavailable"
    assert "presigned" not in body
    assert body["source"]


def test_cv_export_pdf_returns_compiled_pdf_and_ats_report(client, auth_headers, monkeypatch):
    pdf = b"%PDF-1.4\n% compiled cv\n%%EOF"

    def fake_compile(source: str, *, template: str = "") -> CompileResult:
        return CompileResult(
            ok=True,
            reason="compiled",
            source_sha256="1" * 64,
            pdf_bytes=pdf,
            template=template,
        )

    monkeypatch.setattr(typst_compiler, "compile_pdf", fake_compile)
    response = client.post(
        "/api/v1/cv/export-pdf",
        headers=auth_headers,
        json={"resume": RESUME, "template": "modern"},
    )
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("application/pdf")
    assert response.content == pdf
    assert response.headers["x-typst-status"] == "compiled"
    assert response.headers["x-typst-template"] == "modern"
    assert float(response.headers["x-ats-score"]) >= 0.0
    report = json.loads(base64.b64decode(response.headers["x-ats-report"]))
    assert report["label"] == "Tested against internal parser checks"
    assert report["findings"]


def test_cv_export_pdf_falls_back_to_json_without_typst(client, auth_headers, monkeypatch):
    monkeypatch.setattr(typst_compiler, "typst_binary", lambda: None)
    response = client.post(
        "/api/v1/cv/export-pdf",
        headers=auth_headers,
        json={"resume": RESUME, "template": "classic"},
    )
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("application/json")
    assert response.headers["x-typst-status"] == "typst_unavailable"
    body = response.json()
    assert body["ok"] is False
    assert body["reason"] == "typst_unavailable"
    assert "Ada Lovelace" in body["source"]
    assert "Kotlin" in body["source"]


def test_cv_export_pdf_rejects_unknown_template(client, auth_headers):
    response = client.post(
        "/api/v1/cv/export-pdf",
        headers=auth_headers,
        json={"resume": RESUME, "template": "nope"},
    )
    assert response.status_code == 400


def test_cover_letter_export_can_skip_compilation(client, auth_headers):
    response = client.post(
        "/api/v1/cover-letter-exports",
        headers=auth_headers,
        json={**COVER_LETTER, "compile": False},
    )
    assert response.status_code == 201
    body = response.json()
    assert body["compile"]["ok"] is False
    assert body["compile"]["reason"] == "compile_skipped"
    assert "presigned" not in body
