"""Employer legitimacy scoring tests."""

from __future__ import annotations

from datetime import datetime, timezone

from backend.app.services.discovery import JobListing, Provenance, _compute_trust

ENDPOINT = "https://boards-api.greenhouse.io/v1/boards/acme/jobs?content=true"
NOW = datetime(2026, 1, 1, tzinfo=timezone.utc)


def _listings(count: int = 5) -> list[JobListing]:
    provenance = Provenance(source_url=ENDPOINT, retrieved_at=NOW.isoformat(), connector="greenhouse", board="acme")
    return [
        JobListing(
            external_id=str(index),
            title="Software Engineer",
            url=f"https://boards.greenhouse.io/acme/jobs/{index}",
            location="Remote",
            posted_at="2025-12-20T10:00:00+00:00",
            connector="greenhouse",
            provenance=provenance,
        )
        for index in range(count)
    ]


def test_ats_signals_alone_cap_employer_legitimacy():
    trust = _compute_trust(
        _listings(),
        host="boards-api.greenhouse.io",
        endpoint=ENDPOINT,
        payload_company_present=True,
        now=NOW,
    )
    assert trust.employer_legitimacy <= 0.55
    assert trust.employer_legitimacy < 1.0


def test_independent_verification_allows_full_legitimacy():
    trust = _compute_trust(
        _listings(),
        host="boards-api.greenhouse.io",
        endpoint=ENDPOINT,
        payload_company_present=True,
        now=NOW,
        independent_verification=True,
    )
    assert trust.employer_legitimacy == 1.0
