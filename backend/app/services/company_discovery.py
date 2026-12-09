"""Dynamic company discovery from published online sources.

No static company list is used.  For a user-selected country/city the module
merges four evidence sources:

* **Wikidata SPARQL** – companies with a headquarters or country statement.
* **GLEIF public API** – legal entities registered in the country.
* **The shared ``job_index``** – employers that already posted in that market.
* **ATS / careers probing** – Greenhouse, Lever, Ashby, Workable,
  SmartRecruiters and Recruitee boards plus Schema.org ``JobPosting`` JSON-LD on
  the employer's own ``/careers`` page.

Results are cached in ``company_registry`` for seven days and every crawled
posting is upserted into ``job_index``.  All HTTP is bounded and best-effort: a
dead source is logged by exception type and never breaks a search request.
"""

from __future__ import annotations

import logging
import os
import re
import threading
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any, Iterable, Mapping
from urllib.parse import quote

from .job_index import (
    NormalizedJob,
    classify_role_family,
    get_job_index,
    split_location,
)

logger = logging.getLogger(__name__)

WIKIDATA_ENDPOINT = "https://query.wikidata.org/sparql"
GLEIF_ENDPOINT = "https://api.gleif.org/api/v1/lei-records"
FRESH_DAYS = 7
PROBE_PROVIDERS = ("greenhouse", "lever", "ashby", "workable", "smartrecruiters", "recruitee")
_LEGAL_SUFFIX = re.compile(
    r"\b(inc|llc|ltd|limited|plc|gmbh|ag|sa|sarl|bv|nv|pvt|private|corp|corporation|co|company|group|holdings)\b",
    re.I,
)


@dataclass
class CompanyCandidate:
    company_name: str
    normalized_name: str
    country_code: str = ""
    country_name: str = ""
    city_name: str = ""
    website_url: str = ""
    career_url: str = ""
    ats_provider: str = ""
    ats_slug: str = ""
    discovery_source: str = ""
    last_crawled_at: datetime | None = None
    last_job_count: int = 0
    jobs: list[NormalizedJob] = field(default_factory=list)

    def as_dict(self) -> dict[str, Any]:
        return {
            "company_name": self.company_name,
            "normalized_name": self.normalized_name,
            "country_code": self.country_code,
            "country_name": self.country_name,
            "city_name": self.city_name,
            "website_url": self.website_url,
            "career_url": self.career_url,
            "ats_provider": self.ats_provider,
            "ats_slug": self.ats_slug,
            "discovery_source": self.discovery_source,
            "last_crawled_at": self.last_crawled_at.isoformat() if self.last_crawled_at else None,
            "last_job_count": self.last_job_count,
        }


def normalize_company_name(name: str) -> str:
    """Lowercase, strip legal suffixes and punctuation for stable dedupe."""
    text = _LEGAL_SUFFIX.sub(" ", str(name or ""))
    return re.sub(r"[^a-z0-9]+", "", text.lower())


def _http_json(url: str, *, params: Mapping[str, Any] | None = None, accept: str = "application/json") -> Any:
    import httpx  # lazy: module import stays network-free

    response = httpx.get(
        url,
        params=dict(params or {}),
        timeout=8.0,
        follow_redirects=True,
        headers={"Accept": accept, "User-Agent": "applyallai-company-discovery/1.0"},
    )
    response.raise_for_status()
    if "json" in (response.headers.get("content-type") or ""):
        return response.json()
    return response.text


def _post_form_json(url: str, data: Mapping[str, Any]) -> Any:
    import httpx

    response = httpx.post(
        url,
        data=dict(data),
        timeout=12.0,
        follow_redirects=True,
        headers={
            "Accept": "application/sparql-results+json",
            "User-Agent": "applyallai-company-discovery/1.0",
        },
    )
    response.raise_for_status()
    return response.json()


# ---------------------------------------------------------------------------
# Online public sources
# ---------------------------------------------------------------------------


