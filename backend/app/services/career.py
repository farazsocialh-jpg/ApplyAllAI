"""Career development helpers (Phase 6).

Pure functions for skills-gap analysis and transferable-skill detection.
No external services required.
"""

from __future__ import annotations

from typing import Iterable


def skills_gap(
    profile_skills: Iterable[str],
    target_skills: Iterable[str],
) -> dict:
    prof = {s.strip().lower() for s in profile_skills if str(s).strip()}
    target = {s.strip().lower() for s in target_skills if str(s).strip()}
    missing = sorted(target - prof)
    matched = sorted(target & prof)
    extra = sorted(prof - target)
    coverage = (len(matched) / len(target)) if target else 1.0
    return {
        "target_skills": sorted(target),
        "matched": matched,
        "missing": missing,
        "extra": extra,
        "coverage": round(coverage, 4),
        "learning_priorities": missing[:10],
    }


def transferable_skills(
    profile_skills: Iterable[str],
    target_skills: Iterable[str],
    aliases: dict[str, set[str]] | None = None,
) -> list[str]:
    """Skills in profile that map to a target skill via alias groups."""
    aliases = aliases or {}
    prof = {s.strip().lower() for s in profile_skills if str(s).strip()}
    target = {s.strip().lower() for s in target_skills if str(s).strip()}
    result: set[str] = set()
    # direct
    result.update(prof & target)
    # alias-based
    for p in prof:
        for t in target:
            groups = aliases.get(p, set()) | aliases.get(t, set())
            if p in groups and t in groups:
                result.add(p)
    return sorted(result)


def career_family_explore(
    profile_skills: Iterable[str],
    families: dict[str, list[str]],
) -> list[dict]:
    """Rank career families by skill overlap with the profile."""
    prof = {s.strip().lower() for s in profile_skills if str(s).strip()}
    out = []
    for family, skills in families.items():
        fset = {s.strip().lower() for s in skills}
        overlap = prof & fset
        score = (len(overlap) / len(fset)) if fset else 0.0
        out.append({
            "family": family,
            "overlap": sorted(overlap),
            "score": round(score, 4),
            "missing": sorted(fset - prof),
        })
    out.sort(key=lambda x: (-x["score"], x["family"]))
    return out


__all__ = ["career_family_explore", "skills_gap", "transferable_skills"]
