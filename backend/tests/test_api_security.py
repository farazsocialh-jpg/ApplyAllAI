"""Authentication, rate limiting and upload-size enforcement tests."""

from __future__ import annotations

from dataclasses import dataclass

import pytest

pytest.importorskip("fastapi")

from fastapi import HTTPException
from fastapi.testclient import TestClient

from backend.app import main
from backend.app.http_helpers import SlidingWindowRateLimiter


@dataclass
class _FakeClient:
    host: str


class _FakeRequest:
    def __init__(self, headers: dict[str, str] | None = None, host: str = "127.0.0.1") -> None:
        self.headers = headers or {}
        self.client = _FakeClient(host)


class _FakeFile:
    def __init__(self, data: bytes) -> None:
        self._data = data
        self._position = 0

    def read(self, size: int = -1) -> bytes:
        if size < 0:
            size = len(self._data) - self._position
        chunk = self._data[self._position : self._position + size]
        self._position += len(chunk)
        return chunk


class _FakeUpload:
    def __init__(self, data: bytes) -> None:
        self.file = _FakeFile(data)


@pytest.fixture(autouse=True)
def _reset_rate_limiter():
    main.rate_limiter.reset()
    yield
    main.rate_limiter.reset()


def test_health_is_public(monkeypatch):
    monkeypatch.delenv("API_AUTH_TOKEN", raising=False)
    monkeypatch.setenv("APP_ENV", "production")
    client = TestClient(main.create_app())
    assert client.get("/api/v1/health").status_code == 200


def test_protected_endpoints_reject_missing_or_invalid_token(monkeypatch):
    monkeypatch.setenv("APP_ENV", "production")
    monkeypatch.setenv("API_AUTH_TOKEN", "expected-secret")
    client = TestClient(main.create_app())

    assert client.post("/api/v1/profiles/import", data={"raw_text": "hello"}).status_code == 401
    assert (
        client.post(
            "/api/v1/discovery/scan?connector=greenhouse&board=acme",
            headers={"Authorization": "Bearer wrong-secret"},
        ).status_code
        == 401
    )


def test_valid_bearer_token_yields_opaque_caller_id(monkeypatch):
    monkeypatch.setenv("APP_ENV", "production")
    monkeypatch.setenv("API_AUTH_TOKEN", "expected-secret")

    caller = main._require_auth(_FakeRequest({"authorization": "Bearer expected-secret"}))
    assert caller.startswith("token:")
    assert "expected-secret" not in caller


def test_read_upload_rejects_more_than_ten_megabytes():
    oversized = b"x" * (main._MAX_UPLOAD_BYTES + 1)
    with pytest.raises(HTTPException) as excinfo:
        main._read_upload_sync(_FakeUpload(oversized), max_bytes=main._MAX_UPLOAD_BYTES)
    assert excinfo.value.status_code == 413
    assert excinfo.value.detail == "file too large"


def test_sliding_window_rate_limiter_returns_retry_after():
    now = [100.0]
    limiter = SlidingWindowRateLimiter(clock=lambda: now[0])
    assert limiter.check("caller", limit=2, window_seconds=60)[0] is True
    assert limiter.check("caller", limit=2, window_seconds=60)[0] is True
    allowed, retry_after = limiter.check("caller", limit=2, window_seconds=60)
    assert allowed is False
    assert 0 < retry_after <= 60
    now[0] += retry_after + 0.01
    assert limiter.check("caller", limit=2, window_seconds=60)[0] is True
