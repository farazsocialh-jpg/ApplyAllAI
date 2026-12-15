"""Disabled paid job-API gap filler (JSearch / SerpAPI Google Jobs).

Commercial compliance (Phase 6): the product uses zero paid third-party job
APIs. The paid provider gate is permanently closed, so no API key, network
call or metered spend can occur even if legacy environment keys exist. Free
zero-key sources and the Hugging Face catalog remain the discovery engines.
"""

from __future__ import annotations

import logging
import os
from datetime import datetime, timezone
from decimal import Decimal
from typing import Any, Callable, Mapping
from urllib.parse import quote

from .common import PRO_SEARCH_TTL, get_search_cache, http_get_json, stable_key
from ..html_text import html_to_markdown
from ..job_index import (
    NormalizedJob,
    normalize_employment_type,
    normalize_work_mode,
    parse_salary_range,
    strip_html,
)

logger = logging.getLogger(__name__)

Getter = Callable[[str, Mapping[str, str]], Any]


def _default_get_json(url: str, headers: Mapping[str, str]) -> Any:
    return http_get_json(url, headers=headers, timeout=30.0)


#: Commercial gate: paid third-party job APIs are disabled by policy.
PAID_JOB_APIS_ENABLED = False


def configured_provider() -> str | None:
    """Return the active paid provider; always ``None`` while disabled."""
    if not PAID_JOB_APIS_ENABLED:
        return None
    if os.environ.get("JSEARCH_API_KEY", "").strip():
        return "jsearch"
    if os.environ.get("SERPAPI_KEY", "").strip():
        return "serpapi"
    return None


def pro_allowed(tier: str, budget: Any | None = None) -> bool:
    """Paid gate is closed for zero-paid-API compliance."""
    if not PAID_JOB_APIS_ENABLED:
        return False
    if str(tier).lower() != "pro":
        return False
    if configured_provider() is None:
        return False
    if budget is not None:
        try:
            status = budget.circuit_status()
        except Exception:  # noqa: BLE001 - a broken breaker must fail closed
            return False
        if not status.get("metered_actions_allowed", False):
            return False
    return True


def _date(value: Any) -> datetime | None:
    if value in (None, ""):
        return None
    text = str(value).strip().replace("Z", "+00:00")
    try:
        parsed = datetime.fromisoformat(text)
    except ValueError:
        return None
    return parsed.replace(tzinfo=timezone.utc) if parsed.tzinfo is None else parsed.astimezone(timezone.utc)


def _normalize(source: str, row: Mapping[str, Any]) -> NormalizedJob | None:
    if source == "api_jsearch":
        title = strip_html(row.get("job_title"))[:300]
        company = strip_html(row.get("employer_name"))[:200] or "Unspecified employer"
        location = ", ".join(
            part
            for part in (
                str(row.get("job_city") or "").strip(),
                str(row.get("job_state") or "").strip(),
                str(row.get("job_country") or "").strip(),
            )
            if part
        )
        description = html_to_markdown(row.get("job_description"))
        url = str(row.get("job_apply_link") or row.get("job_google_link") or "").strip()
        employment_raw = row.get("job_employment_type")
        remote = row.get("job_is_remote")
        posted_at = _date(row.get("job_posted_at_datetime_utc") or row.get("job_posted_at_timestamp"))
        salary_min, salary_max, currency = parse_salary_range(
            row.get("job_min_salary"), row.get("job_max_salary"), row.get("job_salary_currency")
        )
        source_job_id = row.get("job_id")
        country = str(row.get("job_country") or "").strip().upper()[:2] or None
        raw = dict(row)
    else:  # api_serpapi
        title = strip_html(row.get("title"))[:300]
        company = strip_html(row.get("company_name"))[:200] or "Unspecified employer"
        location = str(row.get("location") or "").strip()
        description = html_to_markdown(row.get("description"))
        options = row.get("apply_options") if isinstance(row.get("apply_options"), list) else []
        url = ""
        if options and isinstance(options[0], Mapping):
            url = str(options[0].get("link") or "").strip()
        url = url or str(row.get("share_link") or "").strip()
        detected = row.get("detected_extensions") if isinstance(row.get("detected_extensions"), Mapping) else {}
        remote = detected.get("work_from_home")
        employment_raw = detected.get("schedule_type")
        salary_min, salary_max, currency = parse_salary_range(
            None, None, None, text=detected.get("salary")
        )
        posted_at = _date(row.get("posted_at"))
        source_job_id = row.get("job_id")
        country = None
        raw = dict(row)

    if not title or not url:
        return None
    return NormalizedJob(
        source=source,
        source_job_id=str(source_job_id).strip() or None if source_job_id else None,
        title=title,
        company=company,
        location_text=location or None,
        country=country,
        work_mode=normalize_work_mode(
            "remote" if remote is True else None,
            location=location,
            title=title,
            description=description,
        ),
        employment_type=normalize_employment_type(employment_raw, description=description),
        salary_min=salary_min,
        salary_max=salary_max,
        salary_currency=currency,
        description=description or None,
        posted_at=posted_at,
        job_url=url,
        raw=raw,
    )