def wikidata_companies(country_name: str, city_name: str, *, limit: int = 40) -> list[CompanyCandidate]:
    """SPARQL: businesses whose HQ city or country statement matches."""
    country = (country_name or "").strip()
    city = (city_name or "").strip()
    if not country and not city:
        return []
    if city:
        location_clause = (
            f'?company wdt:P159 ?place . ?place rdfs:label ?placeLabel . '
            f'FILTER(LANG(?placeLabel) = "en") '
            f'FILTER(CONTAINS(LCASE(?placeLabel), LCASE("{city}"))) '
        )
    else:
        location_clause = (
            f'?company wdt:P17 ?place . ?place rdfs:label ?placeLabel . '
            f'FILTER(LANG(?placeLabel) = "en") '
            f'FILTER(LCASE(?placeLabel) = LCASE("{country}")) '
        )
    query = (
        "SELECT DISTINCT ?company ?companyLabel ?website WHERE { "
        "?company wdt:P31/wdt:P279* wd:Q4830453 . "
        f"{location_clause}"
        "OPTIONAL { ?company wdt:P856 ?website } "
        'SERVICE wikibase:label { bd:serviceParam wikibase:language "en". } '
        f"}} LIMIT {max(1, min(int(limit), 100))}"
    )
    try:
        payload = _post_form_json(WIKIDATA_ENDPOINT, {"query": query, "format": "json"})
    except Exception as exc:  # noqa: BLE001 - one source down must not fail discovery
        logger.warning("wikidata_discovery_failed error=%s", type(exc).__name__)
        return []
    rows = ((payload or {}).get("results") or {}).get("bindings") or []
    out: list[CompanyCandidate] = []
    for row in rows if isinstance(rows, list) else []:
        name = str(((row.get("companyLabel") or {}).get("value")) or "").strip()
        if not name:
            continue
        website = str(((row.get("website") or {}).get("value")) or "").strip()
        out.append(
            CompanyCandidate(
                company_name=name,
                normalized_name=normalize_company_name(name),
                country_name=country,
                city_name=city,
                website_url=website,
                discovery_source="wikidata",
            )
        )
    return out


def gleif_companies(country_code: str, country_name: str, city_name: str, *, limit: int = 40) -> list[CompanyCandidate]:
    """GLEIF legal entities registered in the country (official public API)."""
    code = (country_code or "").strip().upper()
    if not code:
        return []
    try:
        payload = _http_json(
            GLEIF_ENDPOINT,
            params={
                "filter[entity.legalAddress.country]": code,
                "page[size]": max(1, min(int(limit), 100)),
            },
        )
    except Exception as exc:  # noqa: BLE001 - rate limits are expected
        logger.warning("gleif_discovery_failed error=%s", type(exc).__name__)
        return []
    rows = (payload or {}).get("data") or []
    out: list[CompanyCandidate] = []
    for row in rows if isinstance(rows, list) else []:
        entity = ((row.get("attributes") or {}).get("entity") or {})
        name = str(((entity.get("legalName") or {}).get("name")) or "").strip()
        address = entity.get("legalAddress") or {}
        city = str(address.get("city") or "").strip()
        if not name:
            continue
        if city_name and city and city.lower() != city_name.strip().lower():
            continue
        out.append(
            CompanyCandidate(
                company_name=name,
                normalized_name=normalize_company_name(name),
                country_code=code,
                country_name=country_name,
                city_name=city or city_name,
                discovery_source="gleif",
            )
        )
    return out


def index_employers(country_code: str, city_name: str, *, limit: int = 40) -> list[CompanyCandidate]:
    """Employers already present in the shared catalog for this market."""
    index = get_job_index()
    try:
        jobs = index.query(limit=400, country=country_code or None, city=city_name or None)
    except TypeError:  # older index without city support
        jobs = index.query(limit=400, country=country_code or None)
    seen: dict[str, CompanyCandidate] = {}
    for job in jobs:
        name = str(job.company or "").strip()
        if not name or name.lower().startswith("unspecified"):
            continue
        key = normalize_company_name(name)
        if not key or key in seen:
            continue
        seen[key] = CompanyCandidate(
            company_name=name,
            normalized_name=key,
            country_code=str(job.country or country_code or ""),
            country_name=str(job.country_name or ""),
            city_name=str(job.city_name or city_name or ""),
            website_url=str(job.raw.get("website") or "") if isinstance(job.raw, Mapping) else "",
            discovery_source="job_index",
        )
        if len(seen) >= max(1, int(limit)):
            break
    return list(seen.values())


