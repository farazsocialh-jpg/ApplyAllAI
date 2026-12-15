"""Sitemap + Schema.org ``JobPosting`` crawler.

Used for employer career sites that are neither on a supported ATS nor in the
public feeds.  JSON-LD is the authoritative shape because Google requires it
for job rich results.
"""

from __future__ import annotations

import json
import logging
import re
import time
from typing import Any, Callable, Iterable, Mapping
from urllib.parse import urljoin, urlparse

from ..html_text import html_to_markdown
try:
    from ..connector_registry import get_connector_registry
except Exception:  # pragma: no cover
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

Fetcher = Callable[[str], str]

_JOB_PATH = re.compile(r"/(job|jobs|career|careers|position|positions|opening|openings|vacanc)", re.I)
_LOC_RE = re.compile(r"<loc>\s*([^<\s]+)\s*</loc>", re.I)


def _default_fetch(url: str) -> str:
    from .common import http_get_text

    return http_get_text(url)


def _iter_jsonld_items(payload: Any):
    if isinstance(payload, list):
        for item in payload:
            yield from _iter_jsonld_items(item)
    elif isinstance(payload, Mapping):
        if "@graph" in payload:
            yield from _iter_jsonld_items(payload.get("@graph"))
        yield payload


def _as_list(value: Any) -> list[Any]:
    if value is None:
        return []
    return value if isinstance(value, list) else [value]


def _first_text(value: Any) -> str:
    if isinstance(value, Mapping):
        for key in ("name", "streetAddress", "addressLocality"):
            if value.get(key):
                return str(value[key])
        return ""
    for item in _as_list(value):
        text = _first_text(item)
        if text:
            return text
    return str(value or "")


def _job_location(value: Any) -> tuple[str, str | None]:
    parts: list[str] = []

    def visit(node: Any) -> None:
        if isinstance(node, list):
            for item in node:
                visit(item)
        elif isinstance(node, Mapping):
            address = node.get("address") if isinstance(node.get("address"), Mapping) else node
            for key in ("addressLocality", "addressRegion", "addressCountry"):
                item = address.get(key)
                if isinstance(item, Mapping):
                    item = item.get("name") or item.get("addressCountry")
                if item:
                    parts.append(str(item))
        elif node:
            parts.append(str(node))

    visit(value)
    deduped: list[str] = []
    for part in parts:
        if part not in deduped:
            deduped.append(part)
    country = None
    if len(deduped) >= 1:
        candidate = deduped[-1].strip().upper()
        country = candidate if re.fullmatch(r"[A-Z]{2}", candidate) else None
    return ", ".join(deduped), country


def _posted(value: Any):
    if not value:
        return None
    from datetime import datetime, timezone

    text = str(value).strip().replace("Z", "+00:00")
    try:
        parsed = datetime.fromisoformat(text)
    except ValueError:
        return None
    return parsed.replace(tzinfo=timezone.utc) if parsed.tzinfo is None else parsed.astimezone(timezone.utc)


def _salary(value: Any) -> tuple[Any, Any, Any]:
    if not isinstance(value, Mapping):
        return None, None, None
    currency = value.get("currency")
    inner = value.get("value")
    if isinstance(inner, Mapping):
        minimum = inner.get("minValue")
        maximum = inner.get("maxValue")
        single = inner.get("value")
        if minimum is None and maximum is None and single is not None:
            minimum = maximum = single
        return minimum, maximum, currency
    return None, None, currency


def extract_jobpostings(html: str, page_url: str = "") -> list[NormalizedJob]:
    """Extract every Schema.org ``JobPosting`` from a page's JSON-LD blocks."""
    if not html:
        return []
    try:
        import extruct  # type: ignore[import-not-found]  # lazy

        data = extruct.extract(html, base_url=page_url or None, syntaxes=["json-ld"])
        blocks = data.get("json-ld", [])
    except ImportError:  # pragma: no cover - extruct is a declared dependency
        blocks = []
        for match in re.finditer(
            r'<script[^>]+type=["\']application/ld\+json["\'][^>]*>(.*?)</script>',
            html,
            re.I | re.S,
        ):
            try:
                blocks.append(json.loads(match.group(1)))
            except ValueError:
                continue
    except Exception as exc:  # noqa: BLE001 - malformed markup is common
        logger.debug("jsonld_extract_failed error=%s", type(exc).__name__)
        return []

    jobs: list[NormalizedJob] = []
    for item in _iter_jsonld_items(blocks):
        types = {str(kind) for kind in _as_list(item.get("@type"))}
        if "JobPosting" not in types:
            continue
        title = strip_html(item.get("title") or item.get("name"))[:300]
        organization = item.get("hiringOrganization")
        company = _first_text(organization)[:200] or "Unspecified employer"
        location_text, country = _job_location(item.get("jobLocation"))
        description = html_to_markdown(item.get("description"))
        employment_types = _as_list(item.get("employmentType"))
        employment_raw = employment_types[0] if employment_types else None
        job_location_type = str(item.get("jobLocationType") or "")
        remote = "TELECOMMUTE" in job_location_type.upper() or "remote" in job_location_type.lower()
        minimum, maximum, currency = _salary(item.get("baseSalary"))
        job_url = str(item.get("url") or page_url or "").strip()
        if not title or not job_url:
            continue
        jobs.append(
            NormalizedJob(
                source="schema_jsonld",
                source_job_id=str(item.get("identifier") or "").strip() or None,
                title=title,
                company=company,
                location_text=location_text or None,
                country=country,
                work_mode=normalize_work_mode(
                    "remote" if remote else None,
                    location=location_text,
                    title=title,
                    description=description,
                ),
                employment_type=normalize_employment_type(employment_raw, description=description),
                salary_min=None,
                salary_max=None,
                salary_currency=None,
                description=description or None,
                posted_at=_posted(item.get("datePosted")),
                expires_at=_posted(item.get("validThrough")),
                job_url=job_url,
                raw={"jsonld": dict(item)},
            )
        )
        job = jobs[-1]
        parsed_min, parsed_max, parsed_currency = parse_salary_range(minimum, maximum, currency)
        job.salary_min = parsed_min
        job.salary_max = parsed_max
        job.salary_currency = parsed_currency
    return jobs


