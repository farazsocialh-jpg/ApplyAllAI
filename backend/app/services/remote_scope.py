"""Remote reach of a posting: worldwide, a region, a country, or unclear.

The three non-neutral scopes are decided from the posting's own words, never
from silence. A remote posting that names no reach stays ``UNCLEAR`` with no
countries, so a country filter cannot treat it as a match.

Every decided scope carries evidence: the phrase that decided it, where in the
posting it appears, the source URL, the observation time and a confidence.
"""

from __future__ import annotations

import re
from datetime import datetime, timezone
from typing import Any

from . import regions

#: Phrases that state the role is open everywhere. Matched as whole phrases.
WORLDWIDE_PHRASES: tuple[str, ...] = (
    "worldwide",
    "world wide",
    "work from anywhere",
    "anywhere in the world",
    "fully global",
    "global remote",
    "remote anywhere",
    "location independent",
)

#: Words that make a worldwide claim conditional, so the scope stays unclear.
EXCLUSION_WORDS: tuple[str, ...] = (
    "except",
    "excluding",
    "exclude",
    "not available in",
    "outside of",
    "except for",
)


def _now_iso() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _phrase_in(phrase: str, text: str) -> bool:
    pattern = r"(?<![a-z])" + re.escape(phrase) + r"(?![a-z])"
    return re.search(pattern, text) is not None


def _evidence(
    *,
    quote: str,
    location: str,
    source_url: str | None,
    observed_at: str | None,
    confidence: float,
) -> dict[str, Any]:
    return {
        "source": "posting_text",
        "source_url": source_url,
        "observed_at": observed_at or _now_iso(),
        "confidence": confidence,
        "method": "DERIVED",
        "quote": quote[:200],
        "location": location,
    }


def remote_scope_from_text(
    *,
    location_text: str | None = None,
    description: str | None = None,
    work_mode: str | None = None,
    remote: bool | None = None,
    source_url: str | None = None,
    observed_at: str | None = None,
) -> dict[str, Any]:
    """Return the contract fields for one posting's remote reach.

    The result always has ``scope``, ``countries``, ``region`` and ``evidence``.
    Only a remote posting gets a scope other than ``UNCLEAR``: an onsite role
    has no remote reach to state.
    """
    location = str(location_text or "").strip()
    body = str(description or "")[:4000]
    is_remote = remote if remote is not None else (
        str(work_mode or "").strip().lower() == "remote"
        or location.lower().find("remote") >= 0
    )
    unclear = {"scope": "UNCLEAR", "countries": [], "region": None, "evidence": []}
    if not is_remote:
        return unclear

    lowered_location = location.lower()
    lowered_body = body.lower()

    # A region label in the location text is the strongest statement.
    for name, countries in regions.regions_in_text(location):
        # "EMEA" is a label; "Europe" is a label too. Keep the canonical name.
        if any(_phrase_in(word, lowered_location) for word in EXCLUSION_WORDS):
            return unclear
        return {
            "scope": "REGION",
            "countries": sorted(countries),
            "region": name,
            "evidence": [
                _evidence(
                    quote=location,
                    location="location_text",
                    source_url=source_url,
                    observed_at=observed_at,
                    confidence=0.9,
                )
            ],
        }

    if any(_phrase_in(phrase, lowered_location) for phrase in WORLDWIDE_PHRASES):
        if any(_phrase_in(word, lowered_location) for word in EXCLUSION_WORDS):
            return unclear
        phrase = next(p for p in WORLDWIDE_PHRASES if _phrase_in(p, lowered_location))
        return {
            "scope": "WORLDWIDE",
            "countries": [],
            "region": None,
            "evidence": [
                _evidence(
                    quote=phrase,
                    location="location_text",
                    source_url=source_url,
                    observed_at=observed_at,
                    confidence=0.9,
                )
            ],
        }

    # A single country named in the location text.
    from .job_index import country_code

    code = country_code(location)
    if code:
        return {
            "scope": "COUNTRY",
            "countries": [code],
            "region": None,
            "evidence": [
                _evidence(
                    quote=location,
                    location="location_text",
                    source_url=source_url,
                    observed_at=observed_at,
                    confidence=0.8,
                )
            ],
        }

    # The description may name the reach when the location field does not.
    for name, countries in regions.regions_in_text(body):
        return {
            "scope": "REGION",
            "countries": sorted(countries),
            "region": name,
            "evidence": [
                _evidence(
                    quote=name,
                    location="description",
                    source_url=source_url,
                    observed_at=observed_at,
                    confidence=0.6,
                )
            ],
        }
    for phrase in WORLDWIDE_PHRASES:
        if _phrase_in(phrase, lowered_body):
            return {
                "scope": "WORLDWIDE",
                "countries": [],
                "region": None,
                "evidence": [
                    _evidence(
                        quote=phrase,
                        location="description",
                        source_url=source_url,
                        observed_at=observed_at,
                        confidence=0.6,
                    )
                ],
            }

    return unclear


def covers_country(scope: str | None, countries: Any, country: str | None) -> bool | None:
    """Return whether a remote scope covers a country.

    ``True`` when the scope is worldwide or lists the country, ``False`` when a
    stated scope excludes it, and ``None`` when the scope cannot answer.
    """
    wanted = str(country or "").strip().upper()
    if not wanted:
        return None
    canonical = str(scope or "").strip().upper()
    codes = {str(code).strip().upper() for code in (countries or []) if str(code).strip()}
    if canonical == "WORLDWIDE":
        return True
    if canonical in {"REGION", "COUNTRY"}:
        if not codes:
            return None
        return wanted in codes
    return None
