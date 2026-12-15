"""Zero-key global remote/tech job feeds.

All APIs are public, no-auth JSON.  Their field names differ, so every
connector maps explicitly into :class:`NormalizedJob` instead of relying on an
LLM to guess a shape.

Descriptions go through
:func:`backend.app.services.html_text.html_to_markdown` so section headings,
paragraph breaks and bullets survive ingestion, and every posting gets clean
skill/remote/country tags.
"""

from __future__ import annotations

import logging
from datetime import datetime, timezone
from typing import Any, Callable, Mapping
from urllib.parse import quote

from ..html_text import html_to_markdown
try:
    from ..connector_registry import get_connector_registry
except Exception:  # pragma: no cover
    def get_connector_registry():  # type: ignore[misc]
        return None
from ..job_index import (
    NormalizedJob,
    country_code,
    extract_skills,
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
    "remoteok": "public_remoteok",
    "weworkremotely": "public_weworkremotely",
    "hn_whoishiring": "public_hn_whoishiring",
}

#: Public feed page caps (the providers accept these values).
MAX_PAGE_SIZE = 100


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
    description = html_to_markdown(
        row.get("description") or row.get("jobDescription") or row.get("excerpt")
    )
    employment_raw = row.get("job_type") or row.get("jobType") or row.get("employmentType") or row.get("type")
    remote_flag = row.get("remote") if isinstance(row.get("remote"), bool) else None
    if remote_flag is None and isinstance(row.get("is_remote"), bool):
        remote_flag = row.get("is_remote")
    tags = row.get("tags") or row.get("skills") or row.get("categories")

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
        country=country_code(row.get("country"), location),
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
        skills=extract_skills(tags, title, description),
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


def fetch_arbeitnow(
    *, get_json: Getter | None = None, limit: int = 100, page: int = 1
) -> list[NormalizedJob]:
    """Arbeitnow paginates with ``?page=N`` (an empty page ends the run)."""
    getter = get_json or _default_get_json
    url = "https://www.arbeitnow.com/api/job-board-api"
    url += f"?page={int(page) if page else 1}"
    payload = getter(url)
    rows = payload.get("data", []) if isinstance(payload, Mapping) else []
    return [job for row in rows[:limit] if isinstance(row, Mapping) and (job := _normalize("arbeitnow", row))]


def fetch_himalayas(
    query: str = "",
    *,
    get_json: Getter | None = None,
    limit: int = 30,
    offset: int = 0,
) -> list[NormalizedJob]:
    getter = get_json or _default_get_json
    capped = max(1, min(limit, MAX_PAGE_SIZE))
    if query:
        url = f"https://himalayas.app/jobs/api/search?q={quote(query)}&limit={capped}"
    else:
        url = f"https://himalayas.app/jobs/api?limit={capped}&offset={max(0, int(offset))}"
    payload = getter(url)
    rows = payload.get("jobs", payload.get("data", [])) if isinstance(payload, Mapping) else []
    return [job for row in rows if isinstance(row, Mapping) and (job := _normalize("himalayas", row))]


def fetch_remotive(query: str = "", *, get_json: Getter | None = None, limit: int = 30) -> list[NormalizedJob]:
    getter = get_json or _default_get_json
    url = f"https://remotive.com/api/remote-jobs?search={quote(query or '')}&limit={max(1, min(limit, MAX_PAGE_SIZE))}"
    payload = getter(url)
    rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
    return [job for row in rows if isinstance(row, Mapping) and (job := _normalize("remotive", row))]


def fetch_jobicy(*, get_json: Getter | None = None, limit: int = 40) -> list[NormalizedJob]:
    getter = get_json or _default_get_json
    payload = getter(f"https://jobicy.com/api/v2/remote-jobs?count={max(1, min(limit, 50))}")
    rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
    return [job for row in rows if isinstance(row, Mapping) and (job := _normalize("jobicy", row))]


def fetch_remoteok(*, get_json: Getter | None = None, limit: int = 100) -> list[NormalizedJob]:
    """RemoteOK's public API returns a JSON array whose first row is a notice."""
    getter = get_json or _default_get_json
    payload = getter("https://remoteok.com/api")
    rows = payload if isinstance(payload, list) else payload.get("jobs", []) if isinstance(payload, Mapping) else []
    jobs: list[NormalizedJob] = []
    for row in rows:
        if not isinstance(row, Mapping):
            continue
        # The legal/notice object has no position.
        if not (row.get("position") or row.get("title")):
            continue
        job = _normalize("remoteok", row)
        if job is not None:
            jobs.append(job)
        if len(jobs) >= limit:
            break
    return jobs


def _hn_first_line(text: str) -> tuple[str, str, str]:
    """Parse the conventional ``Company | Role | Location`` HN comment header."""
    import re

    plain = html_to_markdown(text)
    first = next((line for line in plain.splitlines() if line.strip()), "")
    first = re.sub(r"^[•\-\s]+", "", first)
    parts = [part.strip(" .:") for part in re.split(r"\s*[|–—]\s*", first)]
    parts = [part for part in parts if part]
    company = parts[0] if parts else ""
    role = parts[1] if len(parts) > 1 else ""
    location = parts[2] if len(parts) > 2 else ""
    return company[:200], role[:300], location[:200]


