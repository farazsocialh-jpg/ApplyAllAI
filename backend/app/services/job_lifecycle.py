"""Job lifecycle helpers (Phase 2).

Classifies a newly collected job against a previously stored one and decides
whether it is new, updated, reposted, expired or removed.  Pure functions;
no storage dependency.
"""

from __future__ import annotations

from datetime import datetime, timezone
from typing import Any


class JobStatus(str):
    NEW = "new"
    ACTIVE = "active"
    UPDATED = "updated"
    REPOSTED = "reposted"
    EXPIRED = "expired"
    REMOVED = "removed"
    UNAVAILABLE_LINK = "unavailable_link"


def _parse(dt: Any) -> datetime | None:
    if dt is None:
        return None
    if isinstance(dt, datetime):
        return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)
    try:
        v = datetime.fromisoformat(str(dt).replace("Z", "+00:00"))
        return v if v.tzinfo else v.replace(tzinfo=timezone.utc)
    except (ValueError, TypeError):
        return None


def classify_transition(
    *,
    previous: dict[str, Any] | None,
    current: dict[str, Any],
    now: datetime | None = None,
) -> str:
    """Return a JobStatus string for the current observation."""
    now = now or datetime.now(timezone.utc)
    if previous is None:
        return JobStatus.NEW

    # Expired?
    expires = _parse(current.get("expires_at") or current.get("closing_at"))
    if expires is not None and expires < now:
        return JobStatus.EXPIRED

    prev_expires = _parse(previous.get("expires_at") or previous.get("closing_at"))
    # Reposted: same fingerprint identity but a newer posting date / reopened.
    prev_posted = _parse(previous.get("posted_at"))
    curr_posted = _parse(current.get("posted_at"))
    if prev_posted and curr_posted and curr_posted > prev_posted and previous.get("fingerprint") == current.get("fingerprint"):
        return JobStatus.REPOSTED

    # Updated description/location.
    if (previous.get("description") or "") != (current.get("description") or ""):
        return JobStatus.UPDATED
    if (previous.get("location_text") or "") != (current.get("location_text") or ""):
        return JobStatus.UPDATED
    if (previous.get("title") or "") != (current.get("title") or ""):
        return JobStatus.UPDATED

    # Unavailable link.
    if not current.get("job_url"):
        return JobStatus.UNAVAILABLE_LINK

    return JobStatus.ACTIVE


def mark_removed(previous_ids: set[str], current_ids: set[str]) -> set[str]:
    """IDs present before but absent now are removed."""
    return previous_ids - current_ids


__all__ = ["JobStatus", "classify_transition", "mark_removed"]
