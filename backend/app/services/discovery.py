"""Tier 1 public-board discovery scanners (no API keys / no tokens).

Every outbound URL is passed through the SSRF guard *before* a request is made,
including redirect targets.  Results carry canonical provenance (source URL,
UTC timestamp, extraction version) and three trust dimensions:

* EmployerLegitimacy
* ListingAuthenticity
* RecruitmentActivity

httpx is imported lazily so this module (and its tests) work without it.
"""

from __future__ import annotations

import logging
import re
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Any, Callable, Mapping, Sequence
from urllib.parse import quote, urljoin, urlparse

from ..http_helpers import (
    Resolver,
    SSRFError,
    assert_public_url,
    redact_url,
    safe_log_fields,
    utc_now_iso,
)

logger = logging.getLogger(__name__)

EXTRACTION_VERSION = "discovery-tier1-v1"
MAX_LISTINGS = 200

_SLUG_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
Clock = Callable[[], datetime]


def _utcnow() -> datetime:
    return datetime.now(timezone.utc)


def _valid_slug(slug: str) -> str:
    if not isinstance(slug, str) or not _SLUG_RE.fullmatch(slug):
        raise ValueError("invalid board slug")
    return slug


@dataclass(frozen=True)
class Provenance:
    source_url: str
    retrieved_at: str
    extraction_version: str = EXTRACTION_VERSION
    connector: str = ""
    board: str = ""

    def as_dict(self) -> dict[str, str]:
        return {
            "source_url": self.source_url,
            "retrieved_at": self.retrieved_at,
            "extraction_version": self.extraction_version,
            "connector": self.connector,
            "board": self.board,
        }


@dataclass(frozen=True)
class TrustSignals:
    """Three-dimensional trust vector, each component in [0, 1]."""

    employer_legitimacy: float
    listing_authenticity: float
    recruitment_activity: float

    def as_dict(self) -> dict[str, float]:
        return {
            "EmployerLegitimacy": round(self.employer_legitimacy, 4),
            "ListingAuthenticity": round(self.listing_authenticity, 4),
            "RecruitmentActivity": round(self.recruitment_activity, 4),
        }

    def to_3d(self) -> tuple[float, float, float]:
        return (
            round(self.employer_legitimacy, 4),
            round(self.listing_authenticity, 4),
            round(self.recruitment_activity, 4),
        )


@dataclass(frozen=True)
class JobListing:
    external_id: str
    title: str
    url: str
    location: str
    posted_at: str
    connector: str
    provenance: Provenance
    # Normalised listing data (P1-5): never discard what the source carries.
    employer: str = ""
    description: str = ""
    employment_type: str = ""
    salary_min: Any = None
    salary_max: Any = None
    salary_currency: str = ""
    skills: tuple[str, ...] = ()
    source_url: str = ""

    def as_dict(self) -> dict[str, Any]:
        return {
            "external_id": self.external_id,
            "title": self.title,
            "url": self.url,
            "location": self.location,
            "posted_at": self.posted_at,
            "connector": self.connector,
            "provenance": self.provenance.as_dict(),
            "employer": self.employer,
            "company": self.employer,
            "description": self.description,
            "employment_type": self.employment_type,
            "salary_min": self.salary_min,
            "salary_max": self.salary_max,
            "salary_currency": self.salary_currency,
            "skills": list(self.skills),
            "source_url": self.source_url,
        }


@dataclass
class ScanResult:
    connector: str
    board: str
    endpoint: str
    provenance: Provenance
    listings: list[JobListing] = field(default_factory=list)
    trust: TrustSignals | None = None

    def as_dict(self) -> dict[str, Any]:
        return {
            "connector": self.connector,
            "board": self.board,
            "endpoint": self.endpoint,
            "provenance": self.provenance.as_dict(),
            "listings": [item.as_dict() for item in self.listings],
            "trust": self.trust.as_dict() if self.trust else None,
        }


# ---------------------------------------------------------------------------
# SSRF-safe HTTP client (lazy httpx)
# ---------------------------------------------------------------------------


