from __future__ import annotations

from backend.app.services.sponsorship import (
    SponsorshipStatus,
    classify_sponsorship,
)


def test_not_mentioned():
    ev = classify_sponsorship("We are hiring a backend engineer.")
    assert ev.status == SponsorshipStatus.NOT_MENTIONED
    assert ev.evidence_text is None


def test_confirmed_available():
    ev = classify_sponsorship("Visa sponsorship is available for this role.")
    assert ev.status == SponsorshipStatus.CONFIRMED_AVAILABLE
    assert ev.evidence_text is not None


def test_confirmed_unavailable():
    ev = classify_sponsorship("We are unable to sponsor visas for this position.")
    assert ev.status == SponsorshipStatus.CONFIRMED_UNAVAILABLE


def test_work_auth_required():
    ev = classify_sponsorship("Applicants must be authorized to work in the US.")
    assert ev.status == SponsorshipStatus.WORK_AUTHORIZATION_REQUIRED


def test_conflicting_is_uncertain():
    ev = classify_sponsorship("Visa sponsorship available. We do not sponsor visas for contractors.")
    assert ev.status == SponsorshipStatus.UNCERTAIN


def test_empty_text():
    ev = classify_sponsorship("")
    assert ev.status == SponsorshipStatus.NOT_MENTIONED


def test_never_converts_not_mentioned():
    ev = classify_sponsorship("Great company, great culture.")
    assert ev.status != SponsorshipStatus.CONFIRMED_AVAILABLE
