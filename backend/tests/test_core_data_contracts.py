"""Phase 1 contract tests: Android (Kotlin) and backend (Pydantic) must agree.

The Kotlin half is ``core/.../contracts/JobContracts.kt``; the Python half is
``backend/app/contracts.py``. These tests fail if either side drifts.
"""

from __future__ import annotations

import re
from pathlib import Path

import pytest

from backend.app import contracts

KOTLIN_CONTRACTS = Path("core/src/main/kotlin/com/jobradar/core/contracts/JobContracts.kt")
KOTLIN_PRIVACY_CONTRACTS = Path(
    "core/src/main/kotlin/com/jobradar/core/contracts/PrivacyContracts.kt"
)


def _kotlin_enum_values(name: str) -> list[str]:
    text = (
        KOTLIN_CONTRACTS.read_text(encoding="utf-8")
        + "\n"
        + KOTLIN_PRIVACY_CONTRACTS.read_text(encoding="utf-8")
    )
    match = re.search(rf"enum class {name}\(val wire: String\) \{{(.*?)\n\}}", text, re.S)
    assert match, f"enum {name} not found in {KOTLIN_CONTRACTS}"
    return re.findall(r'\w+\("([^"]+)"\)', match.group(1))


PAIRS = [
    ("EligibilityState", contracts.EligibilityState),
    ("SponsorshipState", contracts.SponsorshipState),
    ("SponsorLicence", contracts.SponsorLicence),
    ("RemoteScope", contracts.RemoteScope),
    ("WorkArrangement", contracts.WorkArrangement),
    ("EmploymentTypeCanonical", contracts.EmploymentTypeCanonical),
    ("FactSource", contracts.FactSource),
    ("RequirementStrength", contracts.RequirementStrength),
    ("ProcessingMode", contracts.ProcessingMode),
]


@pytest.mark.parametrize("kotlin_name,python_enum", PAIRS)
def test_kotlin_and_python_wire_vocabularies_match(kotlin_name, python_enum):
    kotlin_values = _kotlin_enum_values(kotlin_name)
    python_values = [member.value for member in python_enum]
    assert kotlin_values == python_values, (
        f"{kotlin_name} drifted between Kotlin and Python: "
        f"kotlin={kotlin_values} python={python_values}"
    )


def test_unknown_values_never_become_positive():
    for value in (None, "", "maybe", "yes", "unknown-ish", 7):
        assert contracts.eligibility_state(value) is contracts.EligibilityState.UNCLEAR
        assert contracts.sponsorship_state(value) is contracts.SponsorshipState.UNKNOWN
        assert contracts.remote_scope(value) is contracts.RemoteScope.UNCLEAR
        assert contracts.work_arrangement(value) is contracts.WorkArrangement.UNKNOWN
        assert (
            contracts.employment_type_canonical(value)
            is contracts.EmploymentTypeCanonical.UNKNOWN
        )
        assert contracts.requirement_strength(value) is contracts.RequirementStrength.UNKNOWN


def test_wire_values_round_trip_and_are_case_insensitive():
    assert contracts.sponsorship_state(" provided ") is contracts.SponsorshipState.PROVIDED
    assert contracts.eligibility_state("not_eligible") is contracts.EligibilityState.NOT_ELIGIBLE
    assert contracts.work_arrangement("REMOTE") is contracts.WorkArrangement.REMOTE
    assert (
        contracts.employment_type_canonical("Full-Time")
        is contracts.EmploymentTypeCanonical.FULL_TIME
    )


def test_contract_view_defaults_are_neutral():
    facts = contracts.contract_view({"title": "Analyst"})
    assert facts["sponsorship"] == "UNKNOWN"
    assert facts["eligibility"] == "UNCLEAR"
    assert facts["remote_scope"] == "UNCLEAR"
    assert facts["remote_countries"] == []
    assert facts["salary_currency"] is None
    assert facts["first_seen_at"] is None
    assert facts["last_verified_at"] is None
    assert facts["match_score_advisory"] is True


def test_stated_sponsorship_requires_evidence():
    with pytest.raises(ValueError):
        contracts.Sponsorship(state=contracts.SponsorshipState.PROVIDED)

    decided = contracts.Sponsorship(
        state=contracts.SponsorshipState.PROVIDED,
        evidence=[{"source": "posting_text", "method": "SOURCE"}],
    )
    assert decided.state is contracts.SponsorshipState.PROVIDED


def test_not_eligible_requires_a_blocker():
    with pytest.raises(ValueError):
        contracts.Eligibility(state=contracts.EligibilityState.NOT_ELIGIBLE)


def test_country_scope_requires_a_country():
    with pytest.raises(ValueError):
        contracts.RemoteEligibility(scope=contracts.RemoteScope.COUNTRY)


def test_salary_currency_is_iso_or_absent():
    assert contracts.currency_code("gbp") == "GBP"
    assert contracts.currency_code("dollars") is None
    assert contracts.currency_code(None) is None

    with pytest.raises(ValueError):
        contracts.SalaryRange(min=1, max=2, currency="DOLLARS")

    usd = contracts.SalaryRange(min=60_000, max=80_000, currency="usd")
    assert usd.currency == "USD"
    assert usd.comparable_with(contracts.SalaryRange(min=1, max=2, currency="USD"))
    assert not usd.comparable_with(contracts.SalaryRange(min=1, max=2, currency="QAR"))
    assert not usd.comparable_with(contracts.SalaryRange(min=1, max=2))


def test_search_listing_carries_contract_fields():
    from backend.app.services.job_search import _listing

    listing = _listing(
        {
            "id": "job-1",
            "title": "Data Engineer",
            "company": "Acme",
            "description": "Build pipelines.",
            "job_url": "https://example.com/jobs/1",
            "salary_min": 60000,
            "salary_max": 80000,
            "salary_currency": "usd",
        }
    )

    facts = contracts.JobContractFacts.model_validate(listing)
    assert facts.sponsorship is contracts.SponsorshipState.UNKNOWN
    assert facts.eligibility is contracts.EligibilityState.UNCLEAR
    assert facts.remote_scope is contracts.RemoteScope.UNCLEAR
    assert facts.salary_currency == "USD"
    assert facts.match_score_advisory is True
    assert facts.first_seen_at is None


def test_listing_does_not_invent_positive_states():
    from backend.app.services.job_search import _listing

    listing = _listing(
        {
            "id": "job-2",
            "title": "Analyst",
            "company": "Acme",
            "description": "",
            "job_url": "https://example.com/jobs/2",
            "sponsorship": "possibly",
            "eligibility": "sure",
            "remote_scope": "everywhere",
            "remote_countries": ["gb", "ie", "not-a-code"],
        }
    )

    assert listing["sponsorship"] == "UNKNOWN"
    assert listing["eligibility"] == "UNCLEAR"
    assert listing["remote_scope"] == "UNCLEAR"
    assert listing["remote_countries"] == ["GB", "IE"]
