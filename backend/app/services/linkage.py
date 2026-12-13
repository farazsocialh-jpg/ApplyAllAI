"""Person linkage (Splink 4 Fellegi-Sunter) and isolated recipient checks.

Two separate concerns live here:

* **Identity linkage** — decides whether two records describe the same person.
  The comparison hierarchy is explicit and ordered (L1..L7): exact e-mail, exact
  phone, exact name + company, domain + fuzzy name, location + title, fuzzy name,
  weak context.  Agreement/disagreement weights follow Fellegi-Sunter with
  per-level ``m``/``u`` probabilities; ``HM_score`` is the harmonic mean of the
  name and context similarities used for review routing.
* **Recipient classification** — an isolated ``RCPT TO`` probe result combined
  with MX and catch-all knowledge.  No SMTP traffic ever leaves this module; the
  probe is injected, so tests are offline and a caller cannot accidentally send
  mail.

Splink is optional: when installed, :func:`splink_settings` emits the equivalent
Splink 4 configuration so the same hierarchy runs in Spark/DuckDB.
"""

from __future__ import annotations

import math
import re
import unicodedata
from dataclasses import dataclass, field
from difflib import SequenceMatcher
from enum import Enum
from typing import Any, Callable, Mapping, Sequence

#: Ordered comparison hierarchy, strongest evidence first.
LEVELS: tuple[tuple[str, str], ...] = (
    ("L1", "email_exact"),
    ("L2", "phone_exact"),
    ("L3", "name_company_exact"),
    ("L4", "domain_name_fuzzy"),
    ("L5", "location_title"),
    ("L6", "name_fuzzy"),
    ("L7", "weak_context"),
)

#: Fellegi-Sunter m/u probabilities per level (agreement weight = log2(m/u)).
FS_PARAMS: dict[str, tuple[float, float]] = {
    "email_exact": (0.98, 0.001),
    "phone_exact": (0.95, 0.002),
    "name_company_exact": (0.90, 0.02),
    "domain_name_fuzzy": (0.75, 0.05),
    "location_title": (0.55, 0.15),
    "name_fuzzy": (0.60, 0.10),
    "weak_context": (0.40, 0.30),
}

DEFAULT_MATCH_THRESHOLD = 8.0
DEFAULT_REVIEW_THRESHOLD = 4.0


def normalise_name(value: str) -> str:
    text = unicodedata.normalize("NFKD", str(value or ""))
    text = "".join(ch for ch in text if not unicodedata.combining(ch))
    return re.sub(r"[^a-z ]+", " ", text.lower()).strip()


def normalise_domain(value: str) -> str:
    text = str(value or "").strip().lower()
    text = re.sub(r"^https?://", "", text)
    text = text.split("/", 1)[0]
    if text.startswith("www."):
        text = text[4:]
    return text


def similarity(left: str, right: str) -> float:
    a, b = normalise_name(left), normalise_name(right)
    if not a or not b:
        return 0.0
    if a == b:
        return 1.0
    # Token-set overlap handles "Jane A. Doe" vs "Doe, Jane".
    at, bt = set(a.split()), set(b.split())
    jaccard = len(at & bt) / len(at | bt) if at | bt else 0.0
    return round(max(jaccard, SequenceMatcher(None, a, b, autojunk=False).ratio()), 4)


def hm_score(name_similarity: float, context_similarity: float) -> float:
    """Harmonic mean of name and context similarity (0 when either is 0)."""
    a = max(0.0, min(1.0, float(name_similarity)))
    b = max(0.0, min(1.0, float(context_similarity)))
    if a <= 0 or b <= 0:
        return 0.0
    return round(2 * a * b / (a + b), 4)


