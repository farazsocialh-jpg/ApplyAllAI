"""Direct public ATS connectors.

Greenhouse, Lever, Ashby, Workable, SmartRecruiters and Recruitee all expose
public, no-auth JSON endpoints.  They are the most reliable source in the stack:
no scraping, no login, no rate-limit minefield.

Boards are fetched concurrently with a bounded thread pool.  A failing board is
skipped (and logged by type only) so one stale slug never breaks a sync.
"""

from __future__ import annotations

import logging
import re
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timezone
from typing import Any, Callable, Iterable, Mapping, Sequence
from urllib.parse import quote

from ..html_text import html_to_markdown
try:
    from ..connector_registry import get_connector_registry
except Exception:  # pragma: no cover - optional dependency
    def get_connector_registry():  # type: ignore[misc]
        return None
from ..job_index import (
    NormalizedJob,
    normalize_employment_type,
    normalize_work_mode,
    parse_salary_range,
    strip_html,
)

logger = logging.getLogger(__name__)

Getter = Callable[[str], Any]

ATS_ENDPOINTS: dict[str, str] = {
    "greenhouse": "https://boards-api.greenhouse.io/v1/boards/{slug}/jobs?content=true",
    "lever": "https://api.lever.co/v0/postings/{slug}?mode=json",
    "ashby": "https://api.ashbyhq.com/posting-api/job-board/{slug}?includeCompensation=true",
    "workable": "https://apply.workable.com/api/v1/widget/accounts/{slug}?locale=en",
    "smartrecruiters": "https://api.smartrecruiters.com/v1/companies/{slug}/postings?limit=100",
    "recruitee": "https://{slug}.recruitee.com/api/offers/",
}

ATS_SOURCE = {provider: f"ats_{provider}" for provider in ATS_ENDPOINTS}

#: Starter seed list of high-volume tech, remote-first and enterprise employers.
#: Slugs are validated at runtime; unknown/stale ones are skipped silently.
SEED_COMPANIES: tuple[tuple[str, str], ...] = (
    ("greenhouse", "stripe"),
    ("greenhouse", "airbnb"),
    ("greenhouse", "anthropic"),
    ("greenhouse", "datadog"),
    ("greenhouse", "discord"),
    ("greenhouse", "dropbox"),
    ("greenhouse", "figma"),
    ("greenhouse", "gitlab"),
    ("greenhouse", "notion"),
    ("greenhouse", "reddit"),
    ("greenhouse", "robinhood"),
    ("greenhouse", "shopify"),
    ("greenhouse", "twilio"),
    ("greenhouse", "coinbase"),
    ("greenhouse", "doordash"),
    ("greenhouse", "instacart"),
    ("greenhouse", "lyft"),
    ("greenhouse", "pinterest"),
    ("greenhouse", "brex"),
    ("greenhouse", "ramp"),
    ("greenhouse", "retool"),
    ("greenhouse", "gusto"),
    ("greenhouse", "asana"),
    ("greenhouse", "samsara"),
    ("greenhouse", "openai"),
    ("greenhouse", "flexport"),
    ("greenhouse", "affirm"),
    ("greenhouse", "chime"),
    ("greenhouse", "sofi"),
    ("greenhouse", "databricks"),
    ("greenhouse", "snowflake"),
    ("greenhouse", "mongodb"),
    ("greenhouse", "elastic"),
    ("greenhouse", "cloudflare"),
    ("greenhouse", "benchling"),
    ("greenhouse", "duolingo"),
    ("greenhouse", "grammarly"),
    ("greenhouse", "canva"),
    ("greenhouse", "atlassian"),
    ("greenhouse", "hubspot"),
    ("lever", "netflix"),
    ("lever", "plaid"),
    ("lever", "mistral"),
    ("lever", "attentive"),
    ("lever", "kraken"),
    ("lever", "spotify"),
    ("lever", "palantir"),
    ("lever", "toptal"),
    ("lever", "gopuff"),
    ("lever", "thumbtack"),
    ("ashby", "linear"),
    ("ashby", "vanta"),
    ("ashby", "clerk"),
    ("ashby", "hex"),
    ("ashby", "posthog"),
    ("ashby", "render"),
    ("ashby", "resend"),
    ("ashby", "supabase"),
    ("ashby", "zapier"),
    ("workable", "toggl"),
    ("workable", "hotjar"),
    ("workable", "typeform"),
    ("smartrecruiters", "Visa"),
    ("smartrecruiters", "McDonalds"),
    ("smartrecruiters", "Ubisoft"),
    ("recruitee", "youngcapital"),
    ("recruitee", "wearebrain"),
)


