"""Phase 2 acceptance tests: eligibility, remote scope and sponsorship.

Each test states the scenario, the expected state and the evidence that must
back it. No test accepts a positive state that the data does not support.
"""

from __future__ import annotations

import pytest

from backend.app.services import (
    job_search,
    regions,
    remote_scope,
    sponsor_register,
    sponsorship,
)
from backend.app.services import search as eligibility


def _policy(**overrides) -> "eligibility.EligibilityPolicy":
    base = dict(
        locations=frozenset(),
        remote_ok=True,
        work_authorisations=frozenset(),
        residence_country=None,
        sponsorship_needed=False,
    )
    base.update(overrides)
    return eligibility.EligibilityPolicy(**base)


def _job(**overrides) -> dict:
    base = {
        "id": "job-1",
        "title": "Data Engineer",
        "company": "Acme",
        "description": "Build pipelines.",
        "job_url": "https://example.com/jobs/1",
        "remote": False,
        "work_mode": "onsite",
        "country": "GB",
        "sponsorship": "UNKNOWN",
    }
    base.update(overrides)
    return base


# ---------------------------------------------------------------------------
# Scenario 1: a posting that demands an existing right to work
# ---------------------------------------------------------------------------


def test_posting_that_requires_existing_authorisation_is_not_eligible():
    job = _job(
        description="You must have the right to work in the UK. We are unable to sponsor visas.",
    )
    fields = sponsorship.sponsorship_for_job(job)
    assert fields["sponsorship"] == "NOT_PROVIDED"
    assert fields["requires_existing_work_authorisation"] is True
    assert any(
        e["quote"] == "unable to sponsor" and e["location"] == "description"
        for e in fields["sponsorship_evidence"]
    )

    job.update(fields)
    decision = eligibility.evaluate_eligibility(job, _policy(sponsorship_needed=True))

    assert decision.state == eligibility.NOT_ELIGIBLE
    assert decision.eligible is False
    assert "existing_work_authorisation_required" in decision.blockers
    assert decision.evidence, "a rejection must carry evidence"


def test_licensed_employer_does_not_make_the_vacancy_sponsor():
    register = sponsor_register.SponsorRegister(["Acme Analytics Ltd", "Globex Plc"])
    job = _job(description="No visa sponsorship is available for this role.")
    fields = sponsorship.sponsorship_for_job(job)
    assert fields["sponsorship"] == "NOT_PROVIDED"

    licence, evidence = register.licence_for("ACME ANALYTICS LIMITED")
    assert licence == "LICENSED"
    assert evidence[0]["source"] == "uk_sponsor_register"

    job.update(fields)
    job["sponsor_licence"] = licence
    decision = eligibility.evaluate_eligibility(job, _policy(sponsorship_needed=True))
    assert decision.state == eligibility.NOT_ELIGIBLE


def test_no_register_means_unknown_licence():
    register = sponsor_register.SponsorRegister.from_path("/nonexistent/register.csv")
    assert register is None


# ---------------------------------------------------------------------------
# Scenario 2: clear sponsorship in a country the candidate is not in
# ---------------------------------------------------------------------------


def test_foreign_onsite_job_is_eligible_when_the_vacancy_sponsors():
    job = _job(
        description="Skilled Worker sponsorship available.",
        country="DE",
    )
    fields = sponsorship.sponsorship_for_job(job)
    assert fields["sponsorship"] == "PROVIDED"
    job.update(fields)

    decision = eligibility.evaluate_eligibility(
        job, _policy(sponsorship_needed=True, residence_country="GB")
    )
    assert decision.state == eligibility.ELIGIBLE


def test_onsite_job_in_another_country_is_not_eligible_without_sponsorship():
    decision = eligibility.evaluate_eligibility(
        _job(country="DE"), _policy(residence_country="GB", sponsorship_needed=False)
    )
    assert decision.state == eligibility.NOT_ELIGIBLE
    assert "location_not_authorised" in decision.blockers


