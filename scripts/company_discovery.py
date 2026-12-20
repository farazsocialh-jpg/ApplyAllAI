"""Minimal public-source company discovery helpers for the ingestion scripts.

This is the pure-Python, dependency-light subset of the former
former backend company-discovery module: Wikidata SPARQL + GLEIF
lookups only.  It performs bounded HTTP with ``httpx`` and never imports a web
framework, database driver, cache client or auth module.
"""

from __future__ import annotations

import logging
import re
from dataclasses import dataclass
from typing import Any, Mapping

logger = logging.getLogger(__name__)

WIKIDATA_ENDPOINT = "https://query.wikidata.org/sparql"
GLEIF_ENDPOINT = "https://api.gleif.org/api/v1/lei-records"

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
    last_job_count: int = 0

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


__all__ = [
    "CompanyCandidate",
    "gleif_companies",
    "normalize_company_name",
    "wikidata_companies",
]
