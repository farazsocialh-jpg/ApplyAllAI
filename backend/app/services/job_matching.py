"""Evidence-aware job matching (Phase 4).

Matching is driven by the CV intelligence provenance: a skill that is directly
evidenced in the CV counts more than an inferred one, and an uncertain skill
counts least.  Mandatory and preferred requirements are scored separately and
the result is fully explainable and deterministic for identical inputs.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
from typing import Iterable


class SkillEvidence(str, Enum):
    DIRECT = "direct"          # directly evidenced in the CV
    INFERRED = "inferred"      # inferred from context
    UNCERTAIN = "uncertain"    # weak / unverified
    MISSING = "missing"


# Evidence weights (documented rationale: direct evidence is most reliable,
# inferred is plausible but unverified, uncertain is a hint only).
EVIDENCE_WEIGHTS: dict[SkillEvidence, float] = {
    SkillEvidence.DIRECT: 1.0,
    SkillEvidence.INFERRED: 0.6,
    SkillEvidence.UNCERTAIN: 0.25,
    SkillEvidence.MISSING: 0.0,
}

# Scoring weights (sum to 1.0).  Mandatory skills dominate; preferred and
# experience/seniority/location/authorization contribute the rest.
WEIGHTS = {
    "mandatory_skills": 0.45,
    "preferred_skills": 0.15,
    "experience": 0.15,
    "seniority": 0.10,
    "location": 0.10,
    "authorization": 0.05,
}


@dataclass
class SkillMatchDetail:
    skill: str
    evidence: SkillEvidence
    weight: float


@dataclass
class MatchExplanation:
    overall_score: float
    mandatory_coverage: float
    preferred_coverage: float
    matched_mandatory: list[str] = field(default_factory=list)
    missing_mandatory: list[str] = field(default_factory=list)
    matched_preferred: list[str] = field(default_factory=list)
    matched_skills_detail: list[SkillMatchDetail] = field(default_factory=list)
    experience_compatible: bool = True
    seniority_compatible: bool = True
    location_compatible: bool = True
    authorization_compatible: bool = True
    reasons: list[str] = field(default_factory=list)
    missing_skills: list[str] = field(default_factory=list)

    def to_dict(self) -> dict:
        return {
            "overall_score": round(self.overall_score, 4),
            "mandatory_coverage": round(self.mandatory_coverage, 4),
            "preferred_coverage": round(self.preferred_coverage, 4),
            "matched_mandatory": list(self.matched_mandatory),
            "missing_mandatory": list(self.missing_mandatory),
            "matched_preferred": list(self.matched_preferred),
            "experience_compatible": self.experience_compatible,
            "seniority_compatible": self.seniority_compatible,
            "location_compatible": self.location_compatible,
            "authorization_compatible": self.authorization_compatible,
            "reasons": list(self.reasons),
            "missing_skills": list(self.missing_skills),
        }


def _norm(skill: str) -> str:
    return skill.strip().lower()


def match_skills(
    *,
    profile_skills: dict[str, SkillEvidence] | Iterable[str],
    job_required: Iterable[str],
    job_preferred: Iterable[str] = (),
    experience_compatible: bool = True,
    seniority_compatible: bool = True,
    location_compatible: bool = True,
    authorization_compatible: bool = True,
) -> MatchExplanation:
    """Compute an evidence-aware match.

    ``profile_skills`` may be a mapping skill->evidence tier, or an iterable of
    skill strings (treated as DIRECT for backward compatibility).
    """
    if isinstance(profile_skills, dict):
        prof: dict[str, SkillEvidence] = { _norm(k): v for k, v in profile_skills.items() }
    else:
        prof = { _norm(s): SkillEvidence.DIRECT for s in profile_skills }

    required = [_norm(s) for s in job_required if str(s).strip()]
    preferred = [_norm(s) for s in job_preferred if str(s).strip()]

    # Mandatory.
    matched_mandatory: list[str] = []
    missing_mandatory: list[str] = []
    detail: list[SkillMatchDetail] = []
    mandatory_weighted = 0.0
    for skill in required:
        ev = prof.get(skill, SkillEvidence.MISSING)
        w = EVIDENCE_WEIGHTS[ev]
        if ev != SkillEvidence.MISSING:
            matched_mandatory.append(skill)
        else:
            missing_mandatory.append(skill)
        detail.append(SkillMatchDetail(skill=skill, evidence=ev, weight=w))
        mandatory_weighted += w

    mandatory_coverage = (mandatory_weighted / len(required)) if required else 1.0

    # Preferred.
    matched_preferred: list[str] = []
    preferred_weighted = 0.0
    for skill in preferred:
        ev = prof.get(skill, SkillEvidence.MISSING)
        w = EVIDENCE_WEIGHTS[ev]
        if ev != SkillEvidence.MISSING:
            matched_preferred.append(skill)
        preferred_weighted += w
        detail.append(SkillMatchDetail(skill=skill, evidence=ev, weight=w))
    preferred_coverage = (preferred_weighted / len(preferred)) if preferred else 1.0

    # Combine.
    exp_score = 1.0 if experience_compatible else 0.0
    sen_score = 1.0 if seniority_compatible else 0.0
    loc_score = 1.0 if location_compatible else 0.0
    auth_score = 1.0 if authorization_compatible else 0.0

    overall = (
        WEIGHTS["mandatory_skills"] * mandatory_coverage
        + WEIGHTS["preferred_skills"] * preferred_coverage
        + WEIGHTS["experience"] * exp_score
        + WEIGHTS["seniority"] * sen_score
        + WEIGHTS["location"] * loc_score
        + WEIGHTS["authorization"] * auth_score
    )

    # Missing skills list (mandatory missing + preferred missing).
    missing_skills = list(missing_mandatory) + [
        s for s in preferred if _norm(s) not in prof
    ]

    reasons: list[str] = []
    if matched_mandatory:
        reasons.append(f"{len(matched_mandatory)}/{len(required) or 1} mandatory skills matched")
    if missing_mandatory:
        reasons.append(f"missing mandatory: {', '.join(missing_mandatory)}")
    if matched_preferred:
        reasons.append(f"{len(matched_preferred)} preferred skills matched")
    if not experience_compatible:
        reasons.append("experience level mismatch")
    if not seniority_compatible:
        reasons.append("seniority mismatch")
    if not location_compatible:
        reasons.append("location mismatch")
    if not authorization_compatible:
        reasons.append("work authorization mismatch")
    if not reasons:
        reasons.append("no strong signals")

    # Avoid inflated scores: a missing mandatory skill caps the result.
    if missing_mandatory:
        overall = min(overall, 0.6)
    if required and mandatory_coverage < 0.34:
        overall = min(overall, 0.4)

    return MatchExplanation(
        overall_score=max(0.0, min(1.0, overall)),
        mandatory_coverage=mandatory_coverage,
        preferred_coverage=preferred_coverage,
        matched_mandatory=matched_mandatory,
        missing_mandatory=missing_mandatory,
        matched_preferred=matched_preferred,
        matched_skills_detail=detail,
        experience_compatible=experience_compatible,
        seniority_compatible=seniority_compatible,
        location_compatible=location_compatible,
        authorization_compatible=authorization_compatible,
        reasons=reasons,
        missing_skills=missing_skills,
    )


__all__ = [
    "EVIDENCE_WEIGHTS",
    "MatchExplanation",
    "SkillEvidence",
    "SkillMatchDetail",
    "WEIGHTS",
    "match_skills",
]
