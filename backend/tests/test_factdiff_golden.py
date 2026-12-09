"""Golden Fact-Diff v2 evaluation gate."""

from __future__ import annotations

from backend.app.services.factdiff import FactDiffV2
from backend.tests.fixtures.factdiff_golden import GOLDEN_PAIRS


def test_factdiff_golden_pairs_have_no_mismatches() -> None:
    assert len(GOLDEN_PAIRS) >= 250
    mismatches = 0
    for evidence, claim, expected in GOLDEN_PAIRS:
        actual = FactDiffV2().assess([claim], evidence).results[0].supported
        assert actual == expected, (evidence, claim, expected, actual)
        mismatches += int(actual != expected)
    assert mismatches == 0


def test_factdiff_supported_claims_have_zero_unsupported_rate() -> None:
    supported_pairs = [(ev, claim) for ev, claim, expected in GOLDEN_PAIRS if expected]
    claims = [claim for _, claim in supported_pairs]
    evidence_groups = [ev for ev, _ in supported_pairs]
    # Assess each supported claim against its own evidence set.
    unsupported = 0
    for evidence, claim in supported_pairs:
        if not FactDiffV2().assess([claim], evidence).results[0].supported:
            unsupported += 1
    rate = unsupported / len(supported_pairs)
    assert rate <= 0.001
    assert len(claims) == len(evidence_groups)