def fetch_hn_whoishiring(
    *,
    get_json: Getter | None = None,
    limit: int = 100,
    pages: int = 2,
) -> list[NormalizedJob]:
    """Latest "Ask HN: Who is hiring?" thread comments (no API key)."""
    getter = get_json or _default_get_json
    story_payload = getter(
        "https://hn.algolia.com/api/v1/search?query=Ask%20HN%3A%20Who%20is%20hiring%3F"
        "&tags=story&hitsPerPage=10"
    )
    hits = story_payload.get("hits", []) if isinstance(story_payload, Mapping) else []
    story = next(
        (
            hit
            for hit in hits
            if isinstance(hit, Mapping)
            and "who is hiring" in str(hit.get("title") or "").lower()
            and hit.get("objectID")
        ),
        None,
    )
    if story is None:
        return []

    jobs: list[NormalizedJob] = []
    for page in range(max(1, pages)):
        payload = getter(
            f"https://hn.algolia.com/api/v1/search?tags=comment,story_{story['objectID']}"
            f"&hitsPerPage=100&page={page}"
        )
        comments = payload.get("hits", []) if isinstance(payload, Mapping) else []
        if not comments:
            break
        for comment in comments:
            if not isinstance(comment, Mapping):
                continue
            text = str(comment.get("comment_text") or "")
            company, role, location = _hn_first_line(text)
            if not company or not role:
                continue
            job = _normalize(
                "hn_whoishiring",
                {
                    "id": str(comment.get("objectID") or ""),
                    "title": role,
                    "company": company,
                    "url": f"https://news.ycombinator.com/item?id={comment.get('objectID')}",
                    "location": location,
                    "description": text,
                    "created_at": comment.get("created_at"),
                    "tags": [],
                },
            )
            if job is not None:
                jobs.append(job)
            if len(jobs) >= limit:
                return jobs
    return jobs


def fetch_weworkremotely(
    *,
    get_text: Any = None,
    get_json: Any = None,
    limit: int = 50,
) -> list[NormalizedJob]:
    """WeWorkRemotely public RSS feed (no auth)."""
    getter = get_text
    if getter is None:
        def getter(url: str) -> str:
            import httpx  # lazy

            response = httpx.get(
                url,
                timeout=20.0,
                follow_redirects=True,
                headers={"Accept": "application/rss+xml, application/xml, text/xml", "User-Agent": "applyallai-feeds/1.0"},
            )
            response.raise_for_status()
            return response.text
    if get_json is not None and get_text is None:
        # Allow tests that pass a JSON-style getter returning text.
        def _json_getter(url: str) -> str:
            value = get_json(url)
            return value if isinstance(value, str) else str(value)

        getter = _json_getter

    import xml.etree.ElementTree as ET

    payload = getter("https://weworkremotely.com/remote-jobs.rss")
    try:
        root = ET.fromstring(payload)
    except ET.ParseError:
        return []
    jobs: list[NormalizedJob] = []
    for item in root.iter("item"):
        title_raw = (item.findtext("title") or "").strip()
        link = (item.findtext("link") or "").strip()
        description = item.findtext("description") or ""
        pub_date = item.findtext("pubDate") or ""
        company = ""
        role = title_raw
        if ":" in title_raw:
            company, role = title_raw.split(":", 1)
        row = {
            "title": role.strip(),
            "company_name": company.strip() or "Unspecified employer",
            "url": link,
            "description": description,
            "pubDate": pub_date,
        }
        job = _normalize("weworkremotely", row)
        if job is not None:
            jobs.append(job)
        if len(jobs) >= max(1, int(limit)):
            break
    return jobs


def fetch_public_feeds(
    query: str = "",
    *,
    get_json: Getter | None = None,
    limit_per_feed: int = 40,
    registry: Any = None,
) -> tuple[list[NormalizedJob], list[str]]:
    """Fetch every zero-key feed, isolating per-provider failures."""
    if registry is None:
        try:
            registry = get_connector_registry()
        except Exception:  # noqa: BLE001
            registry = None
    jobs: list[NormalizedJob] = []
    sources: list[str] = []
    connectors = (
        ("arbeitnow", lambda: fetch_arbeitnow(get_json=get_json, limit=limit_per_feed)),
        ("himalayas", lambda: fetch_himalayas(query, get_json=get_json, limit=limit_per_feed)),
        ("remotive", lambda: fetch_remotive(query, get_json=get_json, limit=limit_per_feed)),
        ("jobicy", lambda: fetch_jobicy(get_json=get_json, limit=limit_per_feed)),
        ("remoteok", lambda: fetch_remoteok(get_json=get_json, limit=limit_per_feed)),
        ("weworkremotely", lambda: fetch_weworkremotely(limit=limit_per_feed)),
    )
    for name, connector in connectors:
        entry = registry.get(name) if registry is not None and hasattr(registry, "get") else None
        if entry is not None and getattr(entry, "enabled", True) is False:
            continue
        try:
            found = connector()
        except Exception as exc:  # noqa: BLE001 - one feed down must not stop the rest
            logger.debug("public_feed_failed feed=%s error=%s", name, type(exc).__name__)
            if registry is not None and hasattr(registry, "record_failure"):
                try:
                    registry.record_failure(name)
                except Exception:  # noqa: BLE001
                    pass
            continue
        jobs.extend(found)
        if found:
            sources.append(FEED_SOURCES[name])
        if registry is not None and hasattr(registry, "record_success"):
            try:
                registry.record_success(name)
            except Exception:  # noqa: BLE001
                pass
    return jobs, sources