class SafeFetcher:
    """httpx JSON client that re-validates every redirect target."""

    def __init__(
        self,
        *,
        resolver: Resolver | None = None,
        timeout: float = 10.0,
        max_redirects: int = 3,
        allowed_hosts: frozenset[str] | None = None,
    ) -> None:
        self.resolver = resolver
        self.timeout = timeout
        self.max_redirects = max_redirects
        self.allowed_hosts = allowed_hosts

    def get_json(self, url: str) -> Any:
        import httpx  # type: ignore[import-not-found]  # lazy

        current = url
        with httpx.Client(timeout=self.timeout, follow_redirects=False) as client:
            for _ in range(self.max_redirects + 1):
                assert_public_url(current, resolver=self.resolver, allowed_hosts=self.allowed_hosts)
                response = client.get(current, headers={"Accept": "application/json", "User-Agent": "applyallai-tier1/1.0"})
                if response.status_code in (301, 302, 303, 307, 308) and "location" in response.headers:
                    current = urljoin(current, response.headers["location"])
                    continue
                response.raise_for_status()
                return response.json()
        raise SSRFError("too many redirects")


# ---------------------------------------------------------------------------
# Connector definitions
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class ConnectorSpec:
    name: str
    host: str
    endpoint: str  # format string with {slug}


SPECS: dict[str, ConnectorSpec] = {
    "greenhouse": ConnectorSpec(
        "greenhouse", "boards-api.greenhouse.io", "https://boards-api.greenhouse.io/v1/boards/{slug}/jobs?content=true"
    ),
    "lever": ConnectorSpec("lever", "api.lever.co", "https://api.lever.co/v0/postings/{slug}?mode=json"),
    "ashby": ConnectorSpec(
        "ashby", "api.ashbyhq.com", "https://api.ashbyhq.com/posting-api/job-board/{slug}?includeCompensation=true"
    ),
    "smartrecruiters": ConnectorSpec(
        "smartrecruiters",
        "api.smartrecruiters.com",
        "https://api.smartrecruiters.com/v1/companies/{slug}/postings?limit=100",
    ),
    "workable": ConnectorSpec(
        "workable", "apply.workable.com", "https://apply.workable.com/api/v1/widget/accounts/{slug}?locale=en"
    ),
}


def _text(value: Any) -> str:
    if value is None:
        return ""
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, Mapping):
        return str(value.get("name") or value.get("city") or value.get("label") or "")
    return str(value).strip()


def _normalise_date(value: Any, clock: datetime) -> str:
    raw = _text(value)
    if not raw:
        return ""
    candidate = raw.replace("Z", "+00:00")
    try:
        parsed = datetime.fromisoformat(candidate)
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        return parsed.astimezone(timezone.utc).isoformat()
    except ValueError:
        return raw[:64]


def _recent_ratio(listings: Sequence[JobListing], now: datetime, days: int = 90) -> float:
    if not listings:
        return 0.0
    cutoff = now - timedelta(days=days)
    recent = 0
    for item in listings:
        posted = item.posted_at
        try:
            parsed = datetime.fromisoformat(posted.replace("Z", "+00:00"))
        except (ValueError, AttributeError):
            continue
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        if parsed >= cutoff:
            recent += 1
    return recent / len(listings)


def _compute_trust(
    listings: list[JobListing],
    *,
    host: str,
    endpoint: str,
    payload_company_present: bool,
    now: datetime,
    independent_verification: bool = False,
) -> TrustSignals:
    count = len(listings)
    parsed = urlparse(endpoint)
    canonical = parsed.scheme == "https" and parsed.hostname == host

    employer = 0.3 if canonical else 0.0
    employer += 0.3 if payload_company_present else 0.0
    employer += 0.2 if count > 0 else 0.0
    employer += 0.2 if count >= 3 else 0.1 if count else 0.0

    complete = sum(
        1 for item in listings if item.title and item.url and item.location and item.posted_at
    )
    unique_urls = len({item.url for item in listings})
    authenticity = (0.6 * complete / count if count else 0.0)
    authenticity += 0.2 if canonical else 0.0
    authenticity += 0.2 if unique_urls == count else 0.0

    activity = 0.6 * _recent_ratio(listings, now)
    activity += 0.4 * min(count / 10.0, 1.0)
    # A valid ATS endpoint/slug and listing counts only prove the board exists;
    # they do not prove the employer is who it claims to be.  Without an
    # independent domain/corporate-registry check, keep legitimacy in the
    # cautious band instead of reporting "Confirmed" (1.0).
    employer_legitimacy = min(employer, 1.0)
    if not independent_verification:
        employer_legitimacy = min(employer_legitimacy, 0.55)
    return TrustSignals(
        employer_legitimacy=employer_legitimacy,
        listing_authenticity=min(authenticity, 1.0),
        recruitment_activity=min(activity, 1.0),
    )


