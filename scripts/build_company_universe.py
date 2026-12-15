#!/usr/bin/env python3
"""Build a bounded company-universe JSONL file from public discovery sources.

Reuses ``backend.app.services.company_discovery`` helpers (Wikidata + GLEIF).
Does not re-implement SPARQL or GLEIF HTTP.  Writes atomically so a failed
run never clobbers a previous output file.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import time
from pathlib import Path
from typing import Any, Dict, List, Optional
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "scripts"))

REGISTRY_PATH = ROOT / "data" / "country_registry.json"


def _load_country_map() -> Dict[str, str]:
    try:
        data = json.loads(REGISTRY_PATH.read_text(encoding="utf-8"))
    except Exception:
        return {}
    out: Dict[str, str] = {}
    for c in data.get("countries", []) or []:
        code = str(c.get("country_code") or "").strip().upper()
        name = str(c.get("country_name") or "").strip()
        if code:
            out[code] = name or code
    return out


def normalize_domain(url: str) -> str:
    s = (url or "").strip()
    if not s:
        return ""
    try:
        netloc = urlparse(s).netloc.lower()
    except Exception:
        netloc = s.lower()
    if not netloc:
        # maybe a bare host
        netloc = s.lower().split("/")[0]
    netloc = netloc.removeprefix("www.")
    return netloc.rstrip("/")


def _dedupe_key(candidate, domain: str) -> str:
    try:
        from backend.app.services.company_discovery import normalize_company_name

        name_key = normalize_company_name(candidate.company_name)
    except Exception:
        name_key = (candidate.company_name or "").lower().strip()
    return name_key or domain


def build_for_country(
    code: str,
    country_name: str,
    *,
    max_per_country: int,
    sleep_seconds: float,
) -> List[Dict[str, Any]]:
    from backend.app.services.company_discovery import (
        gleif_companies,
        wikidata_companies,
    )

    limit = max(1, min(int(max_per_country), 100))
    candidates = []
    try:
        candidates.extend(wikidata_companies(country_name, "", limit=limit))
    except Exception as exc:
        print(f"[build] wikidata {code} failed: {exc}")
    if sleep_seconds > 0:
        time.sleep(sleep_seconds)
    try:
        candidates.extend(gleif_companies(code, country_name, "", limit=limit))
    except Exception as exc:
        print(f"[build] gleif {code} failed: {exc}")

    out: List[Dict[str, Any]] = []
    seen_names: set = set()
    seen_domains: set = set()
    for cand in candidates:
        website = (getattr(cand, "website_url", "") or "").strip()
        if not website:
            continue
        domain = normalize_domain(website)
        if not domain:
            continue
        try:
            from backend.app.services.company_discovery import normalize_company_name

            name_key = normalize_company_name(cand.company_name)
        except Exception:
            name_key = (cand.company_name or "").lower().strip()
        if name_key and name_key in seen_names:
            continue
        if domain in seen_domains:
            continue
        if name_key:
            seen_names.add(name_key)
        seen_domains.add(domain)

        company_name = (cand.company_name or "").strip()
        normalized_name = (getattr(cand, "normalized_name", "") or "").strip()
        if not normalized_name:
            try:
                from backend.app.services.company_discovery import normalize_company_name

                normalized_name = normalize_company_name(company_name)
            except Exception:
                normalized_name = company_name.lower()
        country_code = (getattr(cand, "country_code", "") or code).strip().upper() or code
        cn = (getattr(cand, "country_name", "") or country_name).strip() or country_name
        city = (getattr(cand, "city_name", "") or "").strip()
        source = (getattr(cand, "discovery_source", "") or "").strip()
        career_url = (getattr(cand, "career_url", "") or "").strip()
        out.append(
            {
                "company_name": company_name,
                "normalized_name": normalized_name,
                "website_url": website,
                "career_url": career_url,
                "country_code": country_code,
                "country_name": cn,
                "city_name": city,
                "discovery_source": source,
            }
        )
    return out


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Build a bounded company universe JSONL.")
    parser.add_argument("--countries", default=None, help="Comma-separated ISO country codes.")
    parser.add_argument("--max-per-country", type=int, default=100)
    parser.add_argument("--output", default=str(ROOT / "data" / "company_universe.jsonl"))
    parser.add_argument("--sleep-seconds", type=float, default=1.0)
    parser.add_argument("--resume", action="store_true")
    args = parser.parse_args(argv)

    country_map = _load_country_map()

    if args.countries:
        codes = [c.strip().upper() for c in args.countries.split(",") if c.strip()]
    else:
        codes = sorted(country_map.keys())

    # resume: load existing output to skip already-known companies
    existing: List[Dict[str, Any]] = []
    existing_keys: set = set()
    out_path = Path(args.output)
    if args.resume and out_path.exists():
        try:
            with out_path.open(encoding="utf-8") as f:
                for line in f:
                    line = line.strip()
                    if line:
                        rec = json.loads(line)
                        existing.append(rec)
                        existing_keys.add(
                            (rec.get("normalized_name", ""), rec.get("country_code", ""))
                        )
        except Exception as exc:
            print(f"[build] resume load failed: {exc}")

    collected: List[Dict[str, Any]] = list(existing)
    seen_keys = set(existing_keys)
    for code in codes:
        country_name = country_map.get(code, code)
        print(f"[build] {code} {country_name}")
        try:
            rows = build_for_country(
                code,
                country_name,
                max_per_country=args.max_per_country,
                sleep_seconds=args.sleep_seconds,
            )
        except Exception as exc:
            print(f"[build] country {code} failed: {exc}")
            continue
        for r in rows:
            key = (r.get("normalized_name", ""), r.get("country_code", ""))
            if key in seen_keys:
                continue
            seen_keys.add(key)
            collected.append(r)
        if args.sleep_seconds > 0:
            time.sleep(args.sleep_seconds)

    # atomic write
    tmp = out_path.with_suffix(out_path.suffix + ".tmp")
    try:
        out_path.parent.mkdir(parents=True, exist_ok=True)
        with tmp.open("w", encoding="utf-8") as f:
            for r in collected:
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
        os.replace(tmp, out_path)
    except Exception as exc:
        print(f"[build] write failed: {exc}")
        try:
            tmp.unlink(missing_ok=True)
        except Exception:
            pass
        return 1

    print(f"[build] wrote {len(collected)} companies to {out_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
