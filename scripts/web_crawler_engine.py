"""Standalone sitemap + Schema.org ``JobPosting`` crawler for the ingestion scripts.

This is the pure-Python subset of the former
former backend web-crawler engine: it discovers job URLs from
robots.txt/sitemaps and extracts JSON-LD ``JobPosting`` items into a minimal
[`NormalizedJob`].  It keeps no HTTP server, database, cache or auth code and
uses only the standard library plus ``scripts/html_text.py`` and ``httpx``.
"""

from __future__ import annotations

import hashlib
import html
import json
import logging
import re
import time
from dataclasses import dataclass, field
from datetime import datetime, timezone
from decimal import Decimal, InvalidOperation
from typing import Any, Callable, Iterable, Mapping, Optional
from urllib.parse import urljoin, urlparse

from html_text import html_to_markdown

logger = logging.getLogger(__name__)

Fetcher = Callable[[str], str]

_JOB_PATH = re.compile(r"/(job|jobs|career|careers|position|positions|opening|openings|vacanc)", re.I)
_LOC_RE = re.compile(r"<loc>\s*([^<\s]+)\s*</loc>", re.I)

WORK_MODES = {"remote", "hybrid", "onsite", "unknown"}
EMPLOYMENT_TYPES = {"full-time", "part-time", "contract", "fractional", "internship", "unknown"}
_MAX_TEXT = 200_000


@dataclass
class NormalizedJob:
    """Minimal job row produced by the crawler (schema kept stable)."""

    source: str
    title: str
    company: str
    job_url: str
    source_job_id: Optional[str] = None
    location_text: Optional[str] = None
    country: Optional[str] = None
    work_mode: str = "unknown"
    employment_type: str = "unknown"
    salary_min: Optional[Decimal] = None
    salary_max: Optional[Decimal] = None
    salary_currency: Optional[str] = None
    description: Optional[str] = None
    posted_at: Optional[datetime] = None
    expires_at: Optional[datetime] = None
    role_family: Optional[str] = None
    skills: list[str] = field(default_factory=list)
    raw: dict = field(default_factory=dict)


def _as_decimal(value: Any) -> Optional[Decimal]:
    if value is None or value == "":
        return None
    try:
        number = Decimal(str(value).replace(",", "").strip())
    except (InvalidOperation, ValueError):
        return None
    return number if number >= 0 else None


def normalize_work_mode(value: Any, *, location: str = "", title: str = "", description: str = "") -> str:
    text = str(value or "").strip().lower().replace("_", "-")
    if text in WORK_MODES:
        return text
    if text in {"telecommute", "telecommuting", "fully remote", "work from home", "wfh", "anywhere"}:
        return "remote"
    if text in {"partially remote", "part-remote", "hybrid-remote"}:
        return "hybrid"
    if text in {"in-person", "in person", "on-site", "office"}:
        return "onsite"
    haystack = f"{location} {title} {description[:600]}".lower()
    if re.search(r"\b(remote|anywhere|work from home|distributed)\b", haystack):
        return "remote"
    if re.search(r"\bhybrid\b", haystack):
        return "hybrid"
    if re.search(r"\b(on-?site|in-?office|in person)\b", haystack):
        return "onsite"
    return "unknown"


def normalize_employment_type(value: Any, *, description: str = "") -> str:
    text = str(value or "").strip().lower().replace("_", "-")
    if text in EMPLOYMENT_TYPES:
        return text
    if text in {"fulltime", "full time", "permanent", "regular"}:
        return "full-time"
    if text in {"parttime", "part time"}:
        return "part-time"
    if text in {"temporary", "temp", "freelance", "contractor", "fixed-term"}:
        return "contract"
    if text in {"intern", "co-op", "coop"}:
        return "internship"
    if "fractional" in text:
        return "fractional"
    lowered = description[:800].lower()
    if "fractional" in lowered:
        return "fractional"
    return "unknown"


