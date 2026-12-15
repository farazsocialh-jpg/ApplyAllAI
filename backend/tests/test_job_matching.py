from __future__ import annotations

from backend.app.services.job_matching import (
    SkillEvidence,
    match_skills,
)


def test_strong_match():
    r = match_skills(
        profile_skills={"python": SkillEvidence.DIRECT, "sql": SkillEvidence.DIRECT},
        job_required=["python", "sql"],
        job_preferred=["docker"],
    )
    assert r.overall_score > 0.7
    assert r.missing_mandatory == []


def test_missing_mandatory_lowers_score():
    r = match_skills(
        profile_skills={"python": SkillEvidence.DIRECT},
        job_required=["python", "kubernetes"],
    )
    assert "kubernetes" in r.missing_mandatory
    assert r.overall_score < 0.7


def test_evidence_quality_affects_score():
    direct = match_skills(profile_skills={"python": SkillEvidence.DIRECT}, job_required=["python"])
    inferred = match_skills(profile_skills={"python": SkillEvidence.INFERRED}, job_required=["python"])
    uncertain = match_skills(profile_skills={"python": SkillEvidence.UNCERTAIN}, job_required=["python"])
    assert direct.overall_score > inferred.overall_score > uncertain.overall_score


def test_deterministic():
    a = match_skills(profile_skills={"python": SkillEvidence.DIRECT}, job_required=["python"])
    b = match_skills(profile_skills={"python": SkillEvidence.DIRECT}, job_required=["python"])
    assert a.to_dict() == b.to_dict()


def test_incomplete_job_description():
    r = match_skills(profile_skills={"python": SkillEvidence.DIRECT}, job_required=[], job_preferred=[])
    assert r.mandatory_coverage == 1.0
    assert 0.0 <= r.overall_score <= 1.0


def test_explanation_present():
    r = match_skills(profile_skills={"python": SkillEvidence.DIRECT}, job_required=["python", "go"])
    d = r.to_dict()
    assert "reasons" in d
    assert "missing_mandatory" in d