# ---------------------------------------------------------------------------
# Registry cache
# ---------------------------------------------------------------------------


class CompanyRegistry:
    """Seven-day cache of discovered companies (Postgres or in-memory)."""

    def __init__(self) -> None:
        self._rows: dict[tuple[str, str, str], CompanyCandidate] = {}
        self._lock = threading.Lock()
        self._schema_ready = False

    @staticmethod
    def _dsn() -> str:
        dsn = os.environ.get("DATABASE_URL", "").strip()
        return dsn if dsn.startswith(("postgres://", "postgresql://")) else ""

    def _connect(self):  # pragma: no cover - requires Postgres
        import psycopg

        return psycopg.connect(self._dsn(), autocommit=True, connect_timeout=10)

    def _ensure_schema(self) -> None:  # pragma: no cover - requires Postgres
        if self._schema_ready or not self._dsn():
            return
        from ..db import JOB_INDEX_SCHEMA_SQL

        with self._connect() as conn:
            conn.execute(JOB_INDEX_SCHEMA_SQL)
        self._schema_ready = True

    def get(self, country_code: str, city_name: str, *, fresh_days: int = FRESH_DAYS) -> list[CompanyCandidate]:
        code = (country_code or "").upper()
        city = (city_name or "").strip().lower()
        if self._dsn():
            return self._get_postgres(code, city, fresh_days)
        cutoff = time.time() - fresh_days * 86400
        with self._lock:
            return [
                row
                for (row_code, row_city, _), row in self._rows.items()
                if row_code == code
                and row_city == city
                and (row.last_crawled_at is None or row.last_crawled_at.timestamp() >= cutoff)
            ]

    def _get_postgres(self, code: str, city: str, fresh_days: int) -> list[CompanyCandidate]:  # pragma: no cover
        try:
            self._ensure_schema()
            with self._connect() as conn:
                rows = conn.execute(
                    "SELECT company_name, normalized_name, country_code, country_name, city_name, "
                    "website_url, career_url, ats_provider, ats_slug, discovery_source, "
                    "last_crawled_at, last_job_count FROM company_registry "
                    "WHERE upper(coalesce(country_code, '')) = %s "
                    "AND lower(coalesce(city_name, '')) = %s "
                    "AND (last_crawled_at IS NULL OR last_crawled_at >= now() - (%s || ' days')::interval) "
                    "ORDER BY last_job_count DESC LIMIT 200",
                    (code, city, str(int(fresh_days))),
                ).fetchall()
            return [self._row(row) for row in rows]
        except Exception as exc:  # noqa: BLE001 - fall back to live discovery
            logger.warning("company_registry_read_failed error=%s", type(exc).__name__)
            return []

    @staticmethod
    def _row(row: Iterable[Any]) -> CompanyCandidate:
        values = list(row)
        return CompanyCandidate(
            company_name=str(values[0] or ""),
            normalized_name=str(values[1] or ""),
            country_code=str(values[2] or ""),
            country_name=str(values[3] or ""),
            city_name=str(values[4] or ""),
            website_url=str(values[5] or ""),
            career_url=str(values[6] or ""),
            ats_provider=str(values[7] or ""),
            ats_slug=str(values[8] or ""),
            discovery_source=str(values[9] or ""),
            last_crawled_at=values[10] if isinstance(values[10], datetime) else None,
            last_job_count=int(values[11] or 0),
        )

    def upsert(self, companies: Iterable[CompanyCandidate]) -> int:
        rows = list(companies)
        if not rows:
            return 0
        if self._dsn():
            return self._upsert_postgres(rows)
        with self._lock:
            for row in rows:
                self._rows[(row.country_code.upper(), row.city_name.lower(), row.normalized_name)] = row
        return len(rows)

    def _upsert_postgres(self, rows: list[CompanyCandidate]) -> int:  # pragma: no cover
        try:
            self._ensure_schema()
            with self._connect() as conn:
                for row in rows:
                    conn.execute(
                        "INSERT INTO company_registry (company_name, normalized_name, country_code, "
                        "country_name, city_name, website_url, career_url, ats_provider, ats_slug, "
                        "discovery_source, last_crawled_at, last_job_count) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,now(),%s) "
                        "ON CONFLICT (normalized_name, country_code, city_name) DO UPDATE SET "
                        "company_name = EXCLUDED.company_name, website_url = EXCLUDED.website_url, "
                        "career_url = EXCLUDED.career_url, ats_provider = EXCLUDED.ats_provider, "
                        "ats_slug = EXCLUDED.ats_slug, discovery_source = EXCLUDED.discovery_source, "
                        "last_crawled_at = now(), last_job_count = EXCLUDED.last_job_count, "
                        "updated_at = now()",
                        (
                            row.company_name,
                            row.normalized_name,
                            row.country_code or None,
                            row.country_name or None,
                            row.city_name or None,
                            row.website_url or None,
                            row.career_url or None,
                            row.ats_provider or None,
                            row.ats_slug or None,
                            row.discovery_source or None,
                            row.last_job_count,
                        ),
                    )
            return len(rows)
        except Exception as exc:  # noqa: BLE001 - never fail discovery on cache write
            logger.warning("company_registry_write_failed error=%s", type(exc).__name__)
            return 0