# ---------------------------------------------------------------------------
# Generic scanner
# ---------------------------------------------------------------------------


class BoardScanner:
    """Base scanner. Subclasses only normalise their vendor's JSON shape."""

    connector = "generic"
    host = ""

    def __init__(
        self,
        *,
        fetcher: Any = None,
        resolver: Resolver | None = None,
        clock: Clock | None = None,
        allowed_hosts: frozenset[str] | None = None,
        max_listings: int = MAX_LISTINGS,
    ) -> None:
        self.fetcher = fetcher
        self.resolver = resolver
        self.clock = clock or _utcnow
        self.allowed_hosts = allowed_hosts or frozenset({self.host}) if self.host else allowed_hosts
        self.max_listings = max_listings

    @property
    def spec(self) -> ConnectorSpec:
        return SPECS[self.connector]

    def endpoint(self, slug: str) -> str:
        return self.spec.endpoint.format(slug=quote(_valid_slug(slug), safe=""))

    def normalise(self, payload: Any, *, slug: str, source_url: str, retrieved_at: str) -> list[JobListing]:
        raise NotImplementedError

    def company_present(self, payload: Any, slug: str) -> bool:
        blob = str(payload).lower()
        return _valid_slug(slug).lower().replace("-", " ").replace("_", " ") in blob or slug.lower() in blob

    def discover(self, slug: str) -> ScanResult:
        slug = _valid_slug(slug)
        url = self.endpoint(slug)
        # SSRF guard runs BEFORE any client call, even with an injected fetcher.
        assert_public_url(url, resolver=self.resolver, allowed_hosts=self.allowed_hosts)
        fetcher = self.fetcher or SafeFetcher(resolver=self.resolver, allowed_hosts=self.allowed_hosts)
        payload = fetcher.get_json(url)
        retrieved_at = utc_now_iso()
        provenance = Provenance(
            source_url=url,
            retrieved_at=retrieved_at,
            connector=self.connector,
            board=slug,
        )
        listings = self.normalise(payload, slug=slug, source_url=url, retrieved_at=retrieved_at)[: self.max_listings]
        trust = _compute_trust(
            listings,
            host=self.spec.host,
            endpoint=url,
            payload_company_present=self.company_present(payload, slug),
            now=self.clock(),
        )
        logger.info(
            "discovery_scan_complete",
            extra=safe_log_fields(
                connector=self.connector,
                board=slug,
                job_count=len(listings),
            ),
        )
        return ScanResult(
            connector=self.connector,
            board=slug,
            endpoint=redact_url(url),
            provenance=provenance,
            listings=listings,
            trust=trust,
        )


def _make_listing(
    *,
    external_id: Any,
    title: Any,
    url: Any,
    location: Any,
    posted_at: Any,
    connector: str,
    source_url: str,
    retrieved_at: str,
    now: datetime,
    employer: Any = None,
    description: Any = None,
    employment_type: Any = None,
    salary_min: Any = None,
    salary_max: Any = None,
    salary_currency: Any = None,
    skills: Any = None,
    listing_source_url: Any = None,
) -> JobListing:
    skills_tuple = tuple(str(item).strip() for item in (skills or []) if str(item).strip())
    return JobListing(
        external_id=_text(external_id)[:128],
        title=_text(title)[:256],
        url=_text(url),
        location=_text(location)[:256],
        posted_at=_normalise_date(posted_at, now),
        connector=connector,
        provenance=Provenance(
            source_url=source_url,
            retrieved_at=retrieved_at,
            connector=connector,
        ),
        employer=_text(employer)[:200],
        description=_text(description)[:4000] if not isinstance(description, str) else str(description).strip()[:4000],
        employment_type=str(employment_type or "").strip().lower().replace("_", "-")[:64],
        salary_min=salary_min,
        salary_max=salary_max,
        salary_currency=str(salary_currency or "").strip().upper()[:3],
        skills=skills_tuple,
        source_url=_text(listing_source_url or url),
    )