def test_unknown_residence_leaves_eligibility_unclear():
    decision = eligibility.evaluate_eligibility(_job(country="DE"), _policy())
    assert decision.state == eligibility.UNCLEAR
    assert "work_authorisation_unknown" in decision.blockers


# ---------------------------------------------------------------------------
# Scenario 3: remote scope
# ---------------------------------------------------------------------------


def test_worldwide_remote_is_open_to_any_residence():
    job = _job(location_text="Remote - Worldwide", remote=True, work_mode="remote", country=None)
    reach = remote_scope.remote_scope_from_text(
        location_text=job["location_text"], work_mode="remote", remote=True
    )
    assert reach["scope"] == "WORLDWIDE"
    assert reach["evidence"][0]["quote"] == "worldwide"

    job.update(
        remote_scope=reach["scope"],
        remote_countries=reach["countries"],
        sponsorship="UNKNOWN",
    )
    decision = eligibility.evaluate_eligibility(
        job, _policy(residence_country="GB")
    )
    assert decision.state == eligibility.ELIGIBLE


def test_regional_remote_excludes_a_country_outside_the_region():
    reach = remote_scope.remote_scope_from_text(
        location_text="Remote - EMEA", work_mode="remote", remote=True
    )
    assert reach["scope"] == "REGION"
    assert reach["region"] == "EMEA"
    assert "GB" in reach["countries"]
    assert "US" not in reach["countries"]

    job = _job(
        location_text="Remote - EMEA",
        remote=True,
        work_mode="remote",
        country=None,
        remote_scope=reach["scope"],
        remote_countries=reach["countries"],
    )
    excluded = eligibility.evaluate_eligibility(job, _policy(residence_country="US"))
    assert excluded.state == eligibility.NOT_ELIGIBLE
    assert "remote_scope_excludes_residence" in excluded.blockers

    included = eligibility.evaluate_eligibility(job, _policy(residence_country="GB"))
    assert included.state == eligibility.ELIGIBLE


def test_remote_without_a_stated_reach_stays_unclear():
    reach = remote_scope.remote_scope_from_text(
        location_text="Remote", work_mode="remote", remote=True
    )
    assert reach["scope"] == "UNCLEAR"
    assert reach["countries"] == []
    assert reach["evidence"] == []

    decision = eligibility.evaluate_eligibility(
        _job(location_text="Remote", remote=True, work_mode="remote", country=None),
        _policy(residence_country="GB"),
    )
    assert decision.state == eligibility.UNCLEAR
    assert "remote_scope_unknown" in decision.blockers


def test_conditional_worldwide_claim_is_not_worldwide():
    reach = remote_scope.remote_scope_from_text(
        location_text="Remote worldwide except EMEA", work_mode="remote", remote=True
    )
    assert reach["scope"] == "UNCLEAR"


# ---------------------------------------------------------------------------
# Region data
# ---------------------------------------------------------------------------


def test_regions_are_explicit_and_valid():
    table = regions.regions()
    assert "EMEA" in table
    for name, codes in table.items():
        assert codes, f"{name} has no country"
        for code in codes:
            assert len(code) == 2 and code.isalpha() and code.isupper()


def test_region_references_expand_instead_of_assuming():
    assert regions.regions()["EEA"] >= regions.regions()["EU"]
    assert "US" not in regions.regions()["EMEA"]
    assert "GB" in regions.regions()["EMEA"]
    assert regions.expand_region("EMEA") == regions.regions()["EMEA"]
    assert regions.expand_region("Not A Region") is None


def test_region_aliases_do_not_match_inside_words():
    assert regions.regions_in_text("European Commission") == []
    assert [name for name, _ in regions.regions_in_text("Remote (EU)")] == ["EU"]


