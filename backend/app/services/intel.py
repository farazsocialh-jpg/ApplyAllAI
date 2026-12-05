from __future__ import annotations

from typing import Any, Sequence


def _quantile(sorted_vals: list[float], q: float) -> float:
    if not sorted_vals:
        return 0.0
    idx = q * (len(sorted_vals) - 1)
    lo = int(idx)
    hi = min(lo + 1, len(sorted_vals) - 1)
    frac = idx - lo
    return round(sorted_vals[lo] * (1 - frac) + sorted_vals[hi] * frac, 2)


def salary_quantiles(salaries: Sequence[float]) -> dict[str, Any]:
    vals = sorted(float(s) for s in salaries if s > 0)
    n = len(vals)
    return {
        "sample_size": n,
        "confidence": "high" if n >= 20 else "medium" if n >= 5 else "low",
        "p10": _quantile(vals, 0.10),
        "p25": _quantile(vals, 0.25),
        "p50": _quantile(vals, 0.50),
        "p75": _quantile(vals, 0.75),
        "p90": _quantile(vals, 0.90),
    }


def compute_skill_roi(user_skills: Sequence[str], jobs: Sequence[dict[str, Any]], candidate_skill: str) -> dict[str, Any]:
    owned = {s.strip().lower() for s in user_skills if s.strip()}
    target = candidate_skill.strip().lower()
    base_sals: list[float] = []
    unlocked_sals: list[float] = []
    unlocked_count = 0
    for job in jobs:
        req = {s.strip().lower() for s in job.get("skills", []) if s.strip()}
        sal = float(job.get("salary_mid") or 0)
        if req <= owned and sal > 0:
            base_sals.append(sal)
        if target in req and (req - {target}) <= owned:
            unlocked_count += 1
            if sal > 0:
                unlocked_sals.append(sal)
    base_med = salary_quantiles(base_sals)["p50"]
    new_med = salary_quantiles(base_sals + unlocked_sals)["p50"]
    return {
        "skill": candidate_skill,
        "unlocked_jobs": unlocked_count,
        "delta_salary": round(new_med - base_med, 2),
        "sample_size": len(unlocked_sals),
    }


def conversion_funnel(stages: Sequence[str]) -> dict[str, Any]:
    counts = {
        "applied": sum(1 for s in stages if s in {"APPLIED", "ACKNOWLEDGED", "SCREENING", "INTERVIEW", "ASSESSMENT", "FINAL_INTERVIEW", "OFFER", "NEGOTIATION", "ACCEPTED"}),
        "screening": sum(1 for s in stages if s in {"SCREENING", "INTERVIEW", "ASSESSMENT", "FINAL_INTERVIEW", "OFFER", "NEGOTIATION", "ACCEPTED"}),
        "interview": sum(1 for s in stages if s in {"INTERVIEW", "ASSESSMENT", "FINAL_INTERVIEW", "OFFER", "NEGOTIATION", "ACCEPTED"}),
        "offer": sum(1 for s in stages if s in {"OFFER", "NEGOTIATION", "ACCEPTED"}),
    }
    return {"counts": counts, "small_sample_warning": counts["applied"] < 15}
