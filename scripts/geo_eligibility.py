"""Standalone batch normalizer for geographic and remote-work eligibility.

Usable without an always-on backend. Reads a JSON array of job records from
stdin (or --input) and writes normalized records to stdout (or --output).
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

WORLDWIDE_TERMS = ["anywhere in the world", "worldwide", "global remote", "remote anywhere", "remote - worldwide"]
COUNTRY_RESTRICTED_TERMS = ["us only", "uk only", "eu only", "remote - us", "remote (us)", "apac only"]


def classify_remote(text: str) -> str:
    t = (text or "").lower()
    if any(w in t for w in WORLDWIDE_TERMS):
        return "REMOTE_WORLDWIDE"
    if "hybrid" in t:
        return "HYBRID"
    if "remote" in t:
        if any(w in t for w in COUNTRY_RESTRICTED_TERMS):
            return "REMOTE_COUNTRY_RESTRICTED"
        return "REMOTE_UNSPECIFIED"
    if "on-site" in t or "onsite" in t or "on site" in t:
        return "ONSITE"
    return "UNKNOWN"


def normalize_record(job: dict) -> dict:
    loc = job.get("location") or job.get("city") or ""
    text = " ".join([str(job.get("title") or ""), str(job.get("description") or ""), str(loc)])
    job = dict(job)
    job["remote_eligibility"] = job.get("remote_eligibility") or classify_remote(text)
    if not job.get("country_code"):
        job["country_code"] = None
    return job


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", help="input JSON file (array). Default stdin")
    ap.add_argument("--output", help="output JSON file. Default stdout")
    args = ap.parse_args()
    if args.input:
        data = json.loads(Path(args.input).read_text(encoding="utf-8"))
    else:
        data = json.load(sys.stdin)
    if not isinstance(data, list):
        data = [data]
    out = [normalize_record(j) for j in data]
    if args.output:
        Path(args.output).write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    else:
        json.dump(out, sys.stdout, ensure_ascii=False, indent=2)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
