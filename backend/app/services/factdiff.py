"""Fact-Diff v2: deterministic claim support checking for CVs and cover letters.

Every generated sentence must be traceable to the master profile (or, for cover
letters only, role evidence ``E_role(J)``).  v2 adds:

* unit/alias canonicalisation — ``24 months`` and ``2 years``, ``$120k`` and
  ``120,000 USD``, ``35 %`` and ``35 percent`` are the same fact;
* ``(action, artifact, outcome)`` causal triple validation, so an outcome may
  not be claimed without the action that produced it;
* a bounded evidence scope — CV claims use ``E(M)`` only, cover letters use
  ``E(M) ∪ E_role(J)``;
* an unsupported-claim *rate* with a 0.1% pass threshold.

Pure stdlib: no model, no network, deterministic across runs.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from difflib import SequenceMatcher
from enum import Enum
from typing import Any, Iterable, Sequence

#: Maximum tolerated unsupported-claim rate (Spec: 0.1%).
DEFAULT_UNSUPPORTED_THRESHOLD = 0.001
#: Fuzzy fallback for paraphrases once numbers are canonicalised.
DEFAULT_SIMILARITY_FLOOR = 0.92
#: Maximum tokens per evidence atom considered for fuzzy comparison.
_MAX_FUZZY_TOKENS = 64

_DURATION_UNITS = {
    "year": "months",
    "years": "months",
    "yr": "months",
    "yrs": "months",
    "y": "months",
    "month": "months",
    "months": "months",
    "mo": "months",
    "mos": "months",
    "week": "weeks",
    "weeks": "weeks",
    "wk": "weeks",
    "wks": "weeks",
}
_UNIT_FACTOR = {"months": 12.0, "weeks": 52.0 / 12.0}

_DURATION_RE = re.compile(
    r"(?<![\w.])(\d+(?:\.\d+)?)\s*(years?|yrs?|y|months?|mos?|mo|weeks?|wks?|wk)\b",
    re.IGNORECASE,
)
_MONEY_RE = re.compile(
    r"(?:(?P<sym>[$€£¥₹])\s?(?P<sym_amount>\d[\d,]*(?:\.\d+)?)\s?(?P<suffix>[kKmMbB])?"
    r"|(?P<code>USD|EUR|GBP|JPY|INR|CAD|AUD)\s?(?P<code_amount>\d[\d,]*(?:\.\d+)?)\s?(?P<code_suffix>[kKmMbB])?"
    r"|(?P<post_amount>\d[\d,]*(?:\.\d+)?)\s?(?P<post_suffix>[kKmMbB])?\s?(?P<post_code>USD|EUR|GBP|JPY|INR|CAD|AUD)\b)"
)
_PERCENT_RE = re.compile(r"(?<![\w.])(\d+(?:\.\d+)?)\s*(?:%|percent\b|pct\b)", re.IGNORECASE)
_HEADCOUNT_RE = re.compile(
    r"(?<![\w.])(\d+)\s*(?:people|persons?|engineers?|developers?|reports?|ftes?|headcount)\b",
    re.IGNORECASE,
)
_CURRENCY_SYMBOLS = {"$": "USD", "€": "EUR", "£": "GBP", "¥": "JPY", "₹": "INR"}
_MAGNITUDE = {"k": 1_000.0, "m": 1_000_000.0, "b": 1_000_000_000.0}

#: Skill/term aliases folded before comparison (both sides).
ALIASES: dict[str, str] = {
    "js": "javascript",
    "ts": "typescript",
    "k8s": "kubernetes",
    "postgres": "postgresql",
    "psql": "postgresql",
    "gcp": "google cloud",
    "aws": "amazon web services",
    "ml": "machine learning",
    "nlp": "natural language processing",
    "llm": "large language model",
    "llms": "large language model",
    "sr": "senior",
    "jr": "junior",
    "eng": "engineer",
    "engs": "engineer",
    "dev": "developer",
    "devs": "developer",
    "ci/cd": "continuous integration continuous delivery",
    "cicd": "continuous integration continuous delivery",
    "a/b": "ab",
    "roi": "return on investment",
    "p&l": "profit and loss",
    "ui/ux": "user interface user experience",
}

_STOPWORDS = frozenset(
    {
        "a",
        "an",
        "the",
        "of",
        "for",
        "to",
        "in",
        "on",
        "at",
        "by",
        "with",
        "and",
        "or",
        "as",
        "from",
        "that",
        "this",
        "which",
        "while",
        "also",
        "very",
        "our",
        "my",
        "i",
        "we",
    }
)

_CAUSAL_RE = re.compile(
    r"\b(?:led to|resulted in|which (?:drove|led to|enabled)|enabling|so that|thereby|"
    r"driving|unlocking|→|->)\b",
    re.IGNORECASE,
)
_ARTIFACT_RE = re.compile(
    r"\b(?:using|with|by|through|via|leveraging)\b", re.IGNORECASE
)

_NUM_TOKEN_RE = re.compile(r"<(dur|money|pct|head):([^>]+)>")
_TOKEN_RE = re.compile(r"<[a-z]+:[^>]+>|[a-z0-9][a-z0-9+#./-]*")


class FactScope(str, Enum):
    """Evidence scope for a generated artefact."""

    CV = "cv"
    COVER_LETTER = "cover_letter"


class ClaimCategory(str, Enum):
    """The 18 strategic claim categories."""

    NUMBER = "number"
    PERCENTAGE = "percentage"
    FINANCIAL_VALUE = "financial_value"
    DATE = "date"
    EMPLOYMENT_PERIOD = "employment_period"
    JOB_TITLE = "job_title"
    EMPLOYER_NAME = "employer_name"
    EDUCATION = "education"
    CERTIFICATION = "certification"
    TECHNICAL_SKILL = "technical_skill"
    TOOL = "tool"
    LEADERSHIP = "leadership"
    TEAM_SIZE = "team_size"
    PROJECT_OWNERSHIP = "project_ownership"
    BUSINESS_IMPACT = "business_impact"
    CAUSAL = "causal"
    SCOPE_SCALE = "scope_scale"
    ACHIEVEMENT = "achievement"


_LEADERSHIP_RE = re.compile(
    r"\b(?:led|managed|mentored|supervised|directed|headed|spearheaded|coached)\b", re.IGNORECASE
)
_SENIORITY_RE = re.compile(
    r"\b(senior|principal|staff|director|manager|junior|intern|associate|chief|head of|vp)\b",
    re.IGNORECASE,
)
_SENIORITY_RANK = {
    "intern": 0, "junior": 1, "associate": 1, "manager": 3, "senior": 3,
    "staff": 4, "principal": 4, "head of": 5, "director": 5, "vp": 6, "chief": 6,
}
_SUPPORT_ONLY_RE = re.compile(
    r"\b(?:assisted|supported|helped|contributed|participated|shadowed|coordinated)\b",
    re.IGNORECASE,
)

def claim_category(claim: str) -> str:
    """Classify one claim into the strategic claim categories."""
    text = claim or ""
    lower = text.lower()
    if _CAUSAL_RE.search(text):
        return ClaimCategory.CAUSAL.value
    if _LEADERSHIP_RE.search(text):
        return ClaimCategory.LEADERSHIP.value
    if _SENIORITY_RE.search(text):
        return ClaimCategory.JOB_TITLE.value
    if _PERCENT_RE.search(text):
        return ClaimCategory.PERCENTAGE.value
    if _MONEY_RE.search(text):
        return ClaimCategory.FINANCIAL_VALUE.value
    if _HEADCOUNT_RE.search(text):
        return ClaimCategory.TEAM_SIZE.value
    if _DURATION_RE.search(text):
        return ClaimCategory.EMPLOYMENT_PERIOD.value
    if re.search(r"\b(?:19|20)\d{2}\b", text):
        return ClaimCategory.DATE.value
    if re.search(r"\b(?:revenue|cost|savings?|conversion|churn|uptime|retention|growth|roi)\b", lower):
        return ClaimCategory.BUSINESS_IMPACT.value
    if re.search(r"\b(?:users?|sessions?|customers?|requests?|transactions?|records?)\b", lower):
        return ClaimCategory.SCOPE_SCALE.value
    if re.search(r"\b(?:inc|ltd|llc|gmbh|corp|plc|labs|systems)\b", lower):
        return ClaimCategory.EMPLOYER_NAME.value
    if re.search(r"\b(?:bsc|msc|phd|mba|bachelor|master|university|college)\b", lower):
        return ClaimCategory.EDUCATION.value
    if re.search(r"\b(?:certified|certificate|certification|aws|pmp|scrum|cka)\b", lower):
        return ClaimCategory.CERTIFICATION.value
    if any(token in lower for token in _KNOWN_TOOLS):
        return ClaimCategory.TECHNICAL_SKILL.value
    if re.search(r"\b\d[\d,]*", text):
        return ClaimCategory.NUMBER.value
    return ClaimCategory.NUMBER.value


_KNOWN_TOOLS = (
    "kotlin", "java", "python", "sql", "postgres", "kubernetes", "docker", "kafka", "spark",
    "aws", "gcp", "azure", "terraform", "react", "typescript", "javascript", "tableau", "power bi",
)

def semantic_violations(claim: str, evidence: Sequence[str]) -> str | None:
    """Detect seniority inflation and unsupported leadership claims."""
    evidence_text = " ".join(evidence)
    claim_seniority = [m.lower() for m in _SENIORITY_RE.findall(claim or "")]
    evidence_seniority = [m.lower() for m in _SENIORITY_RE.findall(evidence_text)]
    if claim_seniority:
        claim_rank = max(_SENIORITY_RANK.get(term, 0) for term in claim_seniority)
        known_rank = max((_SENIORITY_RANK.get(term, 0) for term in evidence_seniority), default=-1)
        if known_rank >= 0 and claim_rank > known_rank:
            return "seniority_inflation"
        if "senior" in claim_seniority and "senior" not in evidence_seniority:
            return "seniority_inflation"
    claim_leadership = [m.lower() for m in _LEADERSHIP_RE.findall(claim or "")]
    evidence_leadership = [m.lower() for m in _LEADERSHIP_RE.findall(evidence_text)]
    if claim_leadership and not evidence_leadership:
        if _SUPPORT_ONLY_RE.search(evidence_text):
            return "responsibility_inflation"
        return "unsupported_leadership"
    return None


def _fmt_number(value: float) -> str:
    if abs(value - round(value)) < 1e-9:
        return str(int(round(value)))
    return f"{value:.4f}".rstrip("0").rstrip(".")


def canonicalize_units(text: str) -> str:
    """Replace durations, money, percentages and headcounts with tokens."""
    out = text or ""

    def _duration(match: re.Match[str]) -> str:
        amount = float(match.group(1))
        unit = match.group(2).lower().rstrip(".")
        family = _DURATION_UNITS.get(unit)
        if family is None:
            return match.group(0)
        unit_key = unit.lower().rstrip(".")
        if unit_key.startswith("y"):
            months = amount * 12.0
        elif unit_key.startswith("w"):
            months = amount / _UNIT_FACTOR["weeks"]
        else:  # months
            months = amount
        return f" <dur:{_fmt_number(round(months, 4))}mo> "

    def _money(match: re.Match[str]) -> str:
        if match.group("sym"):
            currency = _CURRENCY_SYMBOLS.get(match.group("sym"), "USD")
            amount_raw = match.group("sym_amount")
            suffix = (match.group("suffix") or "").lower()
        elif match.group("code"):
            currency = (match.group("code") or "USD").upper()
            amount_raw = match.group("code_amount")
            suffix = (match.group("code_suffix") or "").lower()
        else:
            currency = (match.group("post_code") or "USD").upper()
            amount_raw = match.group("post_amount")
            suffix = (match.group("post_suffix") or "").lower()
        amount = float(amount_raw.replace(",", ""))
        amount *= _MAGNITUDE.get(suffix, 1.0)
        return f" <money:{currency}:{_fmt_number(amount)}> "

    def _percent(match: re.Match[str]) -> str:
        return f" <pct:{_fmt_number(float(match.group(1)))}> "

    def _head(match: re.Match[str]) -> str:
        return f" <head:{int(float(match.group(1)))}> "

    out = _MONEY_RE.sub(_money, out)
    out = _DURATION_RE.sub(_duration, out)
    out = _PERCENT_RE.sub(_percent, out)
    out = _HEADCOUNT_RE.sub(_head, out)
    return out


def normalize_text(text: str) -> str:
    """Canonical, alias-folded, lowercase representation used for matching."""
    value = canonicalize_units(text or "").lower()
    value = value.replace("—", "-").replace("–", "-").replace("’", "'")
    for alias, canonical in ALIASES.items():
        escaped = re.escape(alias)
        value = re.sub(rf"(?<![\w+#/.-]){escaped}(?![\w+#/.-])", canonical, value)
    value = re.sub(r"[^a-z0-9<>:./+#% -]+", " ", value)
    value = re.sub(r"\s+", " ", value).strip()
    return value


def tokens(text: str) -> list[str]:
    """Normalised token list, keeping canonicalisation tokens intact."""
    return _TOKEN_RE.findall(normalize_text(text))


def content_tokens(text: str) -> frozenset[str]:
    """Tokens minus English stopwords (used for claim coverage)."""
    return frozenset(t for t in tokens(text) if t not in _STOPWORDS)


def numeric_tokens(text: str) -> dict[str, set[str]]:
    """Group canonical number tokens by family: ``{dur: {...}, money: {...}}``."""
    groups: dict[str, set[str]] = {}
    for family, payload in _NUM_TOKEN_RE.findall(normalize_text(text)):
        groups.setdefault(family, set()).add(payload)
    return groups


def similarity(left: str, right: str) -> float:
    """Ratio of canonical strings, cheap enough for a few hundred claims."""
    a = normalize_text(left)
    b = normalize_text(right)
    if not a or not b:
        return 0.0
    if a == b:
        return 1.0
    return SequenceMatcher(None, a, b, autojunk=False).ratio()


@dataclass(frozen=True)
class CausalTriple:
    action: str
    artifact: str
    outcome: str

    def as_dict(self) -> dict[str, str]:
        return {"action": self.action, "artifact": self.artifact, "outcome": self.outcome}


def extract_triple(sentence: str) -> CausalTriple | None:
    """Split a causal sentence into ``(action, artifact, outcome)``."""
    match = _CAUSAL_RE.search(sentence or "")
    if match is None:
        return None
    left = sentence[: match.start()].strip(" ,.;:")
    right = sentence[match.end() :].strip(" ,.;:")
    if not left or not right:
        return None
    # Drop a dangling relative pronoun left by the causal marker so the action
    # stays a clean verb phrase (e.g. "... Kubernetes, which" -> "... Kubernetes").
    left = re.sub(r"[,\s]+(?:which|that)$", "", left).strip(" ,.;:")
    artifact = ""
    artifact_match = _ARTIFACT_RE.search(left)
    if artifact_match is not None:
        artifact = left[artifact_match.end() :].strip(" ,.;:")
        left = left[: artifact_match.start()].strip(" ,.;:")
    if not left or not right:
        return None
    return CausalTriple(action=left, artifact=artifact, outcome=right)


@dataclass
class ClaimResult:
    claim: str
    supported: bool
    reason: str
    matched_evidence: str | None = None
    similarity: float = 0.0
    triple: CausalTriple | None = None
    scope_violation: bool = False
    category: str = "number"
    status: str = ""

    def as_dict(self) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "claim": self.claim,
            "supported": self.supported,
            "reason": self.reason,
            "category": self.category or claim_category(self.claim),
            "status": self.status or (
                "SUPPORTED" if self.supported else (
                    "CONTRADICTED" if self.reason == "contradicted" else "UNSUPPORTED"
                )
            ),
        }
        if self.matched_evidence is not None:
            payload["matched_evidence"] = self.matched_evidence
        if self.triple is not None:
            payload["triple"] = self.triple.as_dict()
        if self.scope_violation:
            payload["scope_violation"] = True
        return payload


@dataclass
class DiffReport:
    """Outcome of one Fact-Diff v2 assessment."""

    scope: str
    results: list[ClaimResult] = field(default_factory=list)
    evidence_atoms: int = 0
    scope_atoms: int = 0
    threshold: float = DEFAULT_UNSUPPORTED_THRESHOLD

    @property
    def total_claims(self) -> int:
        return len(self.results)

    @property
    def unsupported(self) -> list[ClaimResult]:
        return [r for r in self.results if not r.supported]

    @property
    def contradicted(self) -> list[ClaimResult]:
        return [r for r in self.results if r.reason == "contradicted"]

    @property
    def unsupported_claim_rate(self) -> float:
        if not self.results:
            return 0.0
        return len(self.unsupported) / len(self.results)

    @property
    def scope_violations(self) -> list[ClaimResult]:
        return [r for r in self.results if r.scope_violation]

    def passes(self, threshold: float | None = None) -> bool:
        limit = self.threshold if threshold is None else float(threshold)
        return self.unsupported_claim_rate <= limit and not self.scope_violations

    def as_dict(self) -> dict[str, Any]:
        return {
            "scope": self.scope,
            "total_claims": self.total_claims,
            "unsupported_claims": len(self.unsupported),
            "unsupported_claim_rate": round(self.unsupported_claim_rate, 6),
            "threshold": self.threshold,
            "passed": self.passes(),
            "contradicted": [r.claim for r in self.contradicted],
            "scope_violations": [r.claim for r in self.scope_violations],
            "claims": [r.as_dict() for r in self.results],
        }


def _split_claims(text: str) -> list[str]:
    """Split a paragraph into atomic claims on sentences and list bullets."""
    parts = re.split(r"(?<=[.!?])\s+|\n+|;\s+", text or "")
    return [part.strip(" -•\t") for part in parts if len(part.strip(" -•\t")) >= 3]


class FactDiffV2:
    """Validates generated claims against an evidence set."""

    def __init__(
        self,
        *,
        threshold: float = DEFAULT_UNSUPPORTED_THRESHOLD,
        similarity_floor: float = DEFAULT_SIMILARITY_FLOOR,
    ) -> None:
        self.threshold = float(threshold)
        self.similarity_floor = float(similarity_floor)

    def assess(
        self,
        claims: Sequence[str] | str,
        evidence: Sequence[str],
        *,
        scope: FactScope | str = FactScope.CV,
        role_evidence: Sequence[str] = (),
        check_semantics: bool = False,
    ) -> DiffReport:
        """Assess every claim against the allowed evidence for ``scope``."""
        scope_key = scope.value if isinstance(scope, FactScope) else str(scope)
        if scope_key not in {s.value for s in FactScope}:
            raise ValueError(f"unknown fact scope: {scope_key}")

        if isinstance(claims, str):
            claim_list = _split_claims(claims)
        else:
            claim_list = [str(c).strip() for c in claims if str(c).strip()]

        master_atoms = [str(e) for e in evidence if str(e).strip()]
        role_atoms = [str(e) for e in role_evidence if str(e).strip()]
        allowed_atoms = (
            master_atoms + role_atoms if scope_key == FactScope.COVER_LETTER.value else master_atoms
        )
        disallowed_atoms = [] if scope_key == FactScope.COVER_LETTER.value else role_atoms

        allowed_tokens = frozenset().union(*(content_tokens(a) for a in allowed_atoms)) if allowed_atoms else frozenset()
        allowed_numbers = _merge_numbers(allowed_atoms)
        fuzzy_atoms = [a for a in allowed_atoms if len(tokens(a)) <= _MAX_FUZZY_TOKENS]

        report = DiffReport(
            scope=scope_key,
            evidence_atoms=len(master_atoms),
            scope_atoms=len(allowed_atoms),
            threshold=self.threshold,
        )

        for claim in claim_list:
            result = self._assess_claim(
                claim,
                allowed_atoms=allowed_atoms,
                allowed_tokens=allowed_tokens,
                allowed_numbers=allowed_numbers,
                fuzzy_atoms=fuzzy_atoms,
            )
            result.category = claim_category(claim)
            if disallowed_atoms and not result.supported:
                claim_tokens = content_tokens(claim)
                if claim_tokens and any(
                    claim_tokens <= content_tokens(atom) for atom in disallowed_atoms
                ):
                    result.scope_violation = True
                    result.reason = "outside_scope"
                    result.matched_evidence = None
            if check_semantics:
                violation = semantic_violations(claim, allowed_atoms)
                if violation is not None:
                    result.supported = False
                    result.reason = violation
                    result.status = (
                        "CONTRADICTED" if violation.endswith("inflation") else "UNSUPPORTED"
                    )
                    result.matched_evidence = None
            if not result.status:
                result.status = (
                    "SUPPORTED" if result.supported else (
                        "CONTRADICTED" if result.reason == "contradicted" else "UNSUPPORTED"
                    )
                )
            report.results.append(result)
        return report

    def _assess_claim(
        self,
        claim: str,
        *,
        allowed_atoms: Sequence[str],
        allowed_tokens: frozenset[str],
        allowed_numbers: dict[str, set[str]],
        fuzzy_atoms: Sequence[str],
    ) -> ClaimResult:
        claim_numbers = numeric_tokens(claim)
        for family, values in claim_numbers.items():
            known = allowed_numbers.get(family)
            if known is not None and known and not values <= known:
                # Same subject but a number that appears nowhere in evidence.
                return ClaimResult(claim, False, "contradicted")

        triple = extract_triple(claim)
        if triple is not None:
            return self._assess_triple(claim, triple, allowed_atoms, allowed_tokens)

        claim_tokens = content_tokens(claim)
        if not claim_tokens:
            return ClaimResult(claim, False, "no_content")
        if claim_tokens <= allowed_tokens:
            return ClaimResult(
                claim,
                True,
                "token_subset",
                matched_evidence=_best_atom(claim, allowed_atoms) or None,
                similarity=1.0,
            )

        best_atom = None
        best_score = 0.0
        for atom in fuzzy_atoms:
            score = similarity(claim, atom)
            if score > best_score:
                best_atom, best_score = atom, score
        if best_atom is not None and best_score >= self.similarity_floor:
            return ClaimResult(
                claim,
                True,
                "fuzzy_match",
                matched_evidence=best_atom,
                similarity=round(best_score, 4),
            )

        # Numbers may be paraphrased away, but not invented.
        return ClaimResult(
            claim,
            False,
            "unsupported",
            matched_evidence=best_atom,
            similarity=round(best_score, 4),
        )

    def _assess_triple(
        self,
        claim: str,
        triple: CausalTriple,
        allowed_atoms: Sequence[str],
        allowed_tokens: frozenset[str],
    ) -> ClaimResult:
        needed = content_tokens(triple.action) | content_tokens(triple.outcome)
        if triple.artifact:
            needed |= content_tokens(triple.artifact)
        missing = {t for t in needed if t not in allowed_tokens and not t.startswith("<")}
        if needed and not missing:
            return ClaimResult(
                claim,
                True,
                "causal_triple",
                matched_evidence=_best_atom(claim, allowed_atoms) or None,
                similarity=1.0,
                triple=triple,
            )
        return ClaimResult(
            claim,
            False,
            "causal_triple_unsupported",
            triple=triple,
            matched_evidence=_best_atom(claim, allowed_atoms) or None,
        )


def _merge_numbers(atoms: Iterable[str]) -> dict[str, set[str]]:
    merged: dict[str, set[str]] = {}
    for atom in atoms:
        for family, values in numeric_tokens(atom).items():
            merged.setdefault(family, set()).update(values)
    return merged


def _best_atom(claim: str, atoms: Sequence[str]) -> str | None:
    claim_tokens = content_tokens(claim)
    for atom in atoms:
        if claim_tokens and claim_tokens <= content_tokens(atom):
            return atom
    best = None
    best_score = 0.0
    for atom in atoms[:200]:
        score = similarity(claim, atom)
        if score > best_score:
            best, best_score = atom, score
    return best


def assess_claims(
    claims: Sequence[str] | str,
    evidence: Sequence[str],
    *,
    scope: FactScope | str = FactScope.CV,
    role_evidence: Sequence[str] = (),
    threshold: float = DEFAULT_UNSUPPORTED_THRESHOLD,
    check_semantics: bool = False,
) -> DiffReport:
    """Module-level convenience wrapper around :class:`FactDiffV2`."""
    return FactDiffV2(threshold=threshold).assess(
        claims, evidence, scope=scope, role_evidence=role_evidence, check_semantics=check_semantics
    )