def sitemap_urls(xml: str, *, limit: int = 200) -> list[str]:
    return [match.strip() for match in _LOC_RE.findall(xml or "")][: max(1, int(limit))]


def _robots_sitemaps(text: str) -> list[str]:
    return [
        match.strip()
        for match in re.findall(r"(?im)^\s*sitemap:\s*(\S+)\s*$", text or "")
    ]


def parse_robots_disallows(text: str) -> list[str]:
    """Return the ``Disallow`` paths declared in a robots.txt document."""
    disallows: list[str] = []
    for line in (text or "").splitlines():
        match = re.match(r"\s*Disallow\s*:\s*(.*)$", line, re.I)
        if not match:
            continue
        path = match.group(1).strip()
        if path:
            disallows.append(path)
    return disallows


def parse_robots_txt(text: str) -> dict[str, Any]:
    """Parse sitemaps and disallow rules from a robots.txt document."""
    return {
        "sitemaps": _robots_sitemaps(text),
        "disallows": parse_robots_disallows(text),
    }


def robots_disallowed(path: str, disallows: Iterable[str]) -> bool:
    """Whether ``path`` matches any robots.txt ``Disallow`` rule."""
    candidate = (path or "").strip() or "/"
    for rule in disallows or ():
        rule = str(rule or "").strip()
        if not rule:
            continue
        if rule == "/":
            return True
        if candidate.startswith(rule):
            return True
    return False


def is_robots_disallowed(path: str, disallows: Iterable[str]) -> bool:
    return robots_disallowed(path, disallows)


def crawl_site(
    site_url: str,
    *,
    fetcher: Fetcher | None = None,
    max_job_pages: int = 40,
    sleep_seconds: float = 0.0,
    sleeper: Callable[[float], None] = time.sleep,
    registry: Any = None,
) -> tuple[list[NormalizedJob], list[str]]:
    """Discover job URLs from robots.txt/sitemaps, then extract JSON-LD jobs."""
    fetch = fetcher or _default_fetch
    parsed = urlparse(site_url)
    if not parsed.scheme or not parsed.netloc:
        return [], ["invalid site url"]
    origin = f"{parsed.scheme}://{parsed.netloc}"
    sitemap_candidates: list[str] = []
    failures: list[str] = []
    disallows: list[str] = []
    try:
        robots = fetch(urljoin(origin, "/robots.txt"))
        sitemap_candidates.extend(_robots_sitemaps(robots))
        disallows = parse_robots_disallows(robots)
    except Exception as exc:  # noqa: BLE001 - robots is optional
        logger.debug("robots_failed error=%s", type(exc).__name__)
    for fallback in ("/sitemap.xml", "/sitemap_index.xml", "/sitemap-jobs.xml"):
        candidate = urljoin(origin, fallback)
        if candidate not in sitemap_candidates:
            sitemap_candidates.append(candidate)

    page_urls: list[str] = []
    fetched_sitemaps = 0
    for sitemap in sitemap_candidates:
        if fetched_sitemaps >= 5 or len(page_urls) >= max_job_pages:
            break
        try:
            xml = fetch(sitemap)
        except Exception:
            continue
        fetched_sitemaps += 1
        for loc in sitemap_urls(xml, limit=max_job_pages * 2):
            if loc.endswith((".xml", ".xml.gz")) and fetched_sitemaps < 5:
                try:
                    child = fetch(loc)
                except Exception:
                    continue
                fetched_sitemaps += 1
                page_urls.extend(
                    item for item in sitemap_urls(child, limit=max_job_pages) if _JOB_PATH.search(item)
                )
            elif _JOB_PATH.search(loc):
                page_urls.append(loc)
            if len(page_urls) >= max_job_pages:
                break
    if not page_urls:
        page_urls = [site_url]

    jobs: list[NormalizedJob] = []
    for page_url in page_urls[:max_job_pages]:
        if robots_disallowed(urlparse(page_url).path, disallows):
            continue
        if sleep_seconds > 0:
            sleeper(sleep_seconds)
        try:
            html = fetch(page_url)
        except Exception as exc:  # noqa: BLE001
            failures.append(urlparse(page_url).path[:120])
            logger.debug("crawl_page_failed error=%s", type(exc).__name__)
            continue
        jobs.extend(extract_jobpostings(html, page_url))
    return jobs, failures


def crawl_sites(
    site_urls: Iterable[str],
    *,
    fetcher: Fetcher | None = None,
    max_job_pages: int = 25,
    registry: Any = None,
) -> list[NormalizedJob]:
    jobs: list[NormalizedJob] = []
    for site_url in site_urls:
        found, _failures = crawl_site(site_url, fetcher=fetcher, max_job_pages=max_job_pages, registry=registry)
        jobs.extend(found)
    return jobs
