"""Normalized job schema, deduplication and the shared job index.

The tenant-scoped ``jobs`` table in :mod:`backend.app.db` is the per-user feed
cache.  This module owns the *global* catalog (``job_index`` + ``companies``)
that every tenant searches, so it is deliberately not row-level-security scoped.

Direct employer sources (``ats_*`` and ``schema_jsonld``) always win over
aggregator mirrors (``jobspy_*``, ``api_*``, ``public_*``) for the same posting,
so the app hands the user the employer's own application link.

Postgres is used when ``DATABASE_URL`` is configured; otherwise a thread-safe
in-memory index keeps the unit tests and the single-process deployment working.
Nothing here imports httpx, psycopg or redis at module import time.
"""

from __future__ import annotations

import hashlib
import html
import json
import logging
import os
import re
import threading
from datetime import datetime, timezone
from decimal import Decimal, InvalidOperation
from typing import Any, Iterable, Literal, Mapping, Optional
from urllib.parse import urlsplit, urlunsplit

from pydantic import BaseModel, Field, model_validator

logger = logging.getLogger(__name__)

TRACKING_PARAMS = {
    "utm_source",
    "utm_medium",
    "utm_campaign",
    "utm_term",
    "utm_content",
    "ref",
    "source",
    "gh_src",
    "lever-source",
}

#: Source preference for duplicate resolution.  Higher wins.
SOURCE_PRIORITY: dict[str, int] = {
    "ats_greenhouse": 30,
    "ats_lever": 30,
    "ats_ashby": 30,
    "ats_workable": 30,
    "ats_smartrecruiters": 30,
    "ats_recruitee": 30,
    "schema_jsonld": 20,
    "public_arbeitnow": 10,
    "public_himalayas": 10,
    "public_remotive": 10,
    "public_jobicy": 10,
    "jobspy_linkedin": 5,
    "jobspy_indeed": 5,
    "jobspy_glassdoor": 5,
    "jobspy_zip_recruiter": 5,
    "jobspy_bayt": 5,
    "jobspy_naukri": 5,
    "jobspy_seek": 5,
    "api_jsearch": 1,
    "api_serpapi": 1,
}

WORK_MODES = ("remote", "hybrid", "onsite", "unknown")
EMPLOYMENT_TYPES = (
    "full-time",
    "part-time",
    "contract",
    "fractional",
    "internship",
    "unknown",
)

_MAX_TEXT = 200_000

#: Role-family buckets used to protect a user's target family from unrelated
#: results.  These are keyword rules, not a company or location list.
_ROLE_FAMILY_RULES: tuple[tuple[str, tuple[str, ...]], ...] = (
    (
        "data_bi",
        (
            "data engineer", "data analyst", "analytics engineer", "business intelligence",
            "bi engineer", "bi developer", "data scientist", "data architect", "etl",
            "data warehouse", "reporting analyst", "power bi", "tableau", "bigquery",
        ),
    ),
    (
        "software",
        (
            "software engineer", "full stack", "fullstack", "frontend", "front end",
            "backend", "back end", "mobile", "android", "ios", "devops", "site reliability",
            "platform engineer", "cloud engineer",
        ),
    ),
    ("product", ("product manager", "product owner", "product lead")),
    ("design", ("designer", "ux", "ui design", "product design")),
    ("marketing", ("marketing", "growth", "seo", "content strategist", "brand")),
    ("sales", ("sales", "account executive", "business development")),
    ("finance", ("finance", "accountant", "financial analyst", "audit")),
    ("people", ("recruiter", "talent", "human resources", "people partner")),
    ("operations", ("operations", "supply chain", "logistics", "program manager")),
)


def classify_role_family(title: str, description: str | None = None) -> str:
    """Map a posting to one coarse role family from its own text."""
    haystack = f"{title or ''} {str(description or '')[:600]}".lower()
    for family, terms in _ROLE_FAMILY_RULES:
        if any(term in haystack for term in terms):
            return family
    return "other"


#: Country display names for the two-letter codes the connectors emit.  This is
#: a code-to-name lookup for ISO-3166 alpha-2, not a search filter list.
_COUNTRY_NAMES: dict[str, str] = {
    "US": "United States", "GB": "United Kingdom", "CA": "Canada", "DE": "Germany",
    "FR": "France", "NL": "Netherlands", "ES": "Spain", "PT": "Portugal",
    "PL": "Poland", "IE": "Ireland", "SE": "Sweden", "CH": "Switzerland",
    "IN": "India", "PK": "Pakistan", "QA": "Qatar", "AE": "United Arab Emirates",
    "SA": "Saudi Arabia", "AU": "Australia", "NZ": "New Zealand", "SG": "Singapore",
    "JP": "Japan", "BR": "Brazil", "MX": "Mexico", "AR": "Argentina",
    "ZA": "South Africa", "NG": "Nigeria", "KE": "Kenya", "EG": "Egypt",
    "TR": "Turkey", "IL": "Israel", "IT": "Italy", "BE": "Belgium",
    "AT": "Austria", "DK": "Denmark", "NO": "Norway", "FI": "Finland",
    "CZ": "Czechia", "RO": "Romania", "GR": "Greece", "HU": "Hungary",
    "UA": "Ukraine", "ID": "Indonesia", "MY": "Malaysia", "PH": "Philippines",
    "TH": "Thailand", "VN": "Vietnam", "BD": "Bangladesh", "LK": "Sri Lanka",
    "KW": "Kuwait", "BH": "Bahrain", "OM": "Oman", "JO": "Jordan",
    "LB": "Lebanon", "MA": "Morocco", "TN": "Tunisia", "CO": "Colombia",
    "CL": "Chile", "PE": "Peru", "HK": "Hong Kong", "TW": "Taiwan",
    "KR": "South Korea", "CN": "China",
}


