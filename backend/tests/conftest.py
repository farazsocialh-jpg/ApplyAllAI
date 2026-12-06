"""Offline fixtures: no network, no GPU, no model downloads."""

from __future__ import annotations

import socket
from datetime import datetime, timezone

import pytest

from backend.app.services.discovery import (
    GreenhouseScanner,
    LeverScanner,
    SafeFetcher,
)

PUBLIC_IP = "93.184.216.34"


def pytest_configure(config):
    """Silence only fastapi's third-party TestClient/httpx deprecation note."""
    config.addinivalue_line(
        "filterwarnings",
        "ignore:Using `httpx` with `starlette.testclient` is deprecated"
        ":starlette.exceptions.StarletteDeprecationWarning",
    )


class RecordingResolver:
    """DNS resolver stub returning a public address for every hostname."""

    def __init__(self, ip: str = PUBLIC_IP) -> None:
        self.ip = ip
        self.calls: list[str] = []

    def __call__(self, host: str, port: int | None = None):
        self.calls.append(host)
        if self.ip == "REFUSE":
            raise OSError("simulated DNS failure")
        return [
            (
                socket.AF_INET,
                socket.SOCK_STREAM,
                6,
                "",
                (self.ip, port or 443),
            )
        ]


class FakeFetcher:
    """Records URLs and returns a canned JSON payload; never touches network."""

    def __init__(self, payload: object) -> None:
        self.payload = payload
        self.urls: list[str] = []
        self.calls = 0

    def get_json(self, url: str):
        self.urls.append(url)
        self.calls += 1
        return self.payload


@pytest.fixture
def public_resolver() -> RecordingResolver:
    return RecordingResolver()


@pytest.fixture
def private_resolver() -> RecordingResolver:
    return RecordingResolver("10.0.0.7")


@pytest.fixture
def fixed_clock():
    return lambda: datetime(2026, 1, 1, tzinfo=timezone.utc)


@pytest.fixture
def greenhouse_payload():
    return {
        "company": "Acme Robotics",
        "jobs": [
            {
                "id": 101,
                "title": "Senior Android Engineer",
                "absolute_url": "https://boards.greenhouse.io/acme/jobs/101",
                "location": {"name": "Remote - EU"},
                "updated_at": "2025-12-20T10:00:00Z",
            },
            {
                "id": 102,
                "title": "Backend Engineer",
                "absolute_url": "https://boards.greenhouse.io/acme/jobs/102",
                "location": {"name": "Berlin"},
                "updated_at": "2025-11-15T10:00:00Z",
            },
        ],
    }


@pytest.fixture
def greenhouse_scanner(public_resolver, greenhouse_payload, fixed_clock):
    fetcher = FakeFetcher(greenhouse_payload)
    scanner = GreenhouseScanner(fetcher=fetcher, resolver=public_resolver, clock=fixed_clock)
    return scanner, fetcher


@pytest.fixture
def lever_scanner(public_resolver, fixed_clock):
    payload = [
        {
            "id": "l1",
            "text": "Staff Engineer",
            "hostedUrl": "https://jobs.lever.co/acme/l1",
            "categories": {"location": "London"},
            "createdAt": 1767139200000,  # 2025-12-31
        }
    ]
    fetcher = FakeFetcher(payload)
    return LeverScanner(fetcher=fetcher, resolver=public_resolver, clock=fixed_clock), fetcher
