from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Sequence

_SIGNAL_RE = re.compile(
    r"\b(fractional|retainer|part[- ]time senior|advisory|embedded contractor|interim|\d{1,2}\s*[-–]\s*\d{1,2}\s*hrs?/wk)\b",
    re.IGNORECASE,
)


def detect_fractional_signals(text: str) -> list[str]:
    return sorted({m.group(0).lower() for m in _SIGNAL_RE.finditer(text or "")})


def assess_capacity(budget_hours: float, active_hours: Sequence[float]) -> dict[str, float | bool]:
    committed = sum(max(0.0, h) * 1.15 for h in active_hours)  # Spec 5.2: 15% admin/context-switch buffer
    remaining = round(budget_hours - committed, 2)
    return {
        "budget_hours": round(budget_hours, 2),
        "buffered_committed_hours": round(committed, 2),
        "remaining_hours": remaining,
        "over_capacity": remaining < 0,
    }


@dataclass(frozen=True)
class EngagementContext:
    industry: str
    product: str
    exclusivity: str = "unknown"  # explicit | non_exclusive | unknown


def assess_non_legal_conflict(candidate: EngagementContext, active: Sequence[EngagementContext]) -> dict[str, str]:
    c_ind = candidate.industry.strip().lower()
    c_prod = candidate.product.strip().lower()
    for item in active:
        if item.exclusivity == "explicit":
            return {
                "verdict": "Explicit restriction identified",
                "notice": "Not legal advice. Review existing exclusivity clauses and seek legal counsel.",
            }
        if c_ind and item.industry.strip().lower() == c_ind and c_prod and item.product.strip().lower() == c_prod:
            return {
                "verdict": "Potential conflict — review required",
                "notice": "Not legal advice. Overlapping industry/product detected; verify contracts before committing.",
            }
    return {
        "verdict": "No identified conflict from available information",
        "notice": "Not legal advice. Based only on disclosed engagement attributes.",
    }
