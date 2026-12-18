"""Regression: Dr Sana Zulfiqar's verified profile should match environmental,
chemistry, laboratory, academic and research roles above irrelevant ones."""

from backend.app.services.job_matching import match_skills, SkillEvidence


def _sana_profile() -> dict[str, SkillEvidence]:
    return {
        "environmental chemistry": SkillEvidence.DIRECT,
        "analytical chemistry": SkillEvidence.DIRECT,
        "ftir": SkillEvidence.DIRECT,
        "xrd": SkillEvidence.DIRECT,
        "sem": SkillEvidence.DIRECT,
        "gc-ms": SkillEvidence.DIRECT,
        "hplc": SkillEvidence.DIRECT,
        "aas": SkillEvidence.DIRECT,
        "spss": SkillEvidence.DIRECT,
        "arcgis": SkillEvidence.DIRECT,
        "osemosys": SkillEvidence.DIRECT,
        "origin": SkillEvidence.DIRECT,
        "chemdraw": SkillEvidence.DIRECT,
        "nanomaterials": SkillEvidence.DIRECT,
        "wastewater": SkillEvidence.DIRECT,
        "fuel cells": SkillEvidence.DIRECT,
        "sustainability": SkillEvidence.DIRECT,
        "lecturer": SkillEvidence.DIRECT,
        "research fellow": SkillEvidence.DIRECT,
        "laboratory": SkillEvidence.DIRECT,
    }


def test_sana_matches_environmental_chemist_above_software():
    profile = _sana_profile()
    relevant = match_skills(
        profile_skills=profile,
        job_required=["environmental chemistry", "analytical chemistry", "ftir", "hplc"],
        job_preferred=["wastewater", "sustainability"],
    )
    irrelevant = match_skills(
        profile_skills=profile,
        job_required=["python", "kubernetes", "react", "typescript"],
        job_preferred=["docker", "aws"],
    )
    assert relevant.overall_score > irrelevant.overall_score
    assert relevant.mandatory_coverage > 0.5
    assert irrelevant.mandatory_coverage == 0.0


def test_sana_synonym_matching_ftir():
    profile = {"ftir": SkillEvidence.DIRECT}
    # Job uses full phrase "fourier transform infrared"
    res = match_skills(
        profile_skills=profile,
        job_required=["fourier transform infrared"],
    )
    assert res.matched_mandatory == ["fourier transform infrared"]
    assert res.mandatory_coverage == 1.0


def test_sana_does_not_reject_for_missing_optional():
    profile = _sana_profile()
    res = match_skills(
        profile_skills=profile,
        job_required=["environmental chemistry"],
        job_preferred=["obscure optional skill"],
    )
    # Missing optional skill must not zero the score.
    assert res.overall_score > 0.4
    assert "obscure optional skill" in res.missing_skills


def test_unknown_eligibility_not_treated_as_false():
    # Sanity: match_skills does not invent eligibility; score stays finite.
    profile = _sana_profile()
    res = match_skills(profile_skills=profile, job_required=["environmental chemistry"])
    assert 0.0 <= res.overall_score <= 1.0
