"""Contract test: Android client endpoints must exist in OpenAPI v1 schema.

This keeps the Android HTTP clients and backend OpenAPI in sync without adding
Ktor to the app build. It validates the v1 surface the app actually calls.
"""
from __future__ import annotations

import re
from pathlib import Path

import pytest

fastapi = pytest.importorskip("fastapi")
from backend.app import main


# (method, path) pairs used by Android clients.
ANDROID_ENDPOINTS = {
    ("post", "/api/v1/auth/register"),
    ("post", "/api/v1/auth/login"),
    ("post", "/api/v1/auth/google"),
    ("post", "/api/v1/auth/refresh"),
    ("post", "/api/v1/outbox/replay"),
    ("post", "/api/v1/sync/outbox"),
    ("get", "/api/v1/radar/feed"),
    ("get", "/api/v1/personas/{persona_id}"),
    ("delete", "/api/v1/personas/{persona_id}"),
    ("get", "/api/v1/applications/{application_id}/interviews"),
    ("get", "/api/v1/applications/{application_id}/interviews/{interview_id}"),
    ("delete", "/api/v1/applications/{application_id}/interviews/{interview_id}"),
    ("get", "/api/v1/applications/{application_id}/offers"),
    ("patch", "/api/v1/applications/{application_id}/offers/{offer_id}"),
    ("delete", "/api/v1/applications/{application_id}/offers/{offer_id}"),
    ("get", "/api/v1/applications/{application_id}/outreach-drafts"),
    ("delete", "/api/v1/applications/{application_id}/outreach-drafts/{draft_id}"),
    ("post", "/api/v1/discovery/scan"),
    ("post", "/api/v1/jobs/search"),
    ("post", "/api/v1/explore"),
    ("get", "/api/v1/jobs/search"),
    ("get", "/api/v1/health"),
    ("get", "/api/v1/geo/countries"),
    ("get", "/api/v1/geo/cities"),
    ("post", "/api/v1/profiles/import"),
    ("post", "/api/v1/cv/parse"),
    ("post", "/api/v1/billing/verify-play"),
}

ANDROID_SOURCE_FILES = [
    Path("app/src/main/java/com/jobradar/app/data/AuthClient.kt"),
    Path("app/src/main/java/com/jobradar/app/data/DiscoveryClient.kt"),
    Path("app/src/main/java/com/jobradar/app/data/OutboxSyncWorker.kt"),
    Path("app/src/main/java/com/jobradar/app/data/CvImportClient.kt"),
]


def _route_methods_paths() -> dict[str, set[str]]:
    app = main.create_app()
    routes: dict[str, set[str]] = {}
    for route in app.routes:
        path = getattr(route, "path", None)
        methods = getattr(route, "methods", None) or set()
        if not path:
            continue
        routes.setdefault(path, set()).update(m.lower() for m in methods if m not in {"HEAD", "OPTIONS"})
    return routes


def test_android_used_endpoints_exist_in_openapi_v1():
    routes = _route_methods_paths()
    missing = []
    for method, path in sorted(ANDROID_ENDPOINTS):
        methods = routes.get(path, set())
        if method not in methods:
            missing.append(f"{method.upper()} {path} (available: {sorted(methods)})")
    assert not missing, "Android/OpenAPI contract drift:\n" + "\n".join(missing)


def test_android_source_endpoint_strings_are_covered_by_contract():
    # Guard against adding a new /api/v1/ call in Android clients without
    # updating the contract map above.
    found: set[str] = set()
    for rel in ANDROID_SOURCE_FILES:
        text = rel.read_text(encoding="utf-8")
        found.update(re.findall(r"/api/v1/[a-zA-Z0-9_./{}-]+", text))
    # normalize dynamic segments
    normalized = {p.replace("${'$'}base", "") for p in found}
    declared_paths = {path for _, path in ANDROID_ENDPOINTS}
    # Allow only declared v1 paths (or prefixes already represented).
    unexpected = {p for p in normalized if p not in declared_paths}
    assert not unexpected, (
        "Android client references v1 endpoints not declared in contract test: "
        f"{sorted(unexpected)}"
    )


def test_v1_paths_have_v1_aliases_for_documented_spec_routes():
    routes = _route_methods_paths()
    # Existing app expects /v1 aliases for /api/v1 routes.
    # Exclude openapi and docs from the alias check since they are fastapi standard documentation routes.
    api_v1 = [p for p in routes if p.startswith("/api/v1/") and p not in {"/api/v1/openapi.json", "/api/v1/docs"}]
    missing_alias = []
    for p in api_v1:
        alias = "/v1/" + p[len("/api/v1/") :]
        if alias not in routes:
            missing_alias.append((p, alias))
    assert not missing_alias, f"Missing /v1 aliases: {missing_alias[:10]}"