def _default_get_json(url: str) -> Any:
    import httpx  # lazy: importable without network dependencies

    response = httpx.get(
        url,
        timeout=15.0,
        follow_redirects=True,
        headers={"Accept": "application/json", "User-Agent": "applyallai-ats/1.0"},
    )
    response.raise_for_status()
    return response.json()


def _timestamp(value: Any) -> datetime | None:
    if value in (None, ""):
        return None
    if isinstance(value, (int, float)):
        seconds = value / 1000.0 if value > 10_000_000_000 else value
        try:
            return datetime.fromtimestamp(seconds, tz=timezone.utc)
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


def _location(value: Any) -> str:
    if isinstance(value, Mapping):
        parts = [
            value.get("name"),
            value.get("city"),
            value.get("region"),
            value.get("country"),
        ]
        return ", ".join(str(part).strip() for part in parts if part) or ""
    return str(value or "").strip()


def _country_code(value: Any) -> str | None:
    text = _location(value) if isinstance(value, Mapping) else str(value or "")
    match = re.search(r"\b([A-Z]{2})\b", text)
    return match.group(1) if match else None


def _job(
    *,
    provider: str,
    slug: str,
    title: Any,
    company: Any,
    url: Any,
    location: Any,
    description: Any,
    posted_at: Any,
    employment_type: Any = None,
    remote: Any = None,
    salary: tuple[Any, Any, Any] = (None, None, None),
    source_job_id: Any = None,
    raw: Mapping[str, Any] | None = None,
) -> NormalizedJob | None:
    title_text = strip_html(title)[:300]
    url_text = str(url or "").strip()
    if not title_text or not url_text:
        return None
    location_text = _location(location)
    description_text = html_to_markdown(description)
    min_salary, max_salary, currency = parse_salary_range(
        salary[0], salary[1], salary[2], text=salary[0] if isinstance(salary[0], str) else None
    )
    return NormalizedJob(
        source=ATS_SOURCE[provider],
        source_job_id=str(source_job_id).strip() if source_job_id is not None else None,
        title=title_text,
        company=strip_html(company)[:200] or slug.replace("-", " ").title(),
        location_text=location_text or None,
        country=_country_code(location),
        work_mode=normalize_work_mode(
            "remote" if remote is True else None,
            location=location_text,
            title=title_text,
            description=description_text,
        ),
        employment_type=normalize_employment_type(employment_type, description=description_text),
        salary_min=min_salary,
        salary_max=max_salary,
        salary_currency=currency,
        description=description_text or None,
        posted_at=_timestamp(posted_at),
        job_url=url_text,
        raw=dict(raw or {}),
    )