# ---------------------------------------------------------------------------
# Sponsorship parsing
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    "text,expected",
    [
        ("We are happy to sponsor visas.", "PROVIDED"),
        ("Visa sponsorship is not available.", "NOT_PROVIDED"),
        ("We cannot sponsor applicants.", "NOT_PROVIDED"),
        ("Competitive salary and benefits.", "UNKNOWN"),
        ("Sponsorship available. We cannot sponsor remote hires.", "UNKNOWN"),
    ],
)
def test_sponsorship_text_classification(text, expected):
    state, evidence, _requires = sponsorship.classify_sponsorship(description=text)
    assert state == expected
    if state == "UNKNOWN":
        return
    assert evidence and evidence[0]["quote"]
    assert evidence[0]["source_url"] is None


def test_sponsorship_evidence_records_the_source_and_place():
    state, evidence, _ = sponsorship.classify_sponsorship(
        title="Engineer",
        description="No visa sponsorship for this role.",
        source_url="https://example.com/jobs/9",
        observed_at="2026-12-11T00:00:00Z",
    )
    assert state == "NOT_PROVIDED"
    first = evidence[0]
    assert first["source"] == "posting_text"
    assert first["location"] == "description"
    assert first["source_url"] == "https://example.com/jobs/9"
    assert first["observed_at"] == "2026-12-11T00:00:00Z"
    assert first["confidence"] == 0.9


def test_stored_decision_without_evidence_is_not_trusted():
    fields = sponsorship.sponsorship_for_job({"sponsorship": "PROVIDED", "title": "Engineer"})
    assert fields["sponsorship"] == "UNKNOWN"


# ---------------------------------------------------------------------------
# Search payload wiring
# ---------------------------------------------------------------------------


def test_listing_derives_sponsorship_and_remote_scope():
    listing = job_search._listing(
        {
            "id": "job-3",
            "title": "Platform Engineer",
            "company": "Acme",
            "description": "Remote within the EU. Visa sponsorship available.",
            "job_url": "https://example.com/jobs/3",
            "location_text": "Remote - EU",
            "work_mode": "remote",
            "remote": True,
            "country": None,
        }
    )

    assert listing["sponsorship"] == "PROVIDED"
    assert listing["remote_scope"] == "REGION"
    assert listing["remote_region"] == "EU"
    assert "DE" in listing["remote_countries"]
    assert "GB" not in listing["remote_countries"], "EU does not include the UK"
    assert listing["eligibility"] == "UNCLEAR"
    assert listing["sponsor_licence"] == "UNKNOWN"


def test_listing_uses_the_policy_to_state_eligibility():
    policy = _policy(sponsorship_needed=True, residence_country="US")
    listing = job_search._listing(
        {
            "id": "job-4",
            "title": "Data Engineer",
            "company": "Acme",
            "description": "Must already have the right to work in the UK.",
            "job_url": "https://example.com/jobs/4",
            "location_text": "London, UK",
            "work_mode": "onsite",
            "country": "GB",
        },
        policy,
    )

    assert listing["eligibility"] == "NOT_ELIGIBLE"
    assert "existing_work_authorisation_required" in listing["eligibility_blockers"]
    assert listing["eligibility_evidence"]


def test_search_request_builds_a_policy_only_from_stated_facts():
    assert job_search.JobSearchRequest().eligibility_policy() is None

    policy = job_search.JobSearchRequest(
        needs_sponsorship=True,
        residence_country="gb",
        work_authorisations=["GB", "IE"],
    ).eligibility_policy()
    assert policy is not None
    assert policy.sponsorship_needed is True
    assert policy.residence_country == "GB"
    assert policy.work_authorisations == frozenset({"GB", "IE"})


