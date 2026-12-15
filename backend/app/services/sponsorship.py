"""Sponsorship intelligence (Phase 5).

Classifies visa-sponsorship statements found in a job posting into one of:

    CONFIRMED_AVAILABLE
    CONFIRMED_UNAVAILABLE
    WORK_AUTHORIZATION_REQUIRED
    NOT_MENTIONED
    UNCERTAIN

The classifier is evidence-based: it returns the supporting text snippet and the
location (section) where it was found.  ``NOT_MENTIONED`` is never converted
into ``CONFIRMED_AVAILABLE``.  Ambiguous or conflicting statements yield
``UNCERTAIN``.
"""

from __future__ import annotations

from dataclasses import dataclass
from enum import Enum
import re


class SponsorshipStatus(str, Enum):
    CONFIRMED_AVAILABLE = "CONFIRMED_AVAILABLE"
    CONFIRMED_UNAVAILABLE = "CONFIRMED_UNAVAILABLE"
    WORK_AUTHORIZATION_REQUIRED = "WORK_AUTHORIZATION_REQUIRED"
    NOT_MENTIONED = "NOT_MENTIONED"
    UNCERTAIN = "UNCERTAIN"


@dataclass(frozen=True)
class SponsorshipEvidence:
    status: SponsorshipStatus
    evidence_text: str | None
    source_location: str | None  # e.g. "description:requirements"
    confidence: float


# Positive phrases (sponsorship available).  Order matters: more specific first.
_AVAILABLE_PATTERNS: list[tuple[re.Pattern[str], str]] = [
    (re.compile(r"visa\s+sponsorship\s+(is\s+)?(available|provided|offered|supported)", re.I), "description"),
    (re.compile(r"(we\s+)?(do\s+)?sponsor\s+(visas?|work\s+permits?|h[- ]?1b)", re.I), "description"),
    (re.compile(r"sponsorship\s+(available|provided|offered)", re.I), "description"),
    (re.compile(r"will\s+sponsor", re.I), "description"),
    (re.compile(r"visa\s+sponsorship\s*[:\-]\s*yes", re.I), "description"),
]

_UNAVAILABLE_PATTERNS: list[re.Pattern[str]] = [
    re.compile(r"(no|not|without)\s+visa\s+sponsorship", re.I),
    re.compile(r"unable\s+to\s+sponsor", re.I),
    re.compile(r"cannot\s+sponsor", re.I),
    re.compile(r"does\s+not\s+sponsor", re.I),
    re.compile(r"we\s+(do\s+not|don'?t)\s+sponsor", re.I),
    re.compile(r"sponsorship\s+(not\s+)?(available|provided)\s*[:\-]\s*no", re.I),
    re.compile(r"no\s+sponsorship", re.I),
]

_WORK_AUTH_PATTERNS: list[re.Pattern[str]] = [
    re.compile(r"(must\s+)?(be\s+)?(authorized|eligible)\s+to\s+work", re.I),
    re.compile(r"right\s+to\s+work", re.I),
    re.compile(r"work\s+authorization\s+required", re.I),
    re.compile(r"must\s+have\s+(valid\s+)?work\s+(permit|visa|authorization)", re.I),
    re.compile(r"no\s+sponsorship\s+(will\s+be\s+)?provided", re.I),
    re.compile(r"applicants\s+must\s+be\s+authorized", re.I),
    re.compile(r"legally\s+authorized\s+to\s+work", re.I),
]

# Section heading detection to populate source_location.
_SECTION_HEADINGS = re.compile(
    r"(requirements?|qualifications?|eligibility|work\s+authorization|visa|sponsorship|about\s+the\s+role)",
    re.I,
)


def _snippet(text: str, match: re.Match[str], window: int = 80) -> str:
    start = max(0, match.start() - window)
    end = min(len(text), match.end() + window)
    return " ".join(text[start:end].split())


def _locate_section(text: str, index: int) -> str:
    # Walk backwards from index to find the nearest heading line.
    prefix = text[:index]
    lines = prefix.splitlines()
    for line in reversed(lines):
        stripped = line.strip().lstrip("#").strip().rstrip(":").strip()
        if stripped and len(stripped) <= 80 and _SECTION_HEADINGS.search(stripped):
            return stripped.lower().replace(" ", "_")
    return "description"


def classify_sponsorship(text: str | None) -> SponsorshipEvidence:
    """Classify sponsorship status from raw job description text."""
    if not text or not text.strip():
        return SponsorshipEvidence(
            status=SponsorshipStatus.NOT_MENTIONED,
            evidence_text=None,
            source_location=None,
            confidence=0.0,
        )

    # Collect all candidate matches with their type.
    available_hits: list[tuple[int, re.Match[str], str]] = []
    unavailable_hits: list[tuple[int, re.Match[str]]] = []
    work_auth_hits: list[tuple[int, re.Match[str]]] = []

    for pattern, _ in _AVAILABLE_PATTERNS:
        for m in pattern.finditer(text):
            # Skip negated occurrences (e.g. "unable to sponsor", "do not sponsor").
            window_start = max(0, m.start() - 30)
            prefix = text[window_start:m.start()].lower()
            if any(neg in prefix for neg in ("not ", "no ", "unable ", "cannot ", "don't ", "do not ", "doesn't ", "does not ")):
                continue
            available_hits.append((m.start(), m, pattern.pattern))

    for pattern in _UNAVAILABLE_PATTERNS:
        for m in pattern.finditer(text):
            unavailable_hits.append((m.start(), m))

    for pattern in _WORK_AUTH_PATTERNS:
        for m in pattern.finditer(text):
            work_auth_hits.append((m.start(), m))

    # Conflicting signals -> UNCERTAIN.
    has_avail = bool(available_hits)
    has_unavail = bool(unavailable_hits)

    if has_avail and has_unavail:
        # pick the first available hit for evidence
        idx, match, _ = sorted(available_hits, key=lambda x: x[0])[0]
        return SponsorshipEvidence(
            status=SponsorshipStatus.UNCERTAIN,
            evidence_text=_snippet(text, match),
            source_location=_locate_section(text, idx),
            confidence=0.3,
        )

    if has_unavail:
        idx, match = sorted(unavailable_hits, key=lambda x: x[0])[0]
        return SponsorshipEvidence(
            status=SponsorshipStatus.CONFIRMED_UNAVAILABLE,
            evidence_text=_snippet(text, match),
            source_location=_locate_section(text, idx),
            confidence=0.85,
        )

    if has_avail:
        idx, match, _ = sorted(available_hits, key=lambda x: x[0])[0]
        return SponsorshipEvidence(
            status=SponsorshipStatus.CONFIRMED_AVAILABLE,
            evidence_text=_snippet(text, match),
            source_location=_locate_section(text, idx),
            confidence=0.85,
        )

    if work_auth_hits:
        idx, match = sorted(work_auth_hits, key=lambda x: x[0])[0]
        return SponsorshipEvidence(
            status=SponsorshipStatus.WORK_AUTHORIZATION_REQUIRED,
            evidence_text=_snippet(text, match),
            source_location=_locate_section(text, idx),
            confidence=0.6,
        )

    return SponsorshipEvidence(
        status=SponsorshipStatus.NOT_MENTIONED,
        evidence_text=None,
        source_location=None,
        confidence=0.0,
    )


__all__ = ["SponsorshipEvidence", "SponsorshipStatus", "classify_sponsorship"]