_REGISTRY = CompanyRegistry()


def get_company_registry() -> CompanyRegistry:
    return _REGISTRY


# ---------------------------------------------------------------------------
# ATS + careers probing
# ---------------------------------------------------------------------------


def _slug_variants(name: str) -> list[str]:
    base = _LEGAL_SUFFIX.sub(" ", str(name or "")).strip().lower()
    compact = re.sub(r"[^a-z0-9]+", "", base)
    hyphen = re.sub(r"[^a-z0-9]+", "-", base).strip("-")
    first = hyphen.split("-")[0] if hyphen else ""
    variants = [compact, hyphen, first]
    return [value for index, value in enumerate(variants) if value and value not in variants[:index]]


def probe_ats(candidates: list[CompanyCandidate], *, max_companies: int = 12) -> list[NormalizedJob]:
    """Probe public ATS boards for real company slugs, bounded and concurrent."""
    from .engines.ats_engine import fetch_board

    probes: list[tuple[CompanyCandidate, str, str]] = []
    for candidate in candidates[: max(1, int(max_companies))]:
        for slug in _slug_variants(candidate.company_name)[:2]:
            for provider in ("greenhouse", "lever", "ashby"):
                probes.append((candidate, provider, slug))
    jobs: list[NormalizedJob] = []
    if not probes:
        return jobs

    def _probe(item: tuple[CompanyCandidate, str, str]) -> tuple[CompanyCandidate, str, str, list[NormalizedJob]]:
        candidate, provider, slug = item
        try:
            return candidate, provider, slug, fetch_board(provider, slug)
        except Exception:  # noqa: BLE001 - most guesses miss
            return candidate, provider, slug, []

    with ThreadPoolExecutor(max_workers=8, thread_name_prefix="ats-probe") as pool:
        futures = [pool.submit(_probe, item) for item in probes]
        for future in as_completed(futures):
            candidate, provider, slug, found = future.result()
            if not found:
                continue
            candidate.ats_provider = provider
            candidate.ats_slug = slug
            candidate.discovery_source = f"{candidate.discovery_source or 'probe'}+ats"
            candidate.last_job_count = len(found)
            jobs.extend(found)
    return jobs


def crawl_company_careers(candidates: list[CompanyCandidate], *, max_sites: int = 8) -> list[NormalizedJob]:
    """Crawl each employer's own careers/sitemap for Schema.org JobPosting."""
    from .engines.web_crawler_engine import crawl_site

    sites: list[CompanyCandidate] = []
    for candidate in candidates:
        url = candidate.career_url or candidate.website_url
        if not url:
            continue
        if not candidate.career_url and candidate.website_url:
            url = candidate.website_url.rstrip("/") + "/careers"
            candidate.career_url = url
        sites.append(candidate)
        if len(sites) >= max(1, int(max_sites)):
            break
    jobs: list[NormalizedJob] = []
    for candidate in sites:
        try:
            found, _failures = crawl_site(candidate.career_url, max_job_pages=12)
        except Exception as exc:  # noqa: BLE001 - a dead careers page is expected
            logger.debug("careers_crawl_failed error=%s", type(exc).__name__)
            continue
        if found:
            candidate.last_job_count = len(found)
            candidate.discovery_source = f"{candidate.discovery_source or 'careers'}+jsonld"
            jobs.extend(found)
    return jobs


