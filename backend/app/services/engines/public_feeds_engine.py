"""Zero-key global remote/tech job feeds.

All four APIs are public, no-auth JSON.  Their field names differ, so every
connector maps explicitly into :class:`NormalizedJob` instead of relying on an
LLM to guess a shape.
"""

from __future__ import annotations

import logging
from datetime import datetime, timezone
from typing import Any, Callable, Mapping
from urllib.parse import quote

from ..job_index import (
    NormalizedJob,
    normalize_employment_type,
    normalize_work_mode,
    parse_salary_range,
    strip_html,
)

logger = logging.getLogger(__name__)

Getter = Callable[[str], Any]

FEED_SOURCES = {
    "arbeitnow": "public_arbeitnow",
    "himalayas": "public_himalayas",
    "remotive": "public_remotive",
    "jobicy": "public_jobicy",
}


def _default_get_json(url: str) -> Any:
    import httpx  # lazy

    response = httpx.get(
        url,
        timeout=20.0,
        follow_redirects=True,
        headers={"Accept": "application/json", "User-Agent": "applyallai-feeds/1.0"},
    )
    response.raise_for_status()
    return response.json()


def _date(value: Any) -> datetime | None:
    if value in (None, ""):
        return None
    if isinstance(value, (int, float)):
        try:
            return datetime.fromtimestamp(float(value), tz=timezone.utc)
        except (OverflowError, OSError, ValueError):
            return None
    text = str(value).strip().replace("Z", "+00:00")
    try:
        parsed = datetime.fromisoformat(text)
    except ValueError:
        return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc)


def _remote_text(value: Any) -> str:
    if isinstance(value, list):
        return ", ".join(str(item) for item in value if item)
    return str(value or "")


def _company_name(row: Mapping[str, Any]) -> str:
    return strip_html(
        row.get("company_name")
        or row.get("companyName")
        or row.get("company")
        or row.get("company_title")
        or ""
    )[:200]


def _normalize(source: str, row: Mapping[str, Any]) -> NormalizedJob | None:
    title = strip_html(row.get("title") or row.get("jobTitle") or row.get("position") or "")[:300]
    url = str(row.get("url") or row.get("applicationLink") or row.get("jobUrl") or "").strip()
    company = _company_name(row)
    if not title or not url:
        return None

    location = _remote_text(
        row.get("location")
        or row.get("candidate_required_location")
        or row.get("jobGeo")
        or row.get("locationRestrictions")
        or row.get("remote_location")
    )
    description = strip_html(row.get("description") or row.get("jobDescription") or row.get("excerpt"))
    employment_raw = row.get("job_type") or row.get("jobType") or row.get("employmentType") or row.get("type")
    remote_flag = row.get("remote") if isinstance(row.get("remote"), bool) else None
    if remote_flag is None and isinstance(row.get("is_remote"), bool):
        remote_flag = row.get("is_remote")

    salary_min, salary_max, currency = parse_salary_range(
        row.get("salary_min") or row.get("annualSalaryMin") or row.get("minSalary"),
        row.get("salary_max") or row.get("annualSalaryMax") or row.get("maxSalary"),
        row.get("salary_currency") or row.get("salaryCurrency"),
        text=row.get("salary") or row.get("salaryRange"),
    )

    return NormalizedJob(
        source=FEED_SOURCES[source],
        source_job_id=str(
            row.get("slug") or row.get("id") or row.get("jobId") or row.get("guid") or ""
        ).strip()
        or None,
        title=title,
        company=company or "Unspecified employer",
        location_text=location or None,
        country=(str(row.get("country") or "").strip().upper()[:2] or None),
        work_mode=normalize_work_mode(
            "remote" if remote_flag else employment_raw,
            location=location,
            title=title,
            description=description,
        ),
        employment_type=normalize_employment_type(employment_raw, description=description),
        eligible_countries=[str(item) for item in row.get("eligible_countries", [])]
        if isinstance(row.get("eligible_countries"), list)
        else [],
        salary_min=salary_min,
        salary_max=salary_max,
        salary_currency=currency,
        description=description or None,
        posted_at=_date(
            row.get("publication_date")
            or row.get("pubDate")
            or row.get("created_at")
            or row.get("date")
            or row.get("posted_at")
        ),
        expires_at=_date(row.get("expiry_date") or row.get("validThrough")),
        job_url=url,
        raw=dict(row),
    )


def fetch_arbeitnow(*, get_json: Getter | None = None, limit: int = 100) -> list[NormalizedJob]:
    getter = get_json or _default_get_json
    payload = getter("https://www.arbeitnow.com/api/job-board-api")
    rows = payload.get("data", []) if isinstance(payload, Mapping) else []
    return [job for row in rows[:limit] if isinstance(row, Mapping) and (job := _normalize("arbeitnow", row))]


def fetch_himalayas(query: str, *, get_json: Getter | None = None, limit: int = 30) -> list[NormalizedJob]:
    getter = get_json or _default_get_json
    url = f"https://himalayas.app/jobs/api/search?q={quote(query or '')}&limit={max(1, min(limit, 100))}"
    payload = getter(url)
    rows = payload.get("jobs", payload.get("data", [])) if isinstance(payload, Mapping) else []
    return [job for row in rows if isinstance(row, Mapping) and (job := _normalize("himalayas", row))]


def fetch_remotive(query: str, *, get_json: Getter | None = None, limit: int = 30) -> list[NormalizedJob]:
    getter = get_json or _default_get_json
    url = f"https://remotive.com/api/remote-jobs?search={quote(query or '')}&limit={max(1, min(limit, 100))}"
    payload = getter(url)
    rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
    return [job for row in rows if isinstance(row, Mapping) and (job := _normalize("remotive", row))]


def fetch_jobicy(*, get_json: Getter | None = None, limit: int = 40) -> list[NormalizedJob]:
    getter = get_json or _default_get_json
    payload = getter(f"https://jobicy.com/api/jobs?count={max(1, min(limit, 100))}")
    rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
    return [job for row in rows if isinstance(row, Mapping) and (job := _normalize("jobicy", row))]


def fetch_public_feeds(
    query: str = "",
    *,
    get_json: Getter | None = None,
    limit_per_feed: int = 40,
) -> tuple[list[NormalizedJob], list[str]]:
    """Fetch every zero-key feed, isolating per-provider failures."""
    jobs: list[NormalizedJob] = []
    sources: list[str] = []
    connectors = (
        ("arbeitnow", lambda: fetch_arbeitnow(get_json=get_json, limit=limit_per_feed)),
        ("himalayas", lambda: fetch_himalayas(query, get_json=get_json, limit=limit_per_feed)),
        ("remotive", lambda: fetch_remotive(query, get_json=get_json, limit=limit_per_feed)),
        ("jobicy", lambda: fetch_jobicy(get_json=get_json, limit=limit_per_feed)),
    )
    for name, connector in connectors:
        try:
            found = connector()
        except Exception as exc:  # noqa: BLE001 - one feed down must not stop the rest
            logger.debug("public_feed_failed feed=%s error=%s", name, type(exc).__name__)
            continue
        jobs.extend(found)
        if found:
            sources.append(FEED_SOURCES[name])
    return jobs, sources
