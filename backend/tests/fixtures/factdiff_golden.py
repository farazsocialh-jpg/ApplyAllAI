"""Golden Fact-Diff v2 pairs (>= 250) for the hallucination gate.

Each entry is ``(evidence_atoms, claim, expected_supported)``.  The set is
generated deterministically so the suite is stable and reviewable:

* alias/unit equivalence (``K8s`` == ``Kubernetes``, ``3 years`` == ``36 months``,
  ``$120k`` == ``120000 USD``, ``35%`` == ``35 percent``);
* multi-fact composition;
* invented numbers, invented actions and causal claims without their action.

The acceptance bar is ``unsupported_claim_rate <= 0.1%`` with zero false
positives on supported pairs.
"""

from __future__ import annotations

from typing import Iterable

Pair = tuple[list[str], str, bool]

SKILL_ALIASES: tuple[tuple[str, str], ...] = (
    ("Kubernetes", "K8s"),
    ("PostgreSQL", "Postgres"),
    ("TypeScript", "TS"),
    ("JavaScript", "JS"),
    ("Machine Learning", "ML"),
    ("Google Cloud", "GCP"),
    ("Amazon Web Services", "AWS"),
    ("Continuous Integration Continuous Delivery", "CI/CD"),
)
VERBS: tuple[str, ...] = (
    "Delivered",
    "Shipped",
    "Operated",
    "Scaled",
    "Automated",
    "Secured",
    "Designed",
    "Maintained",
)
YEARS: tuple[int, ...] = (2, 3, 5, 7, 10)
AMOUNTS: tuple[int, ...] = (90_000, 120_000, 250_000, 480_000, 1_000_000)
PERCENTS: tuple[int, ...] = (12, 25, 35, 48, 60)
HEADCOUNTS: tuple[int, ...] = (3, 8, 12, 20, 40)


def _skill_pairs() -> Iterable[Pair]:
    for canonical, alias in SKILL_ALIASES:
        for verb in VERBS:
            evidence = f"{verb} production systems with {canonical}"
            yield ([evidence], f"{verb} production systems with {alias}", True)
            yield (
                [evidence],
                f"{verb} production systems with {canonical} across 12 unknown regions",
                False,
            )


def _combination_pairs() -> Iterable[Pair]:
    for index, (left, _left_alias) in enumerate(SKILL_ALIASES):
        for right, right_alias in SKILL_ALIASES[index + 1 :]:
            evidence = [
                f"Delivered production systems with {left}",
                f"Delivered production systems with {right}",
            ]
            yield (evidence, f"Delivered production systems with {left} and {right_alias}", True)
            yield (
                evidence,
                f"Delivered production systems with {left} and {right_alias} at 40x scale",
                False,
            )


def _duration_pairs() -> Iterable[Pair]:
    for years in YEARS:
        for verb in ("Led the platform team for", "Owned the migration for"):
            evidence = f"{verb} {years} years"
            yield ([evidence], f"{verb} {years * 12} months", True)
            yield ([evidence], f"{verb} {years * 12 + 6} months", False)


def _money_pairs() -> Iterable[Pair]:
    for amount in AMOUNTS:
        evidence = f"Owned a budget of {amount} USD"
        thousands = amount // 1000
        yield ([evidence], f"Owned a budget of ${thousands}k", True)
        yield ([evidence], f"Owned a budget of ${thousands + 5}k", False)


def _percent_pairs() -> Iterable[Pair]:
    for percent in PERCENTS:
        evidence = f"Reduced cloud spend by {percent} percent"
        yield ([evidence], f"Reduced cloud spend by {percent}%", True)
        yield ([evidence], f"Reduced cloud spend by {percent + 10}%", False)


def _headcount_pairs() -> Iterable[Pair]:
    for headcount in HEADCOUNTS:
        evidence = f"Managed a team of {headcount} engineers"
        yield ([evidence], f"Managed a team of {headcount} engineers", True)
        yield ([evidence], f"Managed a team of {headcount + 4} engineers", False)


def _causal_pairs() -> Iterable[Pair]:
    for percent in PERCENTS:
        evidence = [
            "Migrated 40 services to Kubernetes",
            f"Cut p95 latency by {percent} percent",
        ]
        yield (
            evidence,
            "Migrated 40 services to Kubernetes, which resulted in "
            f"a p95 latency cut of {percent} percent",
            True,
        )
        yield (
            evidence,
            "Migrated 40 services to Kubernetes, which resulted in "
            f"a revenue increase of {percent} percent",
            False,
        )
        yield (
            [f"Cut p95 latency by {percent} percent"],
            "Led a rearchitecture programme that resulted in "
            f"a p95 latency cut of {percent} percent",
            False,
        )


def _boundary_pairs() -> Iterable[Pair]:
    yield (["Managed a team of 3 engineers"], "Managed a team of 3 engineers across two sites", False)


def build_golden_pairs() -> list[Pair]:
    pairs: list[Pair] = []
    pairs.extend(_skill_pairs())
    pairs.extend(_combination_pairs())
    pairs.extend(_duration_pairs())
    pairs.extend(_money_pairs())
    pairs.extend(_percent_pairs())
    pairs.extend(_headcount_pairs())
    pairs.extend(_causal_pairs())
    pairs.extend(_boundary_pairs())
    return pairs


GOLDEN_PAIRS: list[Pair] = build_golden_pairs()