def country_name_for(code: str | None) -> str:
    return _COUNTRY_NAMES.get(str(code or "").strip().upper(), "")


def split_location(location_text: str | None, country: str | None = None) -> tuple[str, str]:
    """Split free-form location text into ``(city, country_name)``.

    ``Doha, Qatar`` -> ``("Doha", "Qatar")``; a bare country stays a country.
    No hardcoded city list is used: the label is whatever the source published.
    """
    text = str(location_text or "").strip()
    code = str(country or "").strip().upper()
    known_country = country_name_for(code)
    parts = [part.strip() for part in re.split(r"[,/|]", text) if part.strip()]
    if not parts:
        return "", known_country
    if len(parts) == 1:
        single = parts[0]
        if known_country and single.lower() == known_country.lower():
            return "", known_country
        return single, known_country
    city = parts[0]
    country_label = parts[-1]
    if re.fullmatch(r"[A-Z]{2}", country_label):
        country_label = country_name_for(country_label) or country_label
    if known_country and country_label.lower() != known_country.lower():
        # Keep the country the source printed when it is more specific.
        country_label = country_label or known_country
    return city, country_label or known_country


class NormalizedJob(BaseModel):
    source: str
    source_job_id: Optional[str] = None
    title: str
    company: str
    location_text: Optional[str] = None
    country: Optional[str] = None
    work_mode: Literal["remote", "hybrid", "onsite", "unknown"] = "unknown"
    employment_type: Literal[
        "full-time", "part-time", "contract", "fractional", "internship", "unknown"
    ] = "unknown"
    eligible_countries: list[str] = Field(default_factory=list)
    visa_sponsorship_status: str = "NOT_MENTIONED"
    visa_sponsorship_evidence: Optional[str] = None
    visa_sponsorship_source_location: Optional[str] = None
    work_auth_required: bool = False
    remote_restriction: list[str] = Field(default_factory=list)
    skills: list[str] = Field(default_factory=list)
    required_skills: list[str] = Field(default_factory=list)
    preferred_skills: list[str] = Field(default_factory=list)
    responsibilities: list[str] = Field(default_factory=list)
    seniority: Optional[str] = None
    salary_min: Optional[Decimal] = None
    salary_max: Optional[Decimal] = None
    salary_currency: Optional[str] = None
    description: Optional[str] = None
    posted_at: Optional[datetime] = None
    expires_at: Optional[datetime] = None
    #: Set when a posting is known to be dead/expired; filtered out of queries.
    dead_at: Optional[datetime] = None
    #: Denormalized geo/role facets added in v2 so search can filter without
    #: joining another table.  All are derived, never hand-maintained lists.
    country_name: Optional[str] = None
    city_name: Optional[str] = None
    role_family: Optional[str] = None
    #: Discovery provenance: which fallback ring produced the row.
    discovery_scope: Optional[str] = None
    #: Explicit remote reach derived by the discovery stage.
    remote_scope: Optional[str] = None
    remote_countries: list[str] = Field(default_factory=list)
    #: ``expires_at`` is the wire name from Schema.org ``validThrough``; the
    #: app reads the same instant as ``closing_at``.
    closing_at: Optional[datetime] = None
    job_url: str
    application_url: Optional[str] = None
    original_job_url: Optional[str] = None
    canonical_url: str = ""
    fingerprint: str = ""
    job_status: str = "active"
    collection_timestamp: Optional[datetime] = None
    last_verified_timestamp: Optional[datetime] = None
    data_provenance: dict[str, Any] = Field(default_factory=dict)
    raw: dict = Field(default_factory=dict)

    @model_validator(mode="after")
    def _fill_derived_fields(self) -> "NormalizedJob":
        if not self.job_url:
            raise ValueError("job_url is required")
        if not self.canonical_url:
            self.canonical_url = canonicalize_url(self.job_url)
        if not self.fingerprint:
            self.fingerprint = compute_fingerprint(
                self.company, self.title, self.location_text, self.posted_at
            )
        if self.description and len(self.description) > _MAX_TEXT:
            self.description = self.description[:_MAX_TEXT]
        if self.closing_at is None:
            self.closing_at = self.expires_at
        if self.expires_at is None:
            self.expires_at = self.closing_at
        city, country_name = split_location(self.location_text, self.country)
        if not self.city_name:
            self.city_name = city
        if not self.country_name:
            self.country_name = country_name
        if not self.role_family:
            self.role_family = classify_role_family(self.title, self.description)
        return self

    def dedupe_key(self) -> str:
        return self.fingerprint or self.canonical_url