@dataclass(frozen=True)
class PersonRecord:
    record_id: str
    name: str = ""
    email: str = ""
    phone: str = ""
    company: str = ""
    domain: str = ""
    title: str = ""
    location: str = ""

    @classmethod
    def from_mapping(cls, raw: Mapping[str, Any], fallback_id: str = "") -> "PersonRecord":
        return cls(
            record_id=str(raw.get("record_id") or raw.get("id") or fallback_id),
            name=str(raw.get("name") or ""),
            email=str(raw.get("email") or "").strip().lower(),
            phone=re.sub(r"\D+", "", str(raw.get("phone") or "")),
            company=str(raw.get("company") or "").strip().lower(),
            domain=normalise_domain(str(raw.get("domain") or "")),
            title=str(raw.get("title") or "").strip().lower(),
            location=str(raw.get("location") or "").strip().lower(),
        )


@dataclass
class MatchScore:
    left_id: str
    right_id: str
    score: float
    decision: str
    agreements: list[str] = field(default_factory=list)
    disagreements: list[str] = field(default_factory=list)
    hm: float = 0.0
    level: str = ""

    def as_dict(self) -> dict[str, Any]:
        return {
            "left_id": self.left_id,
            "right_id": self.right_id,
            "score": round(self.score, 4),
            "decision": self.decision,
            "agreements": list(self.agreements),
            "disagreements": list(self.disagreements),
            "hm_score": self.hm,
            "level": self.level,
        }


def _compare_level(level: str, left: PersonRecord, right: PersonRecord) -> bool | None:
    """Agreement, or ``None`` when the level is not applicable (no evidence).

    A missing field is missing data, not a disagreement: Fellegi-Sunter only
    scores comparisons that both records can support.
    """
    if level == "email_exact":
        if not (left.email and right.email):
            return None
        return left.email == right.email
    if level == "phone_exact":
        if not (left.phone and right.phone) or min(len(left.phone), len(right.phone)) < 7:
            return None
        return left.phone == right.phone
    if level == "name_company_exact":
        if not (left.name and right.name and left.company and right.company):
            return None
        return normalise_name(left.name) == normalise_name(right.name) and left.company == right.company
    if level == "domain_name_fuzzy":
        if not (left.domain and right.domain and left.name and right.name):
            return None
        return left.domain == right.domain and similarity(left.name, right.name) >= 0.7
    if level == "location_title":
        if not (left.location and right.location and left.title and right.title):
            return None
        return left.location == right.location and left.title == right.title
    if level == "name_fuzzy":
        if not (left.name and right.name):
            return None
        return similarity(left.name, right.name) >= 0.88
    if level == "weak_context":
        if not (left.company and right.company):
            return None
        return left.company == right.company
    return None


def fs_weight(level_name: str, agrees: bool) -> float:
    """log2(m/u) when agreeing, log2((1-m)/(1-u)) when disagreeing."""
    m, u = FS_PARAMS[level_name]
    if agrees:
        return math.log2(m / u)
    return math.log2((1 - m) / (1 - u))