def _normalize_payload(provider: str, slug: str, payload: Any) -> list[NormalizedJob]:
    rows: Sequence[Any]
    company_name: Any = None
    if provider == "greenhouse":
        rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
        company_name = payload.get("company") if isinstance(payload, Mapping) else None
    elif provider in {"lever", "ashby", "recruitee"}:
        if provider == "ashby":
            rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
        elif provider == "recruitee":
            rows = payload.get("offers", []) if isinstance(payload, Mapping) else []
        else:
            rows = payload if isinstance(payload, list) else []
    elif provider == "workable":
        rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
        company_name = payload.get("name") if isinstance(payload, Mapping) else None
    else:  # smartrecruiters
        rows = payload.get("content", []) if isinstance(payload, Mapping) else []

    jobs: list[NormalizedJob] = []
    for row in rows:
        if not isinstance(row, Mapping):
            continue
        if provider == "greenhouse":
            pay = row.get("pay_input_ranges") or []
            pay_row = pay[0] if isinstance(pay, list) and pay else {}
            job = _job(
                provider=provider,
                slug=slug,
                title=row.get("title"),
                company=company_name,
                url=row.get("absolute_url") or f"https://boards.greenhouse.io/{slug}/jobs/{row.get('id', '')}",
                location=row.get("location"),
                description=row.get("content"),
                posted_at=row.get("updated_at") or row.get("first_published"),
                salary=(
                    pay_row.get("min_cents") / 100 if isinstance(pay_row.get("min_cents"), (int, float)) else None,
                    pay_row.get("max_cents") / 100 if isinstance(pay_row.get("max_cents"), (int, float)) else None,
                    pay_row.get("currency_type"),
                ),
                source_job_id=row.get("id"),
                raw=row,
            )
        elif provider == "lever":
            categories = row.get("categories") if isinstance(row.get("categories"), Mapping) else {}
            salary = row.get("salaryRange") if isinstance(row.get("salaryRange"), Mapping) else {}
            job = _job(
                provider=provider,
                slug=slug,
                title=row.get("text") or row.get("title"),
                company=company_name,
                url=row.get("hostedUrl") or row.get("applyUrl"),
                location=categories.get("location"),
                description=row.get("descriptionPlain") or row.get("description"),
                posted_at=row.get("createdAt"),
                employment_type=categories.get("commitment"),
                remote=row.get("workplaceType") == "remote",
                salary=(salary.get("min"), salary.get("max"), salary.get("currency")),
                source_job_id=row.get("id"),
                raw=row,
            )
        elif provider == "ashby":
            compensation = row.get("compensation") if isinstance(row.get("compensation"), Mapping) else {}
            summary = compensation.get("compensationTierSummary") or compensation.get("summary")
            job = _job(
                provider=provider,
                slug=slug,
                title=row.get("title"),
                company=company_name,
                url=row.get("jobUrl") or row.get("applyUrl"),
                location=row.get("location"),
                description=row.get("descriptionHtml") or row.get("descriptionPlain"),
                posted_at=row.get("publishedAt") or row.get("publishedDate"),
                employment_type=row.get("employmentType"),
                remote=row.get("isRemote"),
                salary=(summary, None, None),
                source_job_id=row.get("id"),
                raw=row,
            )
        elif provider == "workable":
            job = _job(
                provider=provider,
                slug=slug,
                title=row.get("title"),
                company=company_name,
                url=row.get("url") or row.get("application_url"),
                location=row.get("location"),
                description=row.get("description"),
                posted_at=row.get("published_on") or row.get("publishedOn"),
                employment_type=row.get("employment_type") or row.get("type"),
                remote=row.get("telecommuting"),
                salary=(row.get("salary_min"), row.get("salary_max"), row.get("salary_currency")),
                source_job_id=row.get("shortcode") or row.get("id"),
                raw=row,
            )
        elif provider == "smartrecruiters":
            location = row.get("location") if isinstance(row.get("location"), Mapping) else {}
            employment = row.get("typeOfEmployment") if isinstance(row.get("typeOfEmployment"), Mapping) else {}
            ref = str(row.get("id") or "")
            job = _job(
                provider=provider,
                slug=slug,
                title=row.get("name"),
                company=company_name,
                url=row.get("postingUrl") or row.get("jobUrl") or f"https://jobs.smartrecruiters.com/{slug}/{quote(ref, safe='')}",
                location=location,
                description=((row.get("jobAd") or {}).get("sections") or {}).get("jobDescription", {}).get("text")
                if isinstance(row.get("jobAd"), Mapping)
                else None,
                posted_at=row.get("releasedDate") or row.get("createdOn"),
                employment_type=employment.get("label"),
                remote=location.get("remote"),
                source_job_id=row.get("id") or ref,
                raw=row,
            )
        else:  # recruitee
            salary = row.get("salary") if isinstance(row.get("salary"), Mapping) else {}
            job = _job(
                provider=provider,
                slug=slug,
                title=row.get("title"),
                company=company_name or row.get("company_name"),
                url=row.get("careers_url") or row.get("url"),
                location=row.get("location"),
                description=row.get("description"),
                posted_at=row.get("created_at"),
                employment_type=row.get("employment_type_code") or row.get("employment_type"),
                remote=row.get("remote"),
                salary=(salary.get("min"), salary.get("max"), salary.get("currency")),
                source_job_id=row.get("id"),
                raw=row,
            )
        if job is not None:
            jobs.append(job)
    return jobs


def fetch_board(provider: str, slug: str, *, get_json: Getter | None = None) -> list[NormalizedJob]:
    """Fetch one ATS board and normalize every posting."""
    if provider not in ATS_ENDPOINTS:
        raise ValueError(f"unknown ATS provider: {provider}")
    clean_slug = str(slug).strip()
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,127}", clean_slug):
        raise ValueError("invalid ATS slug")
    getter = get_json or _default_get_json
    payload = getter(ATS_ENDPOINTS[provider].format(slug=quote(clean_slug, safe="")))
    return _normalize_payload(provider, clean_slug, payload)


