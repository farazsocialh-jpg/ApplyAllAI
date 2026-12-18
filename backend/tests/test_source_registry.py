from __future__ import annotations

import pytest

from backend.app.services.source_registry import (
    CountryRecord,
    SourceRecord,
    VerificationStatus,
    find_duplicates,
    validate_source_records,
)


def _record(**kw):
    base = dict(
        source_id="greenhouse:stripe",
        employer_or_provider="Stripe",
        category="public_ats",
        official_website="https://stripe.com",
        career_page="https://stripe.com/jobs",
        ats_provider="greenhouse",
        country_coverage=["US", "GB"],
        collection_method="ats_endpoint",
    )
    base.update(kw)
    return SourceRecord(**base)


def test_valid_record_defaults_to_identified():
    r = _record()
    assert r.verification_status == VerificationStatus.IDENTIFIED
    assert r.is_active_integration() is False


def test_advance_forward():
    r = _record()
    r2 = r.advance(VerificationStatus.ACCESS_CHECKED)
    assert r2.verification_status == VerificationStatus.ACCESS_CHECKED
    # original unchanged
    assert r.verification_status == VerificationStatus.IDENTIFIED


def test_cannot_advance_backwards():
    r = _record(verification_status=VerificationStatus.ACCESS_CHECKED)
    with pytest.raises(ValueError):
        r.advance(VerificationStatus.IDENTIFIED)


def test_active_requires_successful_collection():
    with pytest.raises(ValueError):
        _record(
            verification_status=VerificationStatus.LIVE_INGESTION_VERIFIED,
        )


def test_active_with_timestamp():
    from datetime import datetime, timezone

    r = _record(
        verification_status=VerificationStatus.LIVE_INGESTION_VERIFIED,
        last_successful_collection_at=datetime.now(timezone.utc),
    )
    assert r.is_active_integration() is True


def test_duplicate_detection():
    a = _record(source_id="a")
    b = _record(source_id="b")  # same employer + countries
    assert find_duplicates([a, b]) == [("a", "b")]


def test_validate_duplicate_source_ids():
    a = _record(source_id="x")
    b = _record(source_id="x")
    errs = validate_source_records([a, b])
    assert any("duplicate source_id" in e for e in errs)


def test_country_record_validation():
    c = CountryRecord(country_code="us", country_name="United States", default_currency="usd")
    assert c.country_code == "US"
    assert c.default_currency == "USD"


def test_transition_table_no_backward():
    # PERIODICALLY_HEALTHY can only stay
    assert VerificationStatus.PERIODICALLY_HEALTHY.can_advance_to(VerificationStatus.PERIODICALLY_HEALTHY)
    assert not VerificationStatus.PERIODICALLY_HEALTHY.can_advance_to(VerificationStatus.IDENTIFIED)