def canonicalize_url(url: str) -> str:
    parts = urlsplit(url.strip())
    scheme = "https" if parts.scheme.lower() in ("http", "https", "") else parts.scheme.lower()
    query_items = [
        (k, v)
        for k, v in (item.split("=", 1) if "=" in item else (item, "") for item in parts.query.split("&") if item)
        if k.lower() not in TRACKING_PARAMS
    ]
    query = "&".join(f"{k}={v}" if v else k for k, v in sorted(query_items))
    return urlunsplit((scheme, parts.netloc.lower(), parts.path.rstrip("/") or "/", query, ""))


def compute_fingerprint(
    company: str, title: str, location: Optional[str], posted_at: Optional[datetime]
) -> str:
    date_part = posted_at.strftime("%Y-%m-%d") if posted_at else ""
    raw_key = "|".join(
        [
            re.sub(r"\s+", " ", (company or "").lower()).strip(),
            re.sub(r"\s+", " ", (title or "").lower()).strip(),
            re.sub(r"\s+", " ", (location or "").lower()).strip(),
            date_part,
        ]
    )
    return hashlib.sha256(raw_key.encode("utf-8")).hexdigest()


def is_direct_source(source: str) -> bool:
    return source.startswith("ats_") or source == "schema_jsonld"


def source_priority(source: str) -> int:
    if source in SOURCE_PRIORITY:
        return SOURCE_PRIORITY[source]
    if is_direct_source(source):
        return 25
    if source.startswith("public_"):
        return 10
    if source.startswith("jobspy_"):
        return 5
    if source.startswith("api_"):
        return 1
    return 0


def _as_datetime(value: Any) -> Optional[datetime]:
    if value is None or value == "":
        return None
    if isinstance(value, datetime):
        parsed = value
    else:
        text = str(value).strip().replace("Z", "+00:00")
        try:
            parsed = datetime.fromisoformat(text)
        except ValueError:
            return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc)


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
    """Single-line HTML-to-text for titles, company names and short labels.

    Descriptions keep their structure through
    :func:`backend.app.services.html_text.html_to_markdown` instead.
    """
    if value is None:
        return ""
    text = str(value)
    text = re.sub(r"(?is)<(script|style|head|noscript|template|svg)\b[^>]*>.*?</\1\s*>", " ", text)
    text = re.sub(r"(?s)<[^>]+>", " ", text)
    return re.sub(r"\s+", " ", html.unescape(text)).strip()


#: Conservative skill vocabulary for clean tagging of ingested postings.  The
#: matcher is word-bounded so ``R``/``Go``/``C`` do not match inside words.
SKILL_KEYWORDS: tuple[str, ...] = (
    "python",
    "java",
    "kotlin",
    "swift",
    "golang",
    "rust",
    "typescript",
    "javascript",
    "react",
    "next.js",
    "vue",
    "angular",
    "node.js",
    "django",
    "fastapi",
    "flask",
    "spring boot",
    "postgresql",
    "mysql",
    "mongodb",
    "redis",
    "kafka",
    "kubernetes",
    "docker",
    "terraform",
    "aws",
    "azure",
    "gcp",
    "graphql",
    "rest api",
    "machine learning",
    "pytorch",
    "tensorflow",
    "llm",
    "data engineering",
    "sql",
    "android",
    "ios",
    "devops",
    "sre",
    "security",
    "figma",
    "product design",
    "ux",
    "ci/cd",
)

_COUNTRY_ALIASES: dict[str, str] = {
    "united states": "US",
    "usa": "US",
    "u.s.": "US",
    "us": "US",
    "united kingdom": "GB",
    "uk": "GB",
    "england": "GB",
    "london": "GB",
    "canada": "CA",
    "germany": "DE",
    "berlin": "DE",
    "munich": "DE",
    "france": "FR",
    "paris": "FR",
    "netherlands": "NL",
    "amsterdam": "NL",
    "spain": "ES",
    "madrid": "ES",
    "barcelona": "ES",
    "portugal": "PT",
    "lisbon": "PT",
    "poland": "PL",
    "warsaw": "PL",
    "ireland": "IE",
    "dublin": "IE",
    "sweden": "SE",
    "stockholm": "SE",
    "switzerland": "CH",
    "zurich": "CH",
    "india": "IN",
    "bangalore": "IN",
    "bengaluru": "IN",
    "pakistan": "PK",
    "karachi": "PK",
    "lahore": "PK",
    "qatar": "QA",
    "doha": "QA",
    "united arab emirates": "AE",
    "uae": "AE",
    "dubai": "AE",
    "abu dhabi": "AE",
    "saudi arabia": "SA",
    "riyadh": "SA",
    "australia": "AU",
    "sydney": "AU",
    "melbourne": "AU",
    "new zealand": "NZ",
    "singapore": "SG",
    "japan": "JP",
    "tokyo": "JP",
    "brazil": "BR",
    "mexico": "MX",
    "argentina": "AR",
    "south africa": "ZA",
    "nigeria": "NG",
    "kenya": "KE",
    "egypt": "EG",
    "turkey": "TR",
    "israel": "IL",
    "remote": "",
    "worldwide": "",
    "anywhere": "",
}


