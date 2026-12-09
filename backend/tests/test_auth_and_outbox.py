"""Auth, JWT and tenant outbox/feed helpers.

These tests use only stdlib + pytest so they pass in the minimal CI job where
only pydantic and pytest are installed.  The FastAPI endpoint test is skipped
automatically when FastAPI/httpx are absent.
"""

from __future__ import annotations

import uuid

import pytest

from backend.app.auth import (
    AuthStore,
    decode_jwt,
    hash_password,
    issue_jwt,
    verify_password,
)
from backend.app.db import RLS_SCHEMA_SQL, TenantStore


@pytest.fixture(autouse=True)
def fixed_jwt_secret(monkeypatch):
    monkeypatch.setenv("JWT_SECRET", "test-jwt-secret-not-for-production")
    monkeypatch.delenv("APP_ENV", raising=False)


# ---------------------------------------------------------------------------
# Auth lifecycle
# ---------------------------------------------------------------------------


def test_register_login_refresh_rotation_and_logout():
    store = AuthStore()
    user, access, refresh = store.register("ada@example.com", "correct-horse", "Ada Lovelace")

    payload = decode_jwt(access)
    assert payload is not None
    assert payload["sub"] == user.user_id
    assert payload["typ"] == "access"

    login = store.login("ADA@EXAMPLE.COM", "correct-horse")
    assert login is not None
    user_id, login_access, login_refresh = login
    assert user_id == user.user_id
    assert decode_jwt(login_access)["sub"] == user.user_id
    assert store.login("ada@example.com", "wrong-password") is None

    rotated = store.refresh(refresh)
    assert rotated is not None
    new_access, new_refresh = rotated
    assert decode_jwt(new_access)["sub"] == user.user_id

    # Refresh tokens are single use: the old one is revoked after rotation.
    assert store.refresh(refresh) is None
    # Logout revokes the current refresh token.
    store.logout(new_refresh)
    assert store.refresh(new_refresh) is None


def test_register_rejects_duplicates_and_invalid_input():
    store = AuthStore()
    store.register("a@example.com", "password123", "A")

    with pytest.raises(FileExistsError):
        store.register("a@example.com", "password123", "A")
    with pytest.raises(ValueError):
        store.register("not-an-email", "password123", "A")
    with pytest.raises(ValueError):
        store.register("b@example.com", "short", "B")
    with pytest.raises(ValueError):
        store.register("c@example.com", "password123", "   ")


def test_password_hash_roundtrip():
    stored = hash_password("s3cret-pass")
    assert stored.startswith("pbkdf2_sha256$") or stored.startswith("$argon2")
    assert verify_password("s3cret-pass", stored) is True
    assert verify_password("nope", stored) is False


# ---------------------------------------------------------------------------
# JWT validation
# ---------------------------------------------------------------------------


def test_decode_jwt_rejects_tampered_and_expired_tokens():
    token = issue_jwt("user-1", ttl_seconds=60)
    header, payload, signature = token.split(".")
    replacement = "A" if signature[-1] != "A" else "B"
    tampered = f"{header}.{payload}.{signature[:-1]}{replacement}"

    assert decode_jwt(tampered) is None
    assert decode_jwt("not-a-jwt") is None
    assert decode_jwt(issue_jwt("user-1", ttl_seconds=-1)) is None
    assert decode_jwt(issue_jwt("user-1", token_type="refresh"), expected_type="access") is None
    assert decode_jwt(token) is not None


# ---------------------------------------------------------------------------
# Tenant outbox / feed store
# ---------------------------------------------------------------------------


def test_replay_outbox_is_idempotent_and_tenant_isolated():
    store = TenantStore()
    events = [{"event_id": "e1"}, {"event_id": "e2"}, {"event_id": "  "}, {}]

    assert store.replay_outbox("user_a", events) == ["e1", "e2"]
    # Replaying the same batch is idempotent and never duplicates ids.
    assert store.replay_outbox("user_a", events) == ["e1", "e2"]

    # A different tenant has its own seen-set and cannot see user_a's feed.
    assert store.replay_outbox("user_b", events) == ["e1", "e2"]
    store.save_feed("user_a", [{"job_id": "a1"}])
    store.save_feed("user_b", [{"job_id": "b1"}])
    assert store.get_feed("user_a") == [{"job_id": "a1"}]
    assert store.get_feed("user_b") == [{"job_id": "b1"}]
    assert store.get_feed("user_c") == []


def test_rls_schema_covers_all_tenant_tables():
    for table in ("users", "master_profiles", "outbox_events", "jobs"):
        assert f"CREATE TABLE IF NOT EXISTS {table}" in RLS_SCHEMA_SQL
    assert "ENABLE ROW LEVEL SECURITY" in RLS_SCHEMA_SQL
    assert "app.current_user_id" in RLS_SCHEMA_SQL


# ---------------------------------------------------------------------------
# HTTP wiring (skipped in the minimal CI environment)
# ---------------------------------------------------------------------------


def test_http_auth_outbox_and_feed_endpoints():
    pytest.importorskip("fastapi")
    pytest.importorskip("httpx")
    from fastapi.testclient import TestClient

    from backend.app.main import create_app

    client = TestClient(create_app())
    email = f"ci-{uuid.uuid4().hex}@example.com"

    registered = client.post(
        "/api/v1/auth/register",
        json={"email": email, "password": "password123", "full_name": "CI User"},
    )
    assert registered.status_code == 201
    body = registered.json()
    assert body["user_id"]
    assert body["access_token"] and body["refresh_token"]

    duplicate = client.post(
        "/api/v1/auth/register",
        json={"email": email, "password": "password123", "full_name": "CI User"},
    )
    assert duplicate.status_code == 409

    login = client.post(
        "/api/v1/auth/login",
        json={"email": email, "password": "password123"},
    )
    assert login.status_code == 200
    access = login.json()["access_token"]
    refresh = login.json()["refresh_token"]

    refreshed = client.post("/api/v1/auth/refresh", json={"refresh_token": refresh})
    assert refreshed.status_code == 200
    new_refresh = refreshed.json()["refresh_token"]
    assert client.post("/api/v1/auth/refresh", json={"refresh_token": refresh}).status_code == 401

    headers = {"Authorization": f"Bearer {access}"}
    replay = client.post(
        "/api/v1/outbox/replay",
        json={"events": [{"event_id": "evt-1"}, {"event_id": "evt-2"}]},
        headers=headers,
    )
    assert replay.status_code == 200
    assert replay.json()["acked_ids"] == ["evt-1", "evt-2"]

    feed = client.get("/api/v1/radar/feed", headers=headers)
    assert feed.status_code == 200
    assert feed.json() == {"listings": []}

    logout = client.post("/api/v1/auth/logout", json={"refresh_token": new_refresh})
    assert logout.status_code == 204
    assert client.post(
        "/api/v1/auth/refresh",
        json={"refresh_token": new_refresh},
    ).status_code == 401
