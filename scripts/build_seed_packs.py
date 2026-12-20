#!/usr/bin/env python3
"""Build gzipped ATS/career-page seed packs for offline Android use.

Heavy discovery (Wikidata/Common Crawl/CT) belongs in CI or a CLI run. This
script writes ``app/src/main/assets/seeds/{region}.json.gz`` for offline use.
"""

from __future__ import annotations

import gzip
import json
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
OUT_DIR = ROOT / "app" / "src" / "main" / "assets" / "seeds"


def utc_now() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


STARTER: dict[str, list[dict[str, Any]]] = {
    "usa": [
        {"domain": "greenhouse.io", "company_name": "Greenhouse", "country": "US", "language": "en", "ats_provider": "greenhouse", "ats_slug": "greenhouse", "careers_url": "https://boards.greenhouse.io/greenhouse", "sitemap_url": "https://greenhouse.io/sitemap.xml", "confidence": 0.9},
        {"domain": "stripe.com", "company_name": "Stripe", "country": "US", "language": "en", "ats_provider": "lever", "ats_slug": "stripe", "careers_url": "https://jobs.lever.co/stripe", "sitemap_url": "https://stripe.com/sitemap.xml", "confidence": 0.9},
    ],
    "germany": [
        {"domain": "sap.com", "company_name": "SAP", "country": "DE", "language": "de", "ats_provider": "smartrecruiters", "ats_slug": "sap", "careers_url": "https://jobs.sap.com", "sitemap_url": "https://sap.com/sitemap.xml", "confidence": 0.85},
    ],
    "india": [
        {"domain": "infosys.com", "company_name": "Infosys", "country": "IN", "language": "en", "ats_provider": "workable", "ats_slug": "infosys", "careers_url": "https://careers.infosys.com", "sitemap_url": "https://infosys.com/sitemap.xml", "confidence": 0.8},
    ],
    "remote": [
        {"domain": "automattic.com", "company_name": "Automattic", "country": "US", "language": "en", "ats_provider": "ashby", "ats_slug": "automattic", "careers_url": "https://jobs.ashbyhq.com/automattic", "sitemap_url": "https://automattic.com/sitemap.xml", "confidence": 0.9},
    ],
    "qatar": [
        {"domain": "qnb.com", "company_name": "QNB", "country": "QA", "language": "en", "ats_provider": "html_careers", "ats_slug": "qnb", "careers_url": "https://www.qnb.com/careers", "sitemap_url": "https://www.qnb.com/sitemap.xml", "confidence": 0.7},
    ],
}


def build_region(region: str) -> dict[str, Any]:
    companies = [dict(c, generated_at=utc_now()) for c in STARTER.get(region, [])]
    # Remove accidental extra key if present.
    for c in companies:
        c.pop("generated_at", None)
    return {
        "version": 1,
        "region": region,
        "generated_at": utc_now(),
        "companies": companies,
    }


def write_packs() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    for region in ("usa", "germany", "india", "remote", "qatar"):
        payload = build_region(region)
        path = OUT_DIR / f"{region}.json.gz"
        with gzip.open(path, "wt", encoding="utf-8") as handle:
            json.dump(payload, handle, ensure_ascii=False, indent=2)
        print(f"wrote {path}")


if __name__ == "__main__":
    write_packs()