def extract_skills(*values: Any, limit: int = 12) -> list[str]:
    """Word-bounded, deduplicated skill tags from text or board tag lists."""
    haystack_parts: list[str] = []
    for value in values:
        if value is None:
            continue
        if isinstance(value, (list, tuple, set)):
            haystack_parts.extend(str(item) for item in value if item)
        else:
            haystack_parts.append(str(value))
    haystack = " ".join(haystack_parts).lower()
    found: list[str] = []
    for skill in SKILL_KEYWORDS:
        pattern = r"(?<![a-z0-9])" + re.escape(skill) + r"(?![a-z0-9])"
        if re.search(pattern, haystack) and skill not in found:
            found.append(skill)
        if len(found) >= limit:
            break
    return found


def country_code(*values: Any) -> Optional[str]:
    """Best-effort ISO-3166 alpha-2 code from location/country text."""
    for value in values:
        text = str(value or "").strip()
        if not text:
            continue
        if len(text) == 2 and text.isalpha():
            return text.upper()
        lowered = text.lower()
        for alias, code in _COUNTRY_ALIASES.items():
            if re.search(r"(?<![a-z])" + re.escape(alias) + r"(?![a-z])", lowered):
                return code or None
    return None


def dedupe_jobs(jobs: Iterable[NormalizedJob]) -> list[NormalizedJob]:
    """Collapse mirrors of one posting, keeping the most direct source.

    When a direct source replaces a mirror, missing descriptive fields from the
    mirror (salary, description, dates) are carried over rather than lost.
    """
    chosen: dict[str, NormalizedJob] = {}
    for job in jobs:
        key = job.dedupe_key()
        current = chosen.get(key)
        if current is None:
            chosen[key] = job
            continue
        if source_priority(job.source) > source_priority(current.source):
            for field in (
                "description",
                "salary_min",
                "salary_max",
                "salary_currency",
                "posted_at",
                "expires_at",
                "closing_at",
                "location_text",
                "country",
                "country_name",
                "city_name",
                "role_family",
                "eligible_countries",
            ):
                if getattr(job, field) in (None, "", []) and getattr(current, field) not in (None, "", []):
                    setattr(job, field, getattr(current, field))
            chosen[key] = job
        else:
            for field in ("description", "salary_min", "salary_max", "salary_currency", "posted_at", "expires_at"):
                if getattr(current, field) in (None, "") and getattr(job, field) not in (None, ""):
                    setattr(current, field, getattr(job, field))
    return list(chosen.values())


# ---------------------------------------------------------------------------
# In-memory index (default for tests and single-process deployments)
# ---------------------------------------------------------------------------