class GreenhouseScanner(BoardScanner):
    connector = "greenhouse"
    host = SPECS["greenhouse"].host

    def normalise(self, payload, *, slug, source_url, retrieved_at):
        rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
        now = self.clock()
        return [
            _make_listing(
                external_id=row.get("id"),
                title=row.get("title"),
                url=row.get("absolute_url") or f"https://boards.greenhouse.io/{slug}/jobs/{row.get('id', '')}",
                location=row.get("location"),
                posted_at=row.get("updated_at") or row.get("first_published"),
                connector=self.connector,
                source_url=source_url,
                retrieved_at=retrieved_at,
                now=now,
                employer=slug,
                description=row.get("content"),
                employment_type=None,
                salary_min=(
                    (row.get("pay_input_ranges") or [{}])[0].get("min_cents")
                    if isinstance(row.get("pay_input_ranges"), list) and row.get("pay_input_ranges")
                    else None
                ),
                salary_max=(
                    (row.get("pay_input_ranges") or [{}])[0].get("max_cents")
                    if isinstance(row.get("pay_input_ranges"), list) and row.get("pay_input_ranges")
                    else None
                ),
                salary_currency=(
                    (row.get("pay_input_ranges") or [{}])[0].get("currency_type")
                    if isinstance(row.get("pay_input_ranges"), list) and row.get("pay_input_ranges")
                    else None
                ),
                listing_source_url=row.get("absolute_url"),
            )
            for row in rows
            if isinstance(row, Mapping)
        ]


class LeverScanner(BoardScanner):
    connector = "lever"
    host = SPECS["lever"].host

    def normalise(self, payload, *, slug, source_url, retrieved_at):
        rows = payload if isinstance(payload, list) else []
        now = self.clock()
        out = []
        for row in rows:
            if not isinstance(row, Mapping):
                continue
            categories = row.get("categories") if isinstance(row.get("categories"), Mapping) else {}
            created = row.get("createdAt")
            posted = (
                datetime.fromtimestamp(int(created) / 1000, tz=timezone.utc).isoformat()
                if isinstance(created, (int, float))
                else created
            )
            salary = row.get("salaryRange") if isinstance(row.get("salaryRange"), Mapping) else {}
            out.append(
                _make_listing(
                    external_id=row.get("id"),
                    title=row.get("text") or row.get("title"),
                    url=row.get("hostedUrl") or row.get("url"),
                    location=categories.get("location"),
                    posted_at=posted,
                    connector=self.connector,
                    source_url=source_url,
                    retrieved_at=retrieved_at,
                    now=now,
                    employer=slug,
                    description=row.get("descriptionPlain") or row.get("description"),
                    employment_type=categories.get("commitment"),
                    salary_min=salary.get("min") if isinstance(salary, Mapping) else None,
                    salary_max=salary.get("max") if isinstance(salary, Mapping) else None,
                    salary_currency=salary.get("currency") if isinstance(salary, Mapping) else None,
                    listing_source_url=row.get("hostedUrl") or row.get("url"),
                )
            )
        return out