def sync_ats(
    companies: Iterable[tuple[str, str]] | None = None,
    *,
    workers: int = 24,
    get_json: Getter | None = None,
    registry: Any = None,
) -> tuple[list[NormalizedJob], list[str]]:
    """Fetch many boards concurrently.

    Returns ``(jobs, failures)`` where failures are ``provider/slug`` labels
    (never exception text, which can contain URLs with credentials).
    """
    if registry is None:
        try:
            registry = get_connector_registry()
        except Exception:  # noqa: BLE001
            registry = None
    wanted = list(companies or SEED_COMPANIES)
    # Honour the connector registry: skip disabled connectors entirely.
    if registry is not None and hasattr(registry, "get"):
        filtered = []
        for provider, slug in wanted:
            entry = registry.get(provider)
            if entry is not None and getattr(entry, "enabled", True) is False:
                continue
            filtered.append((provider, slug))
        wanted = filtered
    jobs: list[NormalizedJob] = []
    failures: list[str] = []
    if not wanted:
        # Still report nothing; keep previous results by recording nothing.
        return jobs, failures
    succeeded_providers: set[str] = set()
    failed_providers: set[str] = set()
    workers = max(1, min(int(workers), 32, len(wanted)))
    with ThreadPoolExecutor(max_workers=workers, thread_name_prefix="ats") as pool:
        futures = {
            pool.submit(fetch_board, provider, slug, get_json=get_json): (provider, slug)
            for provider, slug in wanted
        }
        for future in as_completed(futures):
            provider, slug = futures[future]
            try:
                found = future.result()
                jobs.extend(found)
                succeeded_providers.add(provider)
            except Exception as exc:  # noqa: BLE001 - one dead board is expected
                failures.append(f"{provider}/{slug}")
                failed_providers.add(provider)
                logger.debug("ats_board_failed provider=%s slug=%s error=%s", provider, slug, type(exc).__name__)
    if registry is not None and hasattr(registry, "record_success"):
        for provider in succeeded_providers:
            try:
                registry.record_success(provider)
            except Exception:  # noqa: BLE001
                pass
    if registry is not None and hasattr(registry, "record_failure"):
        for provider in failed_providers - succeeded_providers:
            try:
                registry.record_failure(provider)
            except Exception:  # noqa: BLE001
                pass
    return jobs, failures


# ---------------------------------------------------------------------------
# Common Crawl company discovery
# ---------------------------------------------------------------------------

_CDX_PATTERNS = {
    "greenhouse": "boards.greenhouse.io/*",
    "lever": "jobs.lever.co/*",
    "ashby": "jobs.ashbyhq.com/*",
    "workable": "apply.workable.com/*",
    "smartrecruiters": "jobs.smartrecruiters.com/*",
    "recruitee": "*.recruitee.com/*",
}

_SLUG_PATTERNS = {
    "greenhouse": re.compile(r"boards\.greenhouse\.io/([A-Za-z0-9._-]+)"),
    "lever": re.compile(r"jobs\.lever\.co/([A-Za-z0-9._-]+)"),
    "ashby": re.compile(r"jobs\.ashbyhq\.com/([A-Za-z0-9._-]+)"),
    "workable": re.compile(r"apply\.workable\.com/([A-Za-z0-9._-]+)"),
    "smartrecruiters": re.compile(r"jobs\.smartrecruiters\.com/([A-Za-z0-9._-]+)"),
    "recruitee": re.compile(r"https?://([A-Za-z0-9._-]+)\.recruitee\.com"),
}


def _text_lines(payload: Any) -> list[str]:
    if isinstance(payload, list):
        return [item if isinstance(item, str) else str(item) for item in payload]
    if isinstance(payload, Mapping):
        return [str(item.get("url", "")) for item in payload.get("pages", [])]
    text = str(payload or "")
    lines: list[str] = []
    for line in text.splitlines():
        line = line.strip()
        if not line:
            continue
        if line.startswith("{"):
            try:
                import json

                lines.append(str(json.loads(line).get("url", "")))
            except ValueError:
                continue
        else:
            lines.append(line)
    return lines


def discover_from_common_crawl(
    provider: str,
    *,
    get_json: Getter | None = None,
    limit: int = 1000,
) -> list[str]:
    """Discover ATS board slugs from the latest Common Crawl CDX index."""
    if provider not in _CDX_PATTERNS:
        raise ValueError(f"unknown ATS provider: {provider}")
    getter = get_json or _default_get_json
    collections = getter("https://index.commoncrawl.org/collinfo.json")
    if not isinstance(collections, list) or not collections:
        return []
    latest = next(
        (item.get("cdx-api") for item in collections if isinstance(item, Mapping) and item.get("cdx-api")),
        None,
    )
    if not latest:
        return []
    cdx_url = (
        f"{latest}?url={quote(_CDX_PATTERNS[provider], safe='')}"
        f"&output=json&fl=url&limit={max(1, min(int(limit), 5000))}"
    )
    lines = _text_lines(getter(cdx_url))
    pattern = _SLUG_PATTERNS[provider]
    seen: list[str] = []
    for line in lines:
        match = pattern.search(line)
        if match and match.group(1) not in seen:
            seen.append(match.group(1))
    return seen
