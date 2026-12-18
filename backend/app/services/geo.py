"""Dynamic country and city lookup.

No country or city list is hardcoded in this repository.  Names come from
``geonamescache`` (MIT, a packaged GeoNames extract) and are merged with the
cities actually present in the shared ``job_index`` and ``company_registry`` so
a market that has postings always appears even if GeoNames names it slightly
differently.
"""

from __future__ import annotations

import logging
from functools import lru_cache
from typing import Any

from .job_index import get_job_index

logger = logging.getLogger(__name__)


@lru_cache(maxsize=1)
def _geonames():  # pragma: no cover - depends on the optional data package
    try:
        import geonamescache  # type: ignore[import-not-found]  # MIT

        return geonamescache.GeonamesCache()
    except Exception as exc:  # noqa: BLE001 - keep the API usable without it
        logger.warning("geonamescache_unavailable error=%s", type(exc).__name__)
        return None


def countries(query: str = "", limit: int = 250) -> list[dict[str, str]]:
    """Return ``[{code, name}]`` filtered by a case-insensitive query."""
    needle = (query or "").strip().lower()
    found: dict[str, str] = {}
    cache = _geonames()
    if cache is not None:
        for code, row in cache.get_countries().items():
            name = str(row.get("name") or "").strip()
            if name:
                found[str(code).upper()] = name
    # Countries seen in the catalog are always included.
    try:
        index = get_job_index()
        for job in index.query(limit=5000):
            code = str(job.country or "").strip().upper()
            name = str(job.country_name or "").strip()
            if code and name and code not in found:
                found[code] = name
    except Exception as exc:  # noqa: BLE001 - geo must never break the request
        logger.warning("geo_country_merge_failed error=%s", type(exc).__name__)

    rows = [
        {"code": code, "name": name}
        for code, name in found.items()
        if not needle or needle in name.lower() or needle in code.lower()
    ]
    rows.sort(key=lambda item: item["name"])
    return rows[: max(1, min(int(limit), 500))]


def cities(country: str = "", query: str = "", limit: int = 60) -> list[dict[str, Any]]:
    """Return ``[{name, country_code, country_name, population}]`` for a country."""
    code = (country or "").strip().upper()
    needle = (query or "").strip().lower()
    country_name = ""
    cache = _geonames()
    if cache is not None and code:
        row = cache.get_countries().get(code)
        if isinstance(row, dict):
            country_name = str(row.get("name") or "")
    found: dict[str, dict[str, Any]] = {}
    if cache is not None:
        for row in cache.get_cities().values():
            if not isinstance(row, dict):
                continue
            if code and str(row.get("countrycode") or "").upper() != code:
                continue
            name = str(row.get("name") or "").strip()
            if not name:
                continue
            found[name.lower()] = {
                "name": name,
                "country_code": str(row.get("countrycode") or "").upper(),
                "country_name": country_name,
                "population": int(row.get("population") or 0),
                "source": "geonames",
            }
    try:
        index = get_job_index()
        for job in index.query(limit=5000, country=code or None):
            name = str(job.city_name or "").strip()
            if not name:
                continue
            key = name.lower()
            if key in found:
                continue
            found[key] = {
                "name": name,
                "country_code": str(job.country or code or "").upper(),
                "country_name": str(job.country_name or country_name),
                "population": 0,
                "source": "job_index",
            }
    except Exception as exc:  # noqa: BLE001
        logger.warning("geo_city_merge_failed error=%s", type(exc).__name__)

    rows = [
        row
        for key, row in found.items()
        if not needle or needle in key
    ]
    rows.sort(key=lambda item: (-int(item.get("population") or 0), item["name"]))
    return rows[: max(1, min(int(limit), 200))]


__all__ = ["cities", "countries"]
