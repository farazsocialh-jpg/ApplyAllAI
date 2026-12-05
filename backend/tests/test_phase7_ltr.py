"""Spec 7.1: PSI drift, rollback threshold and exploration slots."""

from __future__ import annotations

from backend.app.services.ltr import (
    compute_psi,
    mix_exploration_slots,
    should_rollback_model,
)


def test_compute_psi_identical_distributions_is_zero() -> None:
    psi = compute_psi([10, 20, 30], [10, 20, 30])

    assert psi == 0.0
    assert should_rollback_model(psi) is False


def test_compute_psi_shifted_distributions_triggers_rollback() -> None:
    psi = compute_psi([50, 30, 20], [10, 20, 70])

    assert psi >= 0.25
    assert should_rollback_model(psi) is True


def test_compute_psi_handles_empty_and_mismatched_inputs() -> None:
    assert compute_psi([], []) == 0.0
    assert compute_psi([1, 2], [1]) == 0.0


def test_rollback_threshold_boundary() -> None:
    assert should_rollback_model(0.25) is True
    assert should_rollback_model(0.2499) is False


def test_mix_exploration_slots_keeps_top_k_pure_and_badges_exploration() -> None:
    primary = [{"id": f"p{i}"} for i in range(15)]
    exploration = [{"id": "p0"}, {"id": "e1"}, {"id": "e2"}, {"id": "e3"}]

    mixed = mix_exploration_slots(primary, exploration, top_k=10, exploration_ratio=0.10)

    head = mixed[:10]
    assert [item["id"] for item in head] == [f"p{i}" for i in range(10)]
    assert all(item["exploration"] is False for item in head)

    badged = [item for item in mixed if item["exploration"] is True]
    assert badged
    assert all(item["id"] in {"e1", "e2", "e3"} for item in badged)
    # max_exp = max(1, round((5 tail + 3 pool) * 0.10)) == 1
    assert len(badged) == 1

    ids = [item["id"] for item in mixed]
    assert len(ids) == len(set(ids))
    # The caller's ranking dicts are copied, never mutated.
    assert "exploration" not in primary[0]


def test_mix_exploration_slots_without_exploration_candidates() -> None:
    primary = [{"id": f"p{i}"} for i in range(3)]

    mixed = mix_exploration_slots(primary, [], top_k=10)

    assert [item["id"] for item in mixed] == ["p0", "p1", "p2"]
    assert all(item["exploration"] is False for item in mixed)