class InMemoryJobIndex:
    """Thread-safe global catalog with fingerprint + canonical-URL dedup."""

    backend = "memory"

    def __init__(self) -> None:
        self._by_url: dict[str, NormalizedJob] = {}
        self._by_fingerprint: dict[str, str] = {}
        self._lock = threading.Lock()

    def upsert(self, jobs: Iterable[NormalizedJob]) -> int:
        added = 0
        for job in dedupe_jobs(jobs):
            with self._lock:
                existing_url = self._by_url.get(job.canonical_url)
                fp_url = self._by_fingerprint.get(job.fingerprint)
                if existing_url is not None:
                    if source_priority(job.source) >= source_priority(existing_url.source):
                        self._by_url[job.canonical_url] = job
                        self._by_fingerprint[job.fingerprint] = job.canonical_url
                    else:
                        self._merge_missing(existing_url, job)
                    continue
                if fp_url is not None and fp_url in self._by_url:
                    existing = self._by_url[fp_url]
                    if source_priority(job.source) > source_priority(existing.source):
                        del self._by_url[fp_url]
                        self._by_url[job.canonical_url] = job
                        self._by_fingerprint[job.fingerprint] = job.canonical_url
                        added += 1
                    else:
                        self._merge_missing(existing, job)
                    continue
                self._by_url[job.canonical_url] = job
                self._by_fingerprint[job.fingerprint] = job.canonical_url
                added += 1
        return added

    @staticmethod
    def _merge_missing(target: NormalizedJob, other: NormalizedJob) -> None:
        for field in ("description", "salary_min", "salary_max", "salary_currency", "posted_at", "expires_at"):
            if getattr(target, field) in (None, "") and getattr(other, field) not in (None, ""):
                setattr(target, field, getattr(other, field))

    def query(
        self,
        *,
        limit: int | None = 500,
        query: str = "",
        offset: int = 0,
        work_modes: Iterable[str] = (),
        employment_types: Iterable[str] = (),
        country: str | None = None,
        city: str | None = None,
    ) -> list[NormalizedJob]:
        wanted_modes = {str(m).strip().lower() for m in (work_modes or ()) if str(m).strip()}
        wanted_types = {str(t).strip().lower() for t in (employment_types or ()) if str(t).strip()}
        wanted_country = (country or "").strip().upper()
        wanted_city = (city or "").strip().lower()
        qterms = [t for t in str(query or "").lower().split() if t]
        with self._lock:
            rows = list(self._by_url.values())
        filtered: list[NormalizedJob] = []
        for job in rows:
            if getattr(job, "dead_at", None) is not None:
                continue
            wm = str(job.work_mode or "unknown").lower()
            et = str(job.employment_type or "unknown").lower()
            cc = str(job.country or "").upper()
            # GLOBAL_REMOTE is an unscoped remote partition, not a literal
            # country code: treat it like a missing country so the remote-scope
            # pass in ranking.py can decide coverage.
            if cc in {"GLOBAL_REMOTE", "WORLDWIDE"}:
                cc = ""
            if wanted_modes and wm not in wanted_modes and wm != "unknown":
                continue
            if wanted_types and et not in wanted_types and et != "unknown":
                continue
            if wanted_country:
                if cc:
                    if cc != wanted_country:
                        continue
                else:
                    # Remote rows with no country (incl. GLOBAL_REMOTE) survive
                    # this coarse filter: ranking.py's remote-scope pass decides
                    # them. Non-remote rows need a country-name location match.
                    if str(job.work_mode or "").lower() != "remote":
                        wanted_cname = country_name_for(wanted_country).lower()
                        loc_low = str(job.location_text or "").lower()
                        if not (wanted_cname and wanted_cname in loc_low):
                            continue
            if wanted_city and str(job.city_name or "").lower() != wanted_city:
                continue
            if qterms:
                haystack = " ".join(
                    str(job.title or ""),
                    str(job.company or ""),
                    str(job.description or ""),
                    str(job.location_text or ""),
                ).lower()
                if not all(term in haystack for term in qterms):
                    continue
            filtered.append(job)
        filtered.sort(key=lambda job: job.posted_at or datetime.min.replace(tzinfo=timezone.utc), reverse=True)
        start = max(0, int(offset or 0))
        if limit is None:
            return filtered[start:]
        return filtered[start : start + int(limit)]

    def count(
        self,
        *,
        query: str = "",
        work_modes: Iterable[str] = (),
        employment_types: Iterable[str] = (),
        country: str | None = None,
        city: str | None = None,
    ) -> int:
        wanted_modes = {str(m).strip().lower() for m in (work_modes or ()) if str(m).strip()}
        wanted_types = {str(t).strip().lower() for t in (employment_types or ()) if str(t).strip()}
        wanted_country = (country or "").strip().upper()
        wanted_city = (city or "").strip().lower()
        qterms = [t for t in str(query or "").lower().split() if t]
        with self._lock:
            rows = list(self._by_url.values())
        total = 0
        for job in rows:
            if getattr(job, "dead_at", None) is not None:
                continue
            wm = str(job.work_mode or "unknown").lower()
            et = str(job.employment_type or "unknown").lower()
            cc = str(job.country or "").upper()
            # GLOBAL_REMOTE is an unscoped remote partition, not a literal
            # country code: treat it like a missing country so the remote-scope
            # pass in ranking.py can decide coverage.
            if cc in {"GLOBAL_REMOTE", "WORLDWIDE"}:
                cc = ""
            if wanted_modes and wm not in wanted_modes and wm != "unknown":
                continue
            if wanted_types and et not in wanted_types and et != "unknown":
                continue
            if wanted_country:
                if cc:
                    if cc != wanted_country:
                        continue
                else:
                    # Remote rows with no country (incl. GLOBAL_REMOTE) survive
                    # this coarse filter: ranking.py's remote-scope pass decides
                    # them. Non-remote rows need a country-name location match.
                    if str(job.work_mode or "").lower() != "remote":
                        wanted_cname = country_name_for(wanted_country).lower()
                        loc_low = str(job.location_text or "").lower()
                        if not (wanted_cname and wanted_cname in loc_low):
                            continue
            if wanted_city and str(job.city_name or "").lower() != wanted_city:
                continue
            if qterms:
                haystack = " ".join(
                    str(job.title or ""),
                    str(job.company or ""),
                    str(job.description or ""),
                    str(job.location_text or ""),
                ).lower()
                if not all(term in haystack for term in qterms):
                    continue
            total += 1
        return total

    def clear(self) -> None:
        with self._lock:
            self._by_url.clear()
            self._by_fingerprint.clear()

    # ------------------------------------------------------------------
    # Expiry / dead-posting sweeps (P1-1)
    # ------------------------------------------------------------------

    def _now(self, now=None):
        from datetime import datetime, timezone

        return now or datetime.now(timezone.utc)

    def sweep_expired(self, now=None) -> int:
        cutoff = self._now(now)
        changed = 0
        with self._lock:
            for job in list(self._by_url.values()):
                deadline = getattr(job, "expires_at", None) or getattr(job, "closing_at", None)
                if deadline is not None and deadline < cutoff and getattr(job, "dead_at", None) is None:
                    job.dead_at = cutoff
                    changed += 1
        return changed

    def mark_expired(self, now=None) -> int:
        return self.sweep_expired(now=now)

    def expire_stale(self, now=None, max_age_days: int = 90) -> int:
        cutoff = self._now(now)
        changed = 0
        with self._lock:
            for job in list(self._by_url.values()):
                last_seen = getattr(job, "last_seen_at", None)
                deadline = last_seen
                if deadline is None:
                    deadline = getattr(job, "posted_at", None)
                if deadline is not None and (cutoff - deadline).days >= max_age_days and getattr(job, "dead_at", None) is None:
                    job.dead_at = cutoff
                    changed += 1
        return changed

    def sweep_dead(self, now=None) -> int:
        return self.sweep_expired(now=now)

    def mark_dead(self, *, canonical_url=None, fingerprint=None, job_url=None) -> bool:
        with self._lock:
            target = None
            if canonical_url and canonical_url in self._by_url:
                target = self._by_url[canonical_url]
            elif fingerprint:
                url = self._by_fingerprint.get(fingerprint)
                if url and url in self._by_url:
                    target = self._by_url[url]
            elif job_url:
                for job in self._by_url.values():
                    if str(getattr(job, "job_url", "")) == str(job_url):
                        target = job
                        break
            if target is None:
                return False
            if getattr(target, "dead_at", None) is None:
                from datetime import datetime, timezone

                target.dead_at = datetime.now(timezone.utc)
            return True

    def mark_dead_jobs(self, *args, **kwargs) -> int:
        # Convenience: mark every job whose expires_at is in the past.
        return self.sweep_expired()


