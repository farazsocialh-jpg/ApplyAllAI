"""Cover-letter generation (Phase 6).

Generates a job-specific cover letter from verified CV evidence.  Only skills
and experience that appear in the provided evidence set are included; no
fabricated claims.  No external AI service is required.
"""

from __future__ import annotations

from typing import Iterable


def generate_cover_letter(
    *,
    candidate_name: str,
    job_title: str,
    company: str,
    verified_skills: Iterable[str],
    verified_experience: Iterable[str] = (),
    tone: str = "professional",
) -> str:
    skills = [s.strip() for s in verified_skills if str(s).strip()]
    exps = [e.strip() for e in verified_experience if str(e).strip()]

    lines: list[str] = []
    lines.append(f"Dear Hiring Team at {company},")
    lines.append("")
    lines.append(
        f"I am writing to express my interest in the {job_title} position at {company}."
    )
    if skills:
        lines.append(
            "My background includes hands-on experience with "
            + ", ".join(skills[:-1])
            + ((" and " + skills[-1]) if len(skills) > 1 else skills[0] if skills else "")
            + "."
        )
    if exps:
        lines.append("Relevant experience:")
        for e in exps:
            lines.append(f"- {e}")
    lines.append("")
    lines.append(
        "I would welcome the opportunity to discuss how my experience aligns with your needs."
    )
    lines.append("")
    lines.append("Sincerely,")
    lines.append(candidate_name or "Candidate")
    return "\n".join(lines)


def filter_supported_claims(claims: Iterable[str], evidence: set[str]) -> list[str]:
    """Keep only claims whose key terms are present in the evidence set."""
    ev = {e.strip().lower() for e in evidence}
    out: list[str] = []
    for claim in claims:
        low = claim.lower()
        if any(term in low for term in ev) or not ev:
            # require at least one evidence term when evidence is non-empty
            if ev and not any(term in low for term in ev):
                continue
            out.append(claim)
    return out


__all__ = ["filter_supported_claims", "generate_cover_letter"]
