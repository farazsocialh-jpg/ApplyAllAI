"""Remote-work eligibility intelligence (Phase 5).

A job labelled "remote" is not automatically worldwide.  This module extracts
location/time-zone/residency restrictions from the job text and produces a
structured eligibility assessment against a user's preferences.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
import re


class WorkArrangement(str, Enum):
    FULLY_REMOTE = "fully_remote"
    HYBRID = "hybrid"
    ONSITE = "onsite"
    FLEXIBLE = "flexible"
    NOT_SPECIFIED = "not_specified"


@dataclass
class RemoteEligibility:
    arrangement: WorkArrangement
    allowed_countries: list[str] = field(default_factory=list)  # ISO codes; empty = unspecified
    restricted: bool = False  # True when an explicit restriction was found
    time_zone_restrictions: list[str] = field(default_factory=list)
    residency_required: bool = False
    relocation_required: bool = False
    worldwide: bool = False
    evidence: list[str] = field(default_factory=list)


# Arrangement detection.
_REMOTE_PAT = re.compile(r"\bremote\b", re.I)
_HYBRID_PAT = re.compile(r"\bhybrid\b", re.I)
_ONSITE_PAT = re.compile(r"\b(on[- ]?site|in[- ]?office|on location)\b", re.I)
_FLEX_PAT = re.compile(r"\bflexible\b", re.I)

# Restriction phrases.
_COUNTRY_RESTRICT_PAT = re.compile(
    r"(must\s+be\s+(located|based|resident)\s+in|"
    r"only\s+(open\s+to|accepting|considering)\s+(candidates|applicants)?\s*(in|from)|"
    r"remote\s+(in|from|within)\s+[A-Z][a-z]+(?:\s+[A-Z][a-z]+)*|"
    r"remote\s+[-–]\s*[A-Z]{2}\b|"
    r"residents?\s+of\s+[A-Z][a-z]+(?:\s+[A-Z][a-z]+)*|"
    r"must\s+reside\s+in)",
    re.I,
)

_WORLDWIDE_PAT = re.compile(
    r"(anywhere\s+in\s+the\s+world|worldwide|global\s+remote|work\s+from\s+anywhere|"
    r"remote\s+worldwide|location\s+independent)",
    re.I,
)

_TZ_PAT = re.compile(r"\b(UTC|GMT|EST|PST|CET|IST|JST|AEST)[+-]?\d*\b", re.I)
_TZ_RESTRICT_PAT = re.compile(r"(time\s*zone|timezone|working\s+hours?\s+(overlap|in))", re.I)

_RESIDENCY_PAT = re.compile(r"\b(residency|resident|must\s+reside|based\s+in)\b", re.I)
_RELOCATION_PAT = re.compile(r"\b(relocat(e|ion)|willing\s+to\s+relocate)\b", re.I)

# Country name -> ISO code (small, common).  We also accept raw ISO codes.
_COUNTRY_TO_ISO = {
    "united states": "US", "usa": "US", "us": "US",
    "united kingdom": "GB", "uk": "GB", "great britain": "GB",
    "canada": "CA", "germany": "DE", "france": "FR", "india": "IN",
    "australia": "AU", "netherlands": "NL", "spain": "ES", "italy": "IT",
    "brazil": "BR", "mexico": "MX", "poland": "PL", "portugal": "PT",
    "ireland": "IE", "sweden": "SE", "norway": "NO", "denmark": "DK",
    "finland": "FI", "switzerland": "CH", "austria": "AT", "belgium": "BE",
    "singapore": "SG", "japan": "JP", "south korea": "KR", "china": "CN",
    "new zealand": "NZ", "south africa": "ZA", "uae": "AE",
    "united arab emirates": "AE", "saudi arabia": "SA",
}


def _extract_countries(text: str) -> list[str]:
    found: list[str] = []
    seen: set[str] = set()
    # ISO codes in restriction context.
    for m in re.finditer(r"\b([A-Z]{2})\b", text):
        code = m.group(1)
        if code in {"US", "UK", "EU", "GB"} or code in _COUNTRY_TO_ISO.values():
            if code not in seen:
                seen.add(code)
                found.append(code)
    # Country names.
    lowered = text.lower()
    for name, code in _COUNTRY_TO_ISO.items():
        if re.search(r"\b" + re.escape(name) + r"\b", lowered):
            if code not in seen:
                seen.add(code)
                found.append(code)
    return found


def classify_remote(text: str | None, work_mode_hint: str | None = None) -> RemoteEligibility:
    """Classify work arrangement and remote restrictions from job text."""
    text = text or ""
    lowered = text.lower()

    # Arrangement.
    if _HYBRID_PAT.search(text):
        arrangement = WorkArrangement.HYBRID
    elif _ONSITE_PAT.search(text):
        arrangement = WorkArrangement.ONSITE
    elif _REMOTE_PAT.search(text):
        arrangement = WorkArrangement.FULLY_REMOTE
    elif _FLEX_PAT.search(text):
        arrangement = WorkArrangement.FLEXIBLE
    else:
        arrangement = WorkArrangement.NOT_SPECIFIED

    if work_mode_hint:
        hint = work_mode_hint.strip().lower()
        if hint in ("remote", "fully_remote"):
            arrangement = WorkArrangement.FULLY_REMOTE
        elif hint == "hybrid":
            arrangement = WorkArrangement.HYBRID
        elif hint in ("onsite", "on_site"):
            arrangement = WorkArrangement.ONSITE
        elif hint == "flexible":
            arrangement = WorkArrangement.FLEXIBLE

    worldwide = bool(_WORLDWIDE_PAT.search(text))

    restricted = False
    allowed: list[str] = []
    evidence: list[str] = []

    for m in _COUNTRY_RESTRICT_PAT.finditer(text):
        restricted = True
        snippet = " ".join(text[max(0, m.start() - 40): m.end() + 40].split())
        evidence.append(snippet)
        allowed.extend(_extract_countries(snippet))

    # Dedupe allowed countries.
    seen: set[str] = set()
    deduped: list[str] = []
    for c in allowed:
        if c not in seen:
            seen.add(c)
            deduped.append(c)
    allowed = deduped

    if worldwide:
        restricted = False
        allowed = []

    tz_restrictions: list[str] = []
    if _TZ_RESTRICT_PAT.search(text):
        for m in _TZ_PAT.finditer(text):
            tz_restrictions.append(m.group(0))
    tz_restrictions = list(dict.fromkeys(tz_restrictions))

    residency_required = bool(_RESIDENCY_PAT.search(text))
    relocation_required = bool(_RELOCATION_PAT.search(text))

    return RemoteEligibility(
        arrangement=arrangement,
        allowed_countries=allowed,
        restricted=restricted,
        time_zone_restrictions=tz_restrictions,
        residency_required=residency_required,
        relocation_required=relocation_required,
        worldwide=worldwide,
        evidence=evidence,
    )


def is_eligible(
    eligibility: RemoteEligibility,
    user_country: str | None = None,
    user_willing_to_relocate: bool = False,
    remote_only: bool = False,
) -> tuple[bool, str]:
    """Return (eligible, reason)."""
    if remote_only and eligibility.arrangement not in (
        WorkArrangement.FULLY_REMOTE,
        WorkArrangement.FLEXIBLE,
    ):
        return False, "not remote"
    if eligibility.arrangement == WorkArrangement.ONSITE:
        if user_country and eligibility.allowed_countries and user_country.upper() not in eligibility.allowed_countries:
            return False, "onsite location mismatch"
    if eligibility.restricted and eligibility.allowed_countries:
        if user_country and user_country.upper() not in eligibility.allowed_countries:
            if not (user_willing_to_relocate and eligibility.relocation_required):
                return False, "country restriction"
    if eligibility.residency_required and user_country and eligibility.allowed_countries:
        if user_country.upper() not in eligibility.allowed_countries:
            return False, "residency required"
    return True, "ok"


__all__ = [
    "RemoteEligibility",
    "WorkArrangement",
    "classify_remote",
    "is_eligible",
]
