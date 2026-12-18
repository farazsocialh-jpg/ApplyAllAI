"""Read sponsorship statements from a posting's own text.

Three outcomes, never four:

* ``PROVIDED`` - the posting states it will sponsor a work visa;
* ``NOT_PROVIDED`` - the posting states it will not, or demands an existing
  right to work;
* ``UNKNOWN`` - the posting says nothing decidable, or says both.

Every decision is backed by evidence: the exact phrase, whether it appeared in
the title or the description, the source URL, the observation time and a
confidence. Silence produces ``UNKNOWN`` and no evidence.

A UK sponsor register hit is handled by :mod:`sponsor_register`. It says the
employer holds a licence; it never says this vacancy sponsors, so it never sets
``PROVIDED``.
"""

from __future__ import annotations

import re
from datetime import datetime, timezone
from typing import Any, Mapping

#: Statements that the vacancy does not sponsor.
NEGATIVE_PATTERNS: tuple[str, ...] = (
    "no visa sponsorship",
    "no sponsorship",
    "not able to sponsor",
    "unable to sponsor",
    "cannot sponsor",
    "can not sponsor",
    "do not sponsor",
    "does not sponsor",
    "don't sponsor",
    "sponsorship is not available",
    "sponsorship is unavailable",
    "sponsorship not available",
    "will not sponsor",
    "no sponsorship provided",
    "without sponsorship",
    "not eligible for sponsorship",
)

#: Statements that the vacancy does sponsor.
POSITIVE_PATTERNS: tuple[str, ...] = (
    "visa sponsorship available",
    "sponsorship available",
    "we sponsor",
    "we can sponsor",
    "we will sponsor",
    "able to sponsor",
    "happy to sponsor",
    "willing to sponsor",
    "sponsorship provided",
    "sponsorship offered",
    "we offer sponsorship",
    "offers visa sponsorship",
    "certificate of sponsorship",
    "skilled worker sponsorship",
    "skilled worker visa",
    "tier 2 sponsorship",
    "work permit sponsorship",
    "relocation and sponsorship",
)

#: Statements that the candidate must already hold a right to work.
EXISTING_AUTH_PATTERNS: tuple[str, ...] = (
    "must have the right to work",
    "must already have the right to work",
    "must be authorised to work",
    "must be authorized to work",
    "existing right to work",
    "current right to work",
    "already have the right to work",
    "right to work in the uk is required",
    "unrestricted right to work",
    "must be eligible to work",
    "no visa support",
)


def _now_iso() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _normalise(text: str) -> str:
    """Lowercase, drop simple HTML tags and collapse whitespace."""
    without_tags = re.sub(r"(?s)<[^>]+>", " ", text or "")
    return re.sub(r"\s+", " ", without_tags).strip().lower()


def _find(patterns: tuple[str, ...], text: str) -> str | None:
    for phrase in patterns:
        if re.search(r"(?<![a-z])" + re.escape(phrase) + r"(?![a-z])", text):
            return phrase
    return None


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
        "method": "SOURCE",
        "quote": quote[:200],
        "location": location,
    }


def classify_sponsorship(
    *,
    title: str | None = None,
    description: str | None = None,
    source_url: str | None = None,
    observed_at: str | None = None,
) -> tuple[str, list[dict[str, Any]], bool]:
    """Return ``(state, evidence, requires_existing_authorisation)``.

    A posting that states both a positive and a negative sponsorship line gets
    ``UNKNOWN`` with both pieces of evidence, because the text contradicts
    itself and a guess would be wrong half the time.
    """
    title_text = _normalise(title or "")
    body_text = _normalise(description or "")

    evidence: list[dict[str, Any]] = []
    negative_quotes: list[tuple[str, str]] = []
    positive_quotes: list[tuple[str, str]] = []
    for text, location in ((title_text, "title"), (body_text, "description")):
        negative = _find(NEGATIVE_PATTERNS, text)
        if negative:
            negative_quotes.append((negative, location))
        positive = _find(POSITIVE_PATTERNS, text)
        if positive:
            positive_quotes.append((positive, location))

    requires_auth = False
    for text, location in ((title_text, "title"), (body_text, "description")):
        auth = _find(EXISTING_AUTH_PATTERNS, text)
        if auth:
            requires_auth = True
            evidence.append(
                _evidence(
                    quote=auth,
                    location=location,
                    source_url=source_url,
                    observed_at=observed_at,
                    confidence=0.9,
                )
            )
            break

    for quote, location in negative_quotes:
        evidence.append(
            _evidence(
                quote=quote,
                location=location,
                source_url=source_url,
                observed_at=observed_at,
                confidence=0.9,
            )
        )
    for quote, location in positive_quotes:
        evidence.append(
            _evidence(
                quote=quote,
                location=location,
                source_url=source_url,
                observed_at=observed_at,
                confidence=0.9,
            )
        )

    if negative_quotes and positive_quotes:
        return "UNKNOWN", evidence, requires_auth
    if negative_quotes:
        return "NOT_PROVIDED", evidence, requires_auth
    if positive_quotes:
        return "PROVIDED", evidence, requires_auth
    return "UNKNOWN", evidence, requires_auth


def sponsorship_for_job(job: Mapping[str, Any]) -> dict[str, Any]:
    """Return the sponsorship contract fields for one catalog row.

    A stored ``sponsorship`` value wins when it is decided; otherwise the
    posting text is read. A missing description leaves ``UNKNOWN``.
    """
    stored = str(job.get("sponsorship") or "").strip().upper()
    stored_evidence = list(job.get("sponsorship_evidence") or [])
    if stored in {"PROVIDED", "NOT_PROVIDED"}:
        if stored_evidence:
            return {"sponsorship": stored, "sponsorship_evidence": stored_evidence}
        # A decision with no evidence is not a decision this service trusts.
        return {"sponsorship": "UNKNOWN", "sponsorship_evidence": []}
    state, evidence, requires_auth = classify_sponsorship(
        title=str(job.get("title") or ""),
        description=str(job.get("description") or ""),
        source_url=str(job.get("job_url") or job.get("apply_url") or "").strip() or None,
        observed_at=str(job.get("last_verified_at") or "").strip() or None,
    )
    return {
        "sponsorship": state,
        "sponsorship_evidence": evidence,
        "requires_existing_work_authorisation": requires_auth,
    }