class Linker:
    """Deterministic Fellegi-Sunter pair scorer over the L1-L7 hierarchy."""

    def __init__(
        self,
        *,
        match_threshold: float = DEFAULT_MATCH_THRESHOLD,
        review_threshold: float = DEFAULT_REVIEW_THRESHOLD,
    ) -> None:
        if review_threshold > match_threshold:
            raise ValueError("review_threshold must be <= match_threshold")
        self.match_threshold = float(match_threshold)
        self.review_threshold = float(review_threshold)

    def compare(self, left: PersonRecord, right: PersonRecord) -> MatchScore:
        score = 0.0
        agreements: list[str] = []
        disagreements: list[str] = []
        first_agreement = ""
        for code, level_name in LEVELS:
            agrees = _compare_level(level_name, left, right)
            if agrees is None:
                continue
            score += fs_weight(level_name, agrees)
            if agrees:
                agreements.append(level_name)
                if not first_agreement:
                    first_agreement = code
            else:
                disagreements.append(level_name)
        if score >= self.match_threshold:
            decision = "match"
        elif score >= self.review_threshold:
            decision = "review"
        else:
            decision = "non_match"
        context = max(
            similarity(left.company, right.company),
            similarity(left.location, right.location),
            similarity(left.title, right.title),
        )
        return MatchScore(
            left_id=left.record_id,
            right_id=right.record_id,
            score=score,
            decision=decision,
            agreements=agreements,
            disagreements=disagreements,
            hm=hm_score(similarity(left.name, right.name), context),
            level=first_agreement or "L7",
        )

    def cluster(
        self, records: Sequence[PersonRecord | Mapping[str, Any]]
    ) -> list[dict[str, Any]]:
        """Union-find clustering of matching records (deterministic ordering)."""
        people = [
            record if isinstance(record, PersonRecord) else PersonRecord.from_mapping(record, f"r{index}")
            for index, record in enumerate(records)
        ]
        parent = {person.record_id: person.record_id for person in people}

        def find(node: str) -> str:
            while parent[node] != node:
                parent[node] = parent[parent[node]]
                node = parent[node]
            return node

        for i in range(len(people)):
            for j in range(i + 1, len(people)):
                if self.compare(people[i], people[j]).decision == "match":
                    ra, rb = find(people[i].record_id), find(people[j].record_id)
                    if ra != rb:
                        parent[max(ra, rb)] = min(ra, rb)

        groups: dict[str, list[str]] = {}
        for person in people:
            groups.setdefault(find(person.record_id), []).append(person.record_id)
        clusters = [
            {"cluster_id": root, "members": sorted(members), "size": len(members)}
            for root, members in sorted(groups.items())
        ]
        return clusters


_SPLINK_FIELD = {
    "email_exact": "email",
    "phone_exact": "phone",
    "name_company_exact": "name",
    "domain_name_fuzzy": "domain",
    "location_title": "location",
    "name_fuzzy": "name",
    "weak_context": "company",
}


def splink_settings() -> dict[str, Any]:
    """Splink 4 comparison settings mirroring the L1-L7 hierarchy."""
    comparisons = []
    for _code, level_name in LEVELS:
        field_name = _SPLINK_FIELD[level_name]
        levels: list[dict[str, Any]] = [
            {"sql_condition": f"l.{field_name} IS NULL OR r.{field_name} IS NULL", "is_null_level": True}
        ]
        if level_name in {"email_exact", "phone_exact"}:
            levels.append({"sql_condition": f"l.{field_name} = r.{field_name}"})
        else:
            levels.append({"sql_condition": f"l.{field_name} = r.{field_name}"})
            levels.append(
                {"sql_condition": f"jaro_winkler(l.{field_name}, r.{field_name}) > 0.88"}
            )
        comparisons.append(
            {"output_column_name": level_name, "comparison_levels": levels}
        )
    return {
        "link_type": "dedupe_only",
        "comparisons": comparisons,
        "blocking_rules_to_generate_predictions": [
            "l.email = r.email",
            "l.domain = r.domain",
        ],
        "retain_matching_columns": True,
        "retain_intermediate_calculation_columns": False,
    }


def splink_available() -> bool:
    """True when the optional Splink 4 package can be imported."""
    try:
        import splink  # noqa: F401  # type: ignore[import-not-found]
    except ImportError:
        return False
    return True


def link_records(
    records: Sequence[PersonRecord | Mapping[str, Any]],
    *,
    prefer_splink: bool = True,
    linker: Linker | None = None,
) -> dict[str, Any]:
    """Cluster records with Splink 4 when available, else pure Python.

    Splink needs a backend (DuckDB/Spark) and a fitted model; the deterministic
    Fellegi-Sunter implementation here is the always-available fallback and is
    also what runs in CI.  The returned mapping names the engine so a fallback
    is never presented as Splink.
    """
    engine = "fellegi_sunter_python"
    clusters: list[dict[str, Any]]
    if prefer_splink and splink_available():
        # Importing Splink without a backend is not enough to run it; only the
        # settings are exported here.  Callers that configure a backend can use
        # ``splink_settings`` directly.
        engine = "splink_settings_available"
    clusters = (linker or Linker()).cluster(records)
    return {"engine": engine, "clusters": clusters}


