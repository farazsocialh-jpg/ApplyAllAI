from __future__ import annotations

from backend.app.services.remote_eligibility import (
    WorkArrangement,
    classify_remote,
    is_eligible,
)


def test_worldwide_remote():
    e = classify_remote("This is a fully remote position, work from anywhere in the world.")
    assert e.arrangement == WorkArrangement.FULLY_REMOTE
    assert e.worldwide is True
    assert e.restricted is False


def test_country_restricted_remote():
    e = classify_remote("Remote role, must be located in Germany.")
    assert e.arrangement == WorkArrangement.FULLY_REMOTE
    assert e.restricted is True
    assert "DE" in e.allowed_countries


def test_hybrid():
    e = classify_remote("Hybrid: 3 days in office.")
    assert e.arrangement == WorkArrangement.HYBRID


def test_onsite():
    e = classify_remote("On-site position in Berlin.")
    assert e.arrangement == WorkArrangement.ONSITE


def test_eligibility_country_mismatch():
    e = classify_remote("Remote role, must be located in Germany.")
    ok, reason = is_eligible(e, user_country="US", remote_only=True)
    assert ok is False


def test_eligibility_ok():
    e = classify_remote("Remote role, must be located in Germany.")
    ok, _ = is_eligible(e, user_country="DE", remote_only=True)
    assert ok is True


def test_remote_not_worldwide():
    e = classify_remote("Remote position available.")
    # A bare "remote" must not be treated as worldwide.
    assert e.worldwide is False