# ---------------------------------------------------------------------------
# Postgres-backed index (shared catalog, no RLS)
# ---------------------------------------------------------------------------

_COLUMNS = (
    "source",
    "source_job_id",
    "title",
    "company",
    "location_text",
    "country",
    "work_mode",
    "employment_type",
    "eligible_countries",
    "salary_min",
    "salary_max",
    "salary_currency",
    "description",
    "posted_at",
    "expires_at",
    "dead_at",
    "country_name",
    "city_name",
    "role_family",
    "closing_at",
    "job_url",
    "canonical_url",
    "fingerprint",
    "raw",
)


class PostgresJobIndex:
    backend = "postgres"

    def __init__(self, dsn: str) -> None:
        self.dsn = dsn
        self._schema_ready = False
        self._schema_lock = threading.Lock()

    def _connect(self):
        import psycopg  # type: ignore[import-not-found]  # lazy, optional

        return psycopg.connect(self.dsn, autocommit=True, connect_timeout=15)

    def init_schema(self) -> None:
        with self._schema_lock:
            if self._schema_ready:
                return
            from ..db import JOB_INDEX_SCHEMA_SQL

            with self._connect() as conn:
                conn.execute(JOB_INDEX_SCHEMA_SQL)
            self._schema_ready = True

    #: Rows per batch for batched upserts (kept between 250 and 500).
    BATCH_SIZE = 400

    def upsert(self, jobs: Iterable[NormalizedJob]) -> int:
        self.init_schema()
        deduped = dedupe_jobs(jobs)
        if not deduped:
            return 0

        columns = ", ".join(_COLUMNS)
        placeholders = ", ".join(["%s"] * len(_COLUMNS))
        updates = ", ".join(
            f"{column} = EXCLUDED.{column}"
            for column in _COLUMNS
            if column not in {"canonical_url"}
        )
        sql = (
            f"INSERT INTO job_index ({columns}) VALUES ({placeholders}) "
            f"ON CONFLICT (canonical_url) DO UPDATE SET {updates}, last_seen_at = now() "
            "WHERE job_index.source IS NULL OR EXCLUDED.source IS NULL "
            "OR job_index.source = EXCLUDED.source "
            "OR (job_index.source LIKE 'jobspy%%' OR job_index.source LIKE 'api_%%' "
            "OR job_index.source LIKE 'public_%%' "
            "OR (job_index.source = 'schema_jsonld' AND EXCLUDED.source LIKE 'ats_%%'))"
        )
        delete_sql = (
            "DELETE FROM job_index WHERE fingerprint = %s AND canonical_url <> %s "
            "AND (source LIKE 'jobspy_%%' OR source LIKE 'api_%%' "
            "OR source LIKE 'public_%%' OR source = 'schema_jsonld')"
        )

        added = 0
        batch_size = self.BATCH_SIZE
        with self._connect() as conn:
            cur = conn.cursor() if hasattr(conn, "cursor") else conn
            try:
                cursor = cur() if callable(cur) else cur
            except Exception:  # noqa: BLE001
                cursor = cur
            for start in range(0, len(deduped), batch_size):
                batch = deduped[start : start + batch_size]
                # Batched direct-source fingerprint cleanup: mirrors (and the
                # weaker schema_jsonld row) are removed in one executemany call
                # instead of one round-trip per posting.
                direct_jobs = [job for job in batch if is_direct_source(job.source)]
                if direct_jobs:
                    if hasattr(cursor, "executemany"):
                        cursor.executemany(
                            delete_sql,
                            [(job.fingerprint, job.canonical_url) for job in direct_jobs],
                        )
                    else:
                        for job in direct_jobs:
                            cursor.execute(delete_sql, (job.fingerprint, job.canonical_url))
                # Batched upsert.
                values_batch = []
                for job in batch:
                    payload = job.model_dump()
                    payload["eligible_countries"] = list(job.eligible_countries)
                    payload["raw"] = json.dumps(job.raw or {}, default=str)
                    values_batch.append([payload.get(column) for column in _COLUMNS])
                if hasattr(cursor, "executemany"):
                    cursor.executemany(sql, values_batch)
                else:
                    for values in values_batch:
                        cursor.execute(sql, values)
                rowcount = getattr(cursor, "rowcount", None)
                if rowcount is None or rowcount < 0:
                    added += len(values_batch)
                else:
                    added += int(rowcount)
                if hasattr(conn, "commit"):
                    conn.commit()
        return added

    def query(
        self,
        *,
        limit: int | None = 500,
        query: str = "",
        offset: int = 0,
        work_modes: Iterable[str] = (),
        employment_types: Iterable[str] = (),
        country: str | None = None,
        city: str | None = None,
    ) -> list[NormalizedJob]:
        self.init_schema()
        conditions = ["dead_at IS NULL"]
        params: list[Any] = []
        q = (query or "").strip()
        if q:
            conditions.append("search_tsv @@ plainto_tsquery('simple', %s)")
            params.append(q)
        wm_list = [str(m).strip().lower() for m in (work_modes or ()) if str(m).strip()]
        if wm_list:
            conditions.append("(work_mode = ANY(%s) OR work_mode IS NULL OR work_mode = 'unknown')")
            params.append(wm_list)
        et_list = [str(t).strip().lower() for t in (employment_types or ()) if str(t).strip()]
        if et_list:
            conditions.append("(employment_type = ANY(%s) OR employment_type IS NULL OR employment_type = 'unknown')")
            params.append(et_list)
        cc = (country or "").strip().upper()
        if cc:
            cname = country_name_for(cc).strip().lower()
            if cname:
                # Remote rows with no country survive this coarse filter: the
                # precise remote-scope pass in ranking.py decides them. Without
                # this, a country filter dropped every worldwide-remote job.
                conditions.append(
                    "(upper(coalesce(country, '')) = %s OR lower(coalesce(country_name, '')) = %s "
                    "OR lower(coalesce(location_text, '')) LIKE %s "
                    "OR (lower(coalesce(work_mode, '')) = 'remote' AND (coalesce(country, '') = '' OR upper(coalesce(country, '')) IN ('GLOBAL_REMOTE', 'WORLDWIDE'))))"
                )
                params.extend([cc, cname, f"%{cname}%"])
            else:
                conditions.append("upper(coalesce(country, '')) = %s")
                params.append(cc)
        city_text = (city or "").strip().lower()
        if city_text:
            conditions.append("lower(coalesce(city_name, '')) = %s")
            params.append(city_text)
        where = " AND ".join(conditions)
        base_sql = (
            "SELECT canonical_url, fingerprint, source, source_job_id, title, company, "
            "location_text, country, work_mode, employment_type, eligible_countries, "
            "salary_min, salary_max, salary_currency, description, posted_at, expires_at, "
            "country_name, city_name, role_family, closing_at, "
            "job_url, raw, first_seen_at, last_seen_at "
            f"FROM job_index WHERE {where} "
        )
        order_sql = (
            "ORDER BY (search_tsv @@ plainto_tsquery('simple', %s)) DESC NULLS LAST, "
            "last_seen_at DESC NULLS LAST "
        )
        # plainto_tsquery param for ordering even when q empty (use empty string)
        order_params = [q or ""]
        if limit is None:
            sql = base_sql + order_sql + "OFFSET %s"
            params = params + order_params + [max(0, int(offset or 0))]
        else:
            sql = base_sql + order_sql + "LIMIT %s OFFSET %s"
            params = params + order_params + [int(limit), max(0, int(offset or 0))]
        with self._connect() as conn:
            cursor = conn.execute(sql, params)
            rows = cursor.fetchall()
            names = [description.name for description in cursor.description or []]
        return [self._row_to_job(dict(zip(names, row))) for row in rows]

    def count(
        self,
        *,
        query: str = "",
        work_modes: Iterable[str] = (),
        employment_types: Iterable[str] = (),
        country: str | None = None,
        city: str | None = None,
    ) -> int:
        self.init_schema()
        conditions = ["dead_at IS NULL"]
        params: list[Any] = []
        q = (query or "").strip()
        if q:
            conditions.append("search_tsv @@ plainto_tsquery('simple', %s)")
            params.append(q)
        wm_list = [str(m).strip().lower() for m in (work_modes or ()) if str(m).strip()]
        if wm_list:
            conditions.append("(work_mode = ANY(%s) OR work_mode IS NULL OR work_mode = 'unknown')")
            params.append(wm_list)
        et_list = [str(t).strip().lower() for t in (employment_types or ()) if str(t).strip()]
        if et_list:
            conditions.append("(employment_type = ANY(%s) OR employment_type IS NULL OR employment_type = 'unknown')")
            params.append(et_list)
        cc = (country or "").strip().upper()
        if cc:
            cname = country_name_for(cc).strip().lower()
            if cname:
                # Remote rows with no country survive this coarse filter: the
                # precise remote-scope pass in ranking.py decides them. Without
                # this, a country filter dropped every worldwide-remote job.
                conditions.append(
                    "(upper(coalesce(country, '')) = %s OR lower(coalesce(country_name, '')) = %s "
                    "OR lower(coalesce(location_text, '')) LIKE %s "
                    "OR (lower(coalesce(work_mode, '')) = 'remote' AND (coalesce(country, '') = '' OR upper(coalesce(country, '')) IN ('GLOBAL_REMOTE', 'WORLDWIDE'))))"
                )
                params.extend([cc, cname, f"%{cname}%"])
            else:
                conditions.append("upper(coalesce(country, '')) = %s")
                params.append(cc)
        city_text = (city or "").strip().lower()
        if city_text:
            conditions.append("lower(coalesce(city_name, '')) = %s")
            params.append(city_text)
        where = " AND ".join(conditions)
        sql = f"SELECT count(*) FROM job_index WHERE {where}"
        with self._connect() as conn:
            row = conn.execute(sql, params).fetchone()
        return int(row[0]) if row else 0

    @staticmethod
    def _row_to_job(row: Mapping[str, Any]) -> NormalizedJob:
        data = dict(row)
        data.pop("first_seen_at", None)
        data.pop("last_seen_at", None)
        data["eligible_countries"] = list(data.get("eligible_countries") or [])
        if isinstance(data.get("raw"), str):
            try:
                data["raw"] = json.loads(data["raw"])
            except ValueError:
                data["raw"] = {}
        for field in ("salary_min", "salary_max"):
            if data.get(field) is not None:
                data[field] = str(data[field])
        return NormalizedJob(**data)

    def count(self) -> int:
        self.init_schema()
        with self._connect() as conn:
            row = conn.execute("SELECT count(*) FROM job_index WHERE dead_at IS NULL").fetchone()
        return int(row[0]) if row else 0

    def sweep_expired(self, now=None) -> int:  # pragma: no cover - requires Postgres
        self.init_schema()
        with self._connect() as conn:
            result = conn.execute(
                "UPDATE job_index SET dead_at = now() "
                "WHERE dead_at IS NULL AND ("
                "(expires_at IS NOT NULL AND expires_at < now()) "
                "OR (closing_at IS NOT NULL AND closing_at < now())"
                ")"
            )
            return int(getattr(result, "rowcount", 0) or 0)

    def mark_expired(self, now=None) -> int:  # pragma: no cover
        return self.sweep_expired(now=now)

    def sweep_dead(self, now=None) -> int:  # pragma: no cover
        return self.sweep_expired(now=now)

    def expire_stale(self, now=None, max_age_days: int = 90) -> int:  # pragma: no cover
        self.init_schema()
        with self._connect() as conn:
            result = conn.execute(
                "UPDATE job_index SET dead_at = now() "
                "WHERE dead_at IS NULL AND last_seen_at IS NOT NULL "
                "AND last_seen_at < now() - (%s || ' days')::interval",
                (str(int(max_age_days)),),
            )
            return int(getattr(result, "rowcount", 0) or 0)

    def mark_dead(self, *, canonical_url=None, fingerprint=None, job_url=None) -> bool:  # pragma: no cover
        self.init_schema()
        with self._connect() as conn:
            if canonical_url:
                result = conn.execute(
                    "UPDATE job_index SET dead_at = now() WHERE canonical_url = %s AND dead_at IS NULL",
                    (str(canonical_url),),
                )
            elif fingerprint:
                result = conn.execute(
                    "UPDATE job_index SET dead_at = now() WHERE fingerprint = %s AND dead_at IS NULL",
                    (str(fingerprint),),
                )
            elif job_url:
                result = conn.execute(
                    "UPDATE job_index SET dead_at = now() WHERE job_url = %s AND dead_at IS NULL",
                    (str(job_url),),
                )
            else:
                return False
            return bool(getattr(result, "rowcount", 0))

    def mark_dead_jobs(self, *args, **kwargs) -> int:  # pragma: no cover
        return self.sweep_expired()

    def clear(self) -> None:  # pragma: no cover - destructive, tests only
        self.init_schema()
        with self._connect() as conn:
            conn.execute("DELETE FROM job_index")


_INDEX: InMemoryJobIndex | PostgresJobIndex | None = None
_INDEX_LOCK = threading.Lock()


def create_job_index() -> InMemoryJobIndex | PostgresJobIndex:
    if os.environ.get("USE_POSTGRES_JOB_INDEX", "0").strip() != "1":
        return InMemoryJobIndex()
    dsn = (os.environ.get("DATABASE_URL") or os.environ.get("NEON_DATABASE_URL") or "").strip()
    if dsn.startswith(("postgres://", "postgresql://")):
        try:
            index = PostgresJobIndex(dsn)
            index.init_schema()
            return index
        except Exception as exc:  # noqa: BLE001 - fall back rather than break search
            logger.warning("job_index_postgres_unavailable: %s", type(exc).__name__)
    return InMemoryJobIndex()


def get_job_index() -> InMemoryJobIndex | PostgresJobIndex:
    global _INDEX
    if _INDEX is None:
        with _INDEX_LOCK:
            if _INDEX is None:
                _INDEX = create_job_index()
    return _INDEX


def reset_job_index() -> None:
    """Test hook: forget the process-wide index."""
    global _INDEX
    with _INDEX_LOCK:
        _INDEX = None