# ---------------------------------------------------------------------------
# Public entry point
# ---------------------------------------------------------------------------


def _dedupe(candidates: Iterable[CompanyCandidate]) -> list[CompanyCandidate]:
    merged: dict[str, CompanyCandidate] = {}
    for candidate in candidates:
        key = candidate.normalized_name or normalize_company_name(candidate.company_name)
        if not key:
            continue
        candidate.normalized_name = key
        existing = merged.get(key)
        if existing is None:
            merged[key] = candidate
            continue
        existing.website_url = existing.website_url or candidate.website_url
        existing.career_url = existing.career_url or candidate.career_url
        existing.city_name = existing.city_name or candidate.city_name
        existing.country_name = existing.country_name or candidate.country_name
        if candidate.discovery_source and candidate.discovery_source not in existing.discovery_source:
            existing.discovery_source = f"{existing.discovery_source}+{candidate.discovery_source}".strip("+")
    return list(merged.values())


def discover_companies_for_location(
    country_name: str,
    city_name: str,
    *,
    country_code: str = "",
    limit: int = 40,
    crawl: bool = True,
) -> list[dict[str, Any]]:
    """Return real published companies for a market and fill the catalog."""
    code = (country_code or "").strip().upper()
    city = (city_name or "").strip()
    country = (country_name or "").strip()
    if not code and country:
        from .job_index import country_code as to_code

        code = to_code(country) or ""

    registry = get_company_registry()
    cached = registry.get(code, city)
    if cached:
        return [row.as_dict() for row in sorted(cached, key=lambda row: row.last_job_count, reverse=True)[:limit]]

    candidates = _dedupe(
        [
            *wikidata_companies(country, city, limit=limit),
            *gleif_companies(code, country, city, limit=limit),
            *index_employers(code, city, limit=limit),
        ]
    )
    for candidate in candidates:
        candidate.country_code = candidate.country_code or code
        candidate.country_name = candidate.country_name or country
        candidate.city_name = candidate.city_name or city

    jobs: list[NormalizedJob] = []
    if crawl and candidates:
        jobs.extend(probe_ats(candidates))
        jobs.extend(crawl_company_careers(candidates))

    now = datetime.now(timezone.utc)
    for candidate in candidates:
        candidate.last_crawled_at = now
    registry.upsert(candidates)

    jobs = [
        job
        for job in jobs
        if (
            not city
            or city.lower() in str(job.location_text or "").lower()
            or str(job.city_name or "").lower() == city.lower()
        )
    ]
    for job in jobs:
        if not job.country:
            job.country = code or None
        if not job.city_name:
            parsed_city, parsed_country = split_location(job.location_text, job.country)
            job.city_name = parsed_city or city
            job.country_name = job.country_name or parsed_country or country
        if not job.role_family:
            job.role_family = classify_role_family(job.title, job.description)
    if jobs:
        try:
            get_job_index().upsert(jobs)
        except Exception as exc:  # noqa: BLE001 - caching must not fail the request
            logger.warning("discovered_jobs_upsert_failed error=%s", type(exc).__name__)

    return [
        row.as_dict()
        for row in sorted(candidates, key=lambda row: row.last_job_count, reverse=True)[:limit]
    ]


def start_location_discovery(country_name: str, city_name: str, *, country_code: str = "") -> bool:
    """Run discovery in a daemon thread; returns False when disabled."""
    if os.environ.get("JOB_DISCOVERY_LIVE", "1").strip() == "0":
        return False
    if not (city_name or country_name):
        return False

    def _run() -> None:
        try:
            discover_companies_for_location(country_name, city_name, country_code=country_code)
        except Exception as exc:  # noqa: BLE001 - background best-effort
            logger.warning("location_discovery_failed error=%s", type(exc).__name__)

    threading.Thread(target=_run, name="company-discovery", daemon=True).start()
    return True


__all__ = [
    "CompanyCandidate",
    "CompanyRegistry",
    "FRESH_DAYS",
    "discover_companies_for_location",
    "get_company_registry",
    "gleif_companies",
    "index_employers",
    "normalize_company_name",
    "probe_ats",
    "start_location_discovery",
    "wikidata_companies",
]