def test_every_eligibility_gate_blocks_with_its_own_reason():
    # Salary floor.
    salary = eligibility.evaluate_eligibility(
        _job(salary_max=50_000), _policy(salary_floor=60_000, residence_country="GB")
    )
    assert salary.state == eligibility.NOT_ELIGIBLE
    assert "below_salary_floor" in salary.blockers

    # Seniority band, both directions.
    below = eligibility.evaluate_eligibility(
        _job(seniority_level=2), _policy(seniority_min=4, residence_country="GB")
    )
    assert "below_seniority_band" in below.blockers
    above = eligibility.evaluate_eligibility(
        _job(seniority_level=6), _policy(seniority_max=3, residence_country="GB")
    )
    assert "above_seniority_band" in above.blockers

    # Language requirement.
    language = eligibility.evaluate_eligibility(
        _job(languages=["german"]), _policy(languages=frozenset({"english"}), residence_country="GB")
    )
    assert language.state == eligibility.NOT_ELIGIBLE
    assert "language_missing" in language.blockers

    # Hard exclusion.
    excluded = eligibility.evaluate_eligibility(
        _job(description="Build crypto trading tools."),
        _policy(hard_exclusions=frozenset({"crypto"}), residence_country="GB"),
    )
    assert excluded.state == eligibility.NOT_ELIGIBLE
    assert "excluded:crypto" in excluded.blockers

    # Remote role rejected by policy.
    remote_off = eligibility.evaluate_eligibility(
        _job(remote=True, work_mode="remote", remote_scope="WORLDWIDE", country=None),
        _policy(remote_ok=False),
    )
    assert remote_off.state == eligibility.NOT_ELIGIBLE
    assert "remote_not_accepted" in remote_off.blockers

    # Location outside the saved location filter.
    other_location = eligibility.evaluate_eligibility(
        _job(location="London, UK"),
        _policy(locations=frozenset({"berlin"}), residence_country="GB"),
    )
    assert other_location.state == eligibility.NOT_ELIGIBLE
    assert "location_not_in_policy" in other_location.blockers


def test_unclear_decision_carries_a_reason_and_evidence():
    decision = eligibility.evaluate_eligibility(
        _job(
            location_text="Remote",
            remote=True,
            work_mode="remote",
            country=None,
            remote_scope="UNCLEAR",
            remote_countries=[],
        ),
        _policy(residence_country="GB"),
    )
    assert decision.state == eligibility.UNCLEAR
    assert decision.eligible is True, "unclear is not a rejection"
    assert "remote_scope_unknown" in decision.blockers
    assert any(e["method"] == "UNKNOWN" for e in decision.evidence)


def test_residence_alone_builds_the_policy():
    policy = job_search.JobSearchRequest(residence_country="qa").eligibility_policy()
    assert policy is not None
    assert policy.residence_country == "QA"
    assert policy.sponsorship_needed is False


def test_listing_with_unknown_remote_reach_stays_unclear():
    listing = job_search._listing(
        {
            "id": "job-5",
            "title": "Data Engineer",
            "company": "Acme",
            "description": "Build pipelines.",
            "job_url": "https://example.com/jobs/5",
            "location_text": "Remote",
            "work_mode": "remote",
            "remote": True,
            "country": None,
        },
        _policy(residence_country="GB"),
    )
    assert listing["remote_scope"] == "UNCLEAR"
    assert listing["eligibility"] == "UNCLEAR"
    assert "remote_scope_unknown" in listing["eligibility_blockers"]
    assert listing["eligibility_evidence"]


def test_country_filter_keeps_a_worldwide_remote_job():
    from backend.app.services import ranking

    jobs = [
        {
            "id": "worldwide",
            "title": "Data Engineer",
            "company": "Acme",
            "description": "Build pipelines.",
            "location_text": "Remote - Worldwide",
            "work_mode": "remote",
            "employment_type": "full-time",
            "posted_at": None,
        },
        {
            "id": "germany-only",
            "title": "Data Engineer",
            "company": "Beta",
            "description": "Build pipelines.",
            "location_text": "Remote - Germany only",
            "work_mode": "remote",
            "employment_type": "full-time",
            "posted_at": None,
        },
    ]
    ranked = ranking.rank_search_results(
        query="data engineer",
        roles=["Data Engineer"],
        skills=[],
        jobs=jobs,
        country="GB",
    )
    ids = [row["id"] for row in ranked]
    assert "worldwide" in ids
    assert "germany-only" not in ids