def parse_salary_range(
    minimum: Any = None,
    maximum: Any = None,
    currency: Any = None,
    *,
    text: Any = None,
) -> tuple[Optional[Decimal], Optional[Decimal], Optional[str]]:
    """Best-effort salary parsing shared by every connector."""
    min_value = _as_decimal(minimum)
    max_value = _as_decimal(maximum)
    code = str(currency or "").strip().upper()[:3] or None
    if (min_value is None or max_value is None) and text:
        raw = str(text)
        numbers = [n.replace(",", "") for n in re.findall(r"\d[\d,.]*", raw)]
        parsed: list[Decimal] = []
        for number in numbers[:2]:
            value = _as_decimal(number)
            if value is not None:
                parsed.append(value)
        if parsed:
            min_value = min_value if min_value is not None else min(parsed)
            max_value = max_value if max_value is not None else max(parsed)
        match = re.search(r"\b(USD|EUR|GBP|CAD|AUD|CHF|INR|AED|SAR|SEK|PLN|BRL|MXN)\b", raw, re.I)
        if code is None and match:
            code = match.group(1).upper()
    if min_value is not None and max_value is not None and max_value < min_value:
        min_value, max_value = max_value, min_value
    return min_value, max_value, code


def strip_html(value: Any) -> str:
    if value is None:
        return ""
    text = str(value)
    text = re.sub(r"(?is)<(script|style|head|noscript|template|svg)\b[^>]*>.*?</\1\s*>", " ", text)
    text = re.sub(r"(?s)<[^>]+>", " ", text)
    return re.sub(r"\s+", " ", html.unescape(text)).strip()


def _default_fetch(url: str) -> str:
    import httpx

    response = httpx.get(
        url,
        timeout=15.0,
        follow_redirects=True,
        headers={"User-Agent": "applyallai-career-crawler/1.0"},
    )
    response.raise_for_status()
    return response.text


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


def extract_jobpostings(html_text_input: str, page_url: str = "") -> list[NormalizedJob]:
    """Extract every Schema.org ``JobPosting`` from a page's JSON-LD blocks."""
    if not html_text_input:
        return []
    blocks: list[Any] = []
    try:
        import extruct  # type: ignore[import-not-found]  # lazy

        data = extruct.extract(html_text_input, base_url=page_url or None, syntaxes=["json-ld"])
        blocks = data.get("json-ld", [])
    except ImportError:
        for match in re.finditer(
            r'<script[^>]+type=["\']application/ld\+json["\'][^>]*>(.*?)</script>',
            html_text_input,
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
        job = NormalizedJob(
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
            description=description or None,
            posted_at=_posted(item.get("datePosted")),
            expires_at=_posted(item.get("validThrough")),
            job_url=job_url,
            raw={"jsonld": dict(item)},
        )
        parsed_min, parsed_max, parsed_currency = parse_salary_range(minimum, maximum, currency)
        job.salary_min = parsed_min
        job.salary_max = parsed_max
        job.salary_currency = parsed_currency
        jobs.append(job)
    return jobs


def sitemap_urls(xml: str, *, limit: int = 200) -> list[str]:
    return [match.strip() for match in _LOC_RE.findall(xml or "")][: max(1, int(limit))]


def _robots_sitemaps(text: str) -> list[str]:
    return [match.strip() for match in re.findall(r"(?im)^\s*sitemap:\s*(\S+)\s*$", text or "")]


def parse_robots_disallows(text: str) -> list[str]:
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
    return {"sitemaps": _robots_sitemaps(text), "disallows": parse_robots_disallows(text)}


def robots_disallowed(path: str, disallows: Iterable[str]) -> bool:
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
                page_urls.extend(item for item in sitemap_urls(child, limit=max_job_pages) if _JOB_PATH.search(item))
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
            html_body = fetch(page_url)
        except Exception as exc:  # noqa: BLE001
            failures.append(urlparse(page_url).path[:120])
            logger.debug("crawl_page_failed error=%s", type(exc).__name__)
            continue
        jobs.extend(extract_jobpostings(html_body, page_url))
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


__all__ = [
    "NormalizedJob",
    "crawl_site",
    "crawl_sites",
    "extract_jobpostings",
    "normalize_employment_type",
    "normalize_work_mode",
    "parse_robots_txt",
    "parse_salary_range",
    "strip_html",
]