def _jsearch(
    query: str,
    location: str,
    country: str,
    limit: int,
    get_json: Getter,
) -> tuple[list[NormalizedJob], str]:
    api_key = os.environ.get("JSEARCH_API_KEY", "").strip()
    search = query + (f" in {location}" if location else "")
    url = (
        "https://jsearch.p.rapidapi.com/search?"
        f"query={quote(search)}&page=1&num_pages=1&date_posted=all"
        + (f"&country={quote(country)}" if country else "")
    )
    payload = get_json(
        url,
        {
            "X-RapidAPI-Key": api_key,
            "X-RapidAPI-Host": "jsearch.p.rapidapi.com",
        },
    )
    rows = payload.get("data", []) if isinstance(payload, Mapping) else []
    jobs = [job for row in rows[:limit] if isinstance(row, Mapping) and (job := _normalize("api_jsearch", row))]
    return jobs, "api_jsearch"


def _serpapi(
    query: str,
    location: str,
    country: str,
    limit: int,
    get_json: Getter,
) -> tuple[list[NormalizedJob], str]:
    api_key = os.environ.get("SERPAPI_KEY", "").strip()
    url = (
        "https://serpapi.com/search.json?engine=google_jobs"
        f"&q={quote(query)}&api_key={quote(api_key)}"
        + (f"&location={quote(location)}" if location else "")
        + (f"&gl={quote(country.lower())}" if country else "")
    )
    payload = get_json(url, {"Accept": "application/json"})
    rows = payload.get("jobs_results", []) if isinstance(payload, Mapping) else []
    jobs = [job for row in rows[:limit] if isinstance(row, Mapping) and (job := _normalize("api_serpapi", row))]
    return jobs, "api_serpapi"


def search_pro(
    query: str,
    *,
    location: str = "",
    country: str = "",
    limit: int = 25,
    tier: str = "free",
    budget: Any | None = None,
    cache: Any | None = None,
    get_json: Getter | None = None,
) -> tuple[list[NormalizedJob], str]:
    """Return ``(jobs, source)``; always ``([], "")`` when paid APIs are off."""
    if not PAID_JOB_APIS_ENABLED or not pro_allowed(tier, budget):
        return [], ""
    provider = configured_provider()
    if provider is None:
        return [], ""
    cache = cache if cache is not None else get_search_cache()
    cache_key = stable_key("pro", provider, query, location, country, limit)
    cached = cache.get(cache_key)
    if isinstance(cached, Mapping) and isinstance(cached.get("jobs"), list):
        return [NormalizedJob(**item) for item in cached["jobs"]], str(cached.get("source") or "")

    getter = get_json or _default_get_json
    try:
        if provider == "jsearch":
            jobs, source = _jsearch(query, location, country, limit, getter)
        else:
            jobs, source = _serpapi(query, location, country, limit, getter)
    except Exception as exc:  # noqa: BLE001 - paid API outage must not break search
        logger.warning("pro_api_failed provider=%s error=%s", provider, type(exc).__name__)
        return [], ""

    cache.set(
        cache_key,
        {"jobs": [job.model_dump(mode="json") for job in jobs], "source": source},
        ttl=PRO_SEARCH_TTL,
    )
    return jobs, source
