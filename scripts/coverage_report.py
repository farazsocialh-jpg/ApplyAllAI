"""Generate a geographic/industry/source coverage report.

Inputs (optional):
  --manifest path/to/manifest.json   (HF dataset manifest)
  --country-registry data/country_registry.json
Outputs a JSON report to stdout or --output.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def build_report(manifest: dict | None, registry: dict) -> dict:
    countries = registry.get("countries", [])
    total_countries = len(countries)
    manifest = manifest or {}
    country_counts = manifest.get("country_counts", {})
    countries_with_jobs = [cc for cc in country_counts if country_counts.get(cc, 0) > 0]
    countries_zero = [c["country_code"] for c in countries if country_counts.get(c["country_code"], 0) == 0]
    return {
        "total_countries_in_registry": total_countries,
        "countries_with_jobs": len(countries_with_jobs),
        "countries_with_zero_jobs": len(countries_zero),
        "countries_zero_sample": countries_zero[:25],
        "total_active_jobs": manifest.get("total_active_jobs", 0),
        "total_expired_jobs": manifest.get("total_expired_jobs", 0),
        "industry_counts": manifest.get("industry_counts", {}),
        "source_counts": manifest.get("source_counts", {}),
        "language_counts": manifest.get("language_counts", {}),
        "shards": len(manifest.get("shards", [])),
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--manifest", help="path to manifest.json")
    ap.add_argument("--country-registry", default=str(ROOT / "data" / "country_registry.json"))
    ap.add_argument("--output", help="output file (default stdout)")
    args = ap.parse_args()
    manifest = None
    if args.manifest:
        manifest = json.loads(Path(args.manifest).read_text(encoding="utf-8"))
    registry = json.loads(Path(args.country_registry).read_text(encoding="utf-8"))
    report = build_report(manifest, registry)
    text = json.dumps(report, ensure_ascii=False, indent=2)
    if args.output:
        Path(args.output).write_text(text, encoding="utf-8")
    else:
        print(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