class AshbyScanner(BoardScanner):
    connector = "ashby"
    host = SPECS["ashby"].host

    def normalise(self, payload, *, slug, source_url, retrieved_at):
        rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
        now = self.clock()
        return [
            _make_listing(
                external_id=row.get("id"),
                title=row.get("title"),
                url=row.get("jobUrl") or row.get("applyUrl"),
                location=row.get("location"),
                posted_at=row.get("publishedAt") or row.get("publishedDate"),
                connector=self.connector,
                source_url=source_url,
                retrieved_at=retrieved_at,
                now=now,
                employer=slug,
                description=row.get("descriptionHtml") or row.get("descriptionPlain"),
                employment_type=row.get("employmentType"),
                salary_min=(
                    (row.get("compensation") or {}).get("compensationTierSummary")
                    if isinstance(row.get("compensation"), Mapping)
                    else None
                ),
                listing_source_url=row.get("jobUrl") or row.get("applyUrl"),
            )
            for row in rows
            if isinstance(row, Mapping) and row.get("isListed", True)
        ]


class SmartRecruitersScanner(BoardScanner):
    connector = "smartrecruiters"
    host = SPECS["smartrecruiters"].host

    def normalise(self, payload, *, slug, source_url, retrieved_at):
        rows = payload.get("content", []) if isinstance(payload, Mapping) else []
        now = self.clock()
        out = []
        for row in rows:
            if not isinstance(row, Mapping):
                continue
            location = row.get("location") if isinstance(row.get("location"), Mapping) else {}
            ref = _text(row.get("ref") or row.get("id"))
            url = row.get("jobUrl") or (
                f"https://jobs.smartrecruiters.com/{slug}/{quote(ref, safe='')}" if ref else ""
            )
            out.append(
                _make_listing(
                    external_id=row.get("id") or ref,
                    title=row.get("name") or row.get("title"),
                    url=url,
                    location=location.get("city") or location.get("country"),
                    posted_at=row.get("releasedDate") or row.get("createdDate"),
                    connector=self.connector,
                    source_url=source_url,
                    retrieved_at=retrieved_at,
                    now=now,
                    employer=slug,
                    description=(
                        ((row.get("jobAd") or {}).get("sections") or {}).get("jobDescription", {}).get("text")
                        if isinstance(row.get("jobAd"), Mapping)
                        else None
                    ),
                    employment_type=(row.get("typeOfEmployment") or {}).get("label")
                    if isinstance(row.get("typeOfEmployment"), Mapping)
                    else row.get("typeOfEmployment"),
                    listing_source_url=url,
                )
            )
        return out


class WorkableScanner(BoardScanner):
    connector = "workable"
    host = SPECS["workable"].host

    def normalise(self, payload, *, slug, source_url, retrieved_at):
        rows = payload.get("jobs", []) if isinstance(payload, Mapping) else []
        now = self.clock()
        out = []
        for row in rows:
            if not isinstance(row, Mapping):
                continue
            shortcode = _text(row.get("shortcode") or row.get("id"))
            url = row.get("url") or (
                f"https://apply.workable.com/{slug}/j/{quote(shortcode, safe='')}/" if shortcode else ""
            )
            out.append(
                _make_listing(
                    external_id=shortcode or row.get("id"),
                    title=row.get("title"),
                    url=url,
                    location=row.get("location"),
                    posted_at=row.get("published_on") or row.get("publishedOn"),
                    connector=self.connector,
                    source_url=source_url,
                    retrieved_at=retrieved_at,
                    now=now,
                    employer=slug,
                    description=row.get("description"),
                    employment_type=row.get("employment_type") or row.get("type"),
                    salary_min=row.get("salary_min"),
                    salary_max=row.get("salary_max"),
                    salary_currency=row.get("salary_currency"),
                    listing_source_url=url,
                )
            )
        return out


SCANNERS: dict[str, type[BoardScanner]] = {
    "greenhouse": GreenhouseScanner,
    "lever": LeverScanner,
    "ashby": AshbyScanner,
    "smartrecruiters": SmartRecruitersScanner,
    "workable": WorkableScanner,
}


def scan(connector: str, slug: str, **kwargs: Any) -> ScanResult:
    """Convenience factory for the five Tier 1 connectors."""
    try:
        scanner_cls = SCANNERS[connector]
    except KeyError as exc:
        raise ValueError(f"unknown connector: {connector}") from exc
    return scanner_cls(**kwargs).discover(slug)
