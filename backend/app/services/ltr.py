from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Any, Sequence


@dataclass(frozen=True)
class ModelRegistryEntry:
    model_id: str
    version: str
    baseline_ndcg10: float
    active: bool = True


def compute_psi(expected: Sequence[float], actual: Sequence[float], eps: float = 1e-6) -> float:
    if len(expected) != len(actual) or not expected:
        return 0.0
    exp_sum = sum(expected) or 1.0
    act_sum = sum(actual) or 1.0
    psi = 0.0
    for e_raw, a_raw in zip(expected, actual):
        e = max(e_raw / exp_sum, eps)
        a = max(a_raw / act_sum, eps)
        psi += (a - e) * math.log(a / e)
    return round(psi, 4)


def should_rollback_model(psi: float, threshold: float = 0.25) -> bool:
    return psi >= threshold


def mix_exploration_slots(
    primary: Sequence[dict[str, Any]],
    exploration: Sequence[dict[str, Any]],
    *,
    top_k: int = 10,
    exploration_ratio: float = 0.10,
) -> list[dict[str, Any]]:
    """Spec 7.1: Keep Top-K pure, reserve ~10% slots below Top-K for badged exploration."""
    head = [dict(item, exploration=False) for item in primary[:top_k]]
    tail_primary = [dict(item, exploration=False) for item in primary[top_k:]]
    seen_ids = {item.get("id") for item in head if item.get("id") is not None}
    exp_pool = [
        dict(item, exploration=True)
        for item in exploration
        if item.get("id") not in seen_ids
    ]
    max_exp = max(1, int(round((len(tail_primary) + len(exp_pool)) * exploration_ratio))) if exp_pool else 0
    return head + tail_primary + exp_pool[:max_exp]