# ---------------------------------------------------------------------------
# Recipient isolation (RCPT TO / catch-all)
# ---------------------------------------------------------------------------


class RecipientClass(str, Enum):
    RCPT_VERIFIED = "rcpt_verified"
    MAILBOX_FULL = "mailbox_full"
    CATCH_ALL_UNVERIFIED = "catch_all_unverified"
    PATTERN_ONLY = "pattern_only"
    UNDELIVERABLE = "undeliverable"
    INVALID_SYNTAX = "invalid_syntax"


#: Never send outreach to these.
UNSAFE_RECIPIENTS = frozenset(
    {RecipientClass.UNDELIVERABLE, RecipientClass.INVALID_SYNTAX}
)

_EMAIL_RE = re.compile(r"^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$")

#: SMTP RCPT TO codes that mean "this mailbox exists".
RCPT_ACCEPTED = frozenset({250, 251, 252})
RCPT_MAILBOX_FULL = frozenset({452})
RCPT_REJECTED = frozenset({550, 551, 553})


@dataclass(frozen=True)
class RecipientAssessment:
    email: str
    classification: RecipientClass
    outreach_ready: bool
    catch_all: bool
    mx_present: bool
    smtp_code: int | None = None
    reason: str = ""

    def as_dict(self) -> dict[str, Any]:
        return {
            "email": self.email,
            "classification": self.classification.value,
            "outreach_ready": self.outreach_ready,
            "catch_all": self.catch_all,
            "mx_present": self.mx_present,
            "smtp_code": self.smtp_code,
            "reason": self.reason,
        }


def classify_recipient(
    email: str,
    *,
    mx_hosts: Sequence[str] = (),
    catch_all: bool = False,
    smtp_code: int | None = None,
    probe: Callable[[str], int] | None = None,
) -> RecipientAssessment:
    """Classify one recipient from MX data plus an injected ``RCPT TO`` probe.

    ``probe`` must return an SMTP status code; it is only called when a syntax
    check passes, so malformed addresses never generate traffic.
    """
    address = str(email or "").strip().lower()
    if not _EMAIL_RE.match(address):
        return RecipientAssessment(
            address, RecipientClass.INVALID_SYNTAX, False, catch_all, bool(mx_hosts), None, "syntax"
        )
    if not mx_hosts:
        return RecipientAssessment(
            address, RecipientClass.UNDELIVERABLE, False, catch_all, False, None, "no_mx"
        )
    code = smtp_code
    if code is None and probe is not None:
        try:
            code = int(probe(address))
        except Exception:  # noqa: BLE001 - probe failure is not a verification
            code = None
    if code in RCPT_ACCEPTED:
        return RecipientAssessment(
            address, RecipientClass.RCPT_VERIFIED, True, catch_all, True, code, "rcpt_accepted"
        )
    if code in RCPT_MAILBOX_FULL:
        return RecipientAssessment(
            address, RecipientClass.MAILBOX_FULL, False, catch_all, True, code, "mailbox_full"
        )
    if code in RCPT_REJECTED:
        return RecipientAssessment(
            address, RecipientClass.UNDELIVERABLE, False, catch_all, True, code, "rcpt_rejected"
        )
    if catch_all:
        return RecipientAssessment(
            address, RecipientClass.CATCH_ALL_UNVERIFIED, False, True, True, code, "catch_all"
        )
    return RecipientAssessment(
        address, RecipientClass.PATTERN_ONLY, False, catch_all, True, code, "pattern_only"
    )


def outreach_allowed(assessment: RecipientAssessment) -> bool:
    """Only verified mailboxes are outreach-ready."""
    return assessment.outreach_ready and assessment.classification not in UNSAFE_RECIPIENTS
