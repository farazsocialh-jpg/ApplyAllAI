from __future__ import annotations

import pytest

from backend.app.services.fractional import (
    detect_fractional_signals,
    assess_capacity,
    assess_non_legal_conflict,
    EngagementContext,
)
from backend.app.services.intel import (
    salary_quantiles,
    compute_skill_roi,
    conversion_funnel,
)


def test_detect_fractional_signals():
    sigs = detect_fractional_signals("We need a fractional CTO 10-15 hrs/wk advisory")
    assert "fractional" in sigs
    assert "advisory" in sigs
    assert "10-15 hrs/wk" in sigs


def test_assess_capacity_buffer():
    res = assess_capacity(40, [10, 5])
    assert res["buffered_committed_hours"] == 17.25
    assert res["remaining_hours"] == 22.75
    assert res["over_capacity"] is False
    assert assess_capacity(10, [10])["over_capacity"] is True


def test_assess_non_legal_conflict_all_verdicts():
    assert assess_non_legal_conflict(
        EngagementContext("fintech", "payments"),
        [EngagementContext("fintech", "payments", "explicit")],
    )["verdict"] == "Explicit restriction identified"
    assert assess_non_legal_conflict(
        EngagementContext("fintech", "payments"),
        [EngagementContext("fintech", "payments")],
    )["verdict"] == "Potential conflict — review required"
    assert assess_non_legal_conflict(
        EngagementContext("a", "b"),
        [EngagementContext("x", "y")],
    )["verdict"] == "No identified conflict from available information"


def test_salary_quantiles():
    q = salary_quantiles([100, 200, 300])
    assert q["sample_size"] == 3
    assert q["p50"] == 200.0
    assert salary_quantiles([])["sample_size"] == 0


def test_compute_skill_roi():
    r = compute_skill_roi(
        ["python"],
        [{"skills": ["python", "sql"], "salary_mid": 100000}],
        "sql",
    )
    assert r["unlocked_jobs"] == 1
    assert r["delta_salary"] == 100000.0


def test_conversion_funnel():
    c = conversion_funnel(["APPLIED", "INTERVIEW", "OFFER"])["counts"]
    assert c["applied"] == 3
    assert c["interview"] == 2
    assert c["offer"] == 1
