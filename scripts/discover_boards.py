#!/usr/bin/env python3
"""Discover public ATS boards from Common Crawl and crt.sh.

The script is intentionally best-effort: every network call is isolated so a
single failing source (or a completely offline environment) still leaves a
valid ``data/discovered_boards.json`` behind and exits successfully.
"""

import argparse
import json
import re
from pathlib import Path

import httpx

ROOT = Path(__file__).resolve().parents[1]
OUT_PATH = ROOT / "data" / "discovered_boards.json"
USER_AGENT = "applyallai-discovery/1.0"

# ATS -> (Common Crawl URL glob, slug extractor)
ATS_PATTERNS = {
    "greenhouse": (
        "boards.greenhouse.io/*",
        re.compile(r"boards\.greenhouse\.io/([A-Za-z0-9._-]+)"),
    ),
    "lever": (
        "jobs.lever.co/*",
        re.compile(r"jobs\.lever\.co/([A-Za-z0-9._-]+)"),
    ),
    "ashby": (
        "jobs.ashbyhq.com/*",
        re.compile(r"jobs\.ashbyhq\.com/([A-Za-z0-9._-]+)"),
    ),
    "workable": (
        "apply.workable.com/*",
        re.compile(r"apply\.workable\.com/([A-Za-z0-9._-]+)"),
    ),
    "smartrecruiters": (
        "jobs.smartrecruiters.com/*",
        re.compile(r"jobs\.smartrecruiters\.com/([A-Za-z0-9._-]+)"),
    ),
    "recruitee": (
        "*.recruitee.com/*",
        re.compile(r"([A-Za-z0-9-]+)\.recruitee\.com"),
    ),
    "personio": (
        "*.jobs.personio.de/*",
        re.compile(r"([A-Za-z0-9-]+)\.jobs\.personio\.de"),
    ),
    "bamboohr": (
        "*.bamboohr.com/careers/*",
        re.compile(r"([A-Za-z0-9-]+)\.bamboohr\.com"),
    ),
    "workday": (
        "*.myworkdayjobs.com/*",
        re.compile(
            r"([A-Za-z0-9-]+)\.(wd\d+)\.myworkdayjobs\.com/"
            r"(?:[a-z]{2}-[A-Z]{2}/)?([A-Za-z0-9_-]+)"
        ),
    ),
}

CRT_DOMAINS = {
    "recruitee": "%.recruitee.com",
    "personio": "%.jobs.personio.de",
    "bamboohr": "%.bamboohr.com",
}

SKIP_SLUGS = {
    "embed", "api", "www", "app", "static", "assets",
    "robots.txt", "sitemap.xml", "favicon.ico", "index.html", "index.htm",
    "careers", "career", "jobs", "job", "login", "signin", "signup",
    "help", "support", "about", "terms", "privacy", "status", "blog",
}
SKIP_CRT_LABELS = {"www", "api", "app", "mail"}
SLUG_RE = re.compile(r"^[a-z0-9][a-z0-9._-]*$")


def valid_slug(ats, slug):
    """Reject URL fragments and placeholder subdomains harvested by mistake."""
    value = str(slug).strip().lower()
    if not value:
        return False
    if ats == "workday":
        parts = value.split("|")
        if len(parts) != 3 or not all(parts):
            return False
        tenant, wd, site = parts
        return tenant not in SKIP_SLUGS and wd.startswith("wd")
    if value in SKIP_SLUGS or not SLUG_RE.match(value):
        return False
    # Numeric-only tokens are almost always crawled ids, not board names.
    return len(value) >= 2 and not value.isdigit()


def latest_cdx_api(client):
    """Return the newest Common Crawl CDX API endpoint."""
    response = client.get("https://index.commoncrawl.org/collinfo.json", timeout=20)
    response.raise_for_status()
    collections = response.json()
    if not isinstance(collections, list) or not collections:
        return None
    first = collections[0] or {}
    return first.get("cdx-api")


def _json_lines(text):
    """Yield JSON objects from a CDX JSON-lines response."""
    for line in str(text).splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            item = json.loads(line)
        except (TypeError, ValueError):
            continue
        if isinstance(item, dict):
            yield item


def discover_cdx(client, cdx_api, limit_per_ats=4000):
    """Query Common Crawl for each ATS host and return discovered slugs."""
    found = {ats: set() for ats in ATS_PATTERNS}
    if not cdx_api:
        return found

    for ats, (url_glob, pattern) in ATS_PATTERNS.items():
        try:
            response = client.get(
                cdx_api,
                params={
                    "url": url_glob,
                    "output": "json",
                    "fl": "url",
                    "limit": int(limit_per_ats),
                },
                timeout=45,
            )
            if response.status_code >= 400:
                print(f"[discover:cdx] {ats}: HTTP {response.status_code}")
                continue
        except Exception as exc:  # noqa: BLE001 - best effort per source
            print(f"[discover:cdx] {ats}: {exc}")
            continue

        for item in _json_lines(response.text):
            url = item.get("url")
            if not url:
                continue
            match = pattern.search(str(url))
            if not match:
                continue
            groups = match.groups()
            if ats == "workday":
                tenant, wd, site = groups[0], groups[1], groups[2]
                if tenant.lower() in SKIP_SLUGS or not site:
                    continue
                found[ats].add(f"{tenant.lower()}|{wd.lower()}|{site}")
            else:
                slug = (groups[0] or "").lower()
                if not slug or slug in SKIP_SLUGS:
                    continue
                found[ats].add(slug)

    return found


def discover_crt(client):
    """Query crt.sh certificate transparency logs for ATS subdomains."""
    found = {ats: set() for ats in CRT_DOMAINS}

    for ats, domain_pat in CRT_DOMAINS.items():
        try:
            response = client.get(
                "https://crt.sh/",
                params={"q": domain_pat, "output": "json"},
                timeout=30,
            )
            response.raise_for_status()
            entries = response.json()
        except Exception as exc:  # noqa: BLE001 - best effort per source
            print(f"[discover:crt] {ats}: {exc}")
            continue

        if not isinstance(entries, list):
            continue

        base_domain = domain_pat.lstrip("%").lstrip(".")
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            name_value = entry.get("name_value") or ""
            for raw_name in str(name_value).splitlines():
                name = raw_name.strip().lower().rstrip(".")
                if not name or name.startswith("*") or name == base_domain:
                    continue
                label = name.split(".")[0]
                if not label or label in SKIP_CRT_LABELS:
                    continue
                found[ats].add(label)

    return found


def _load_existing():
    try:
        data = json.loads(OUT_PATH.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return {}
    except Exception as exc:  # noqa: BLE001 - a corrupt cache must not abort
        print(f"[discover] ignoring unreadable {OUT_PATH}: {exc}")
        return {}
    return data if isinstance(data, dict) else {}


def main():
    parser = argparse.ArgumentParser(description="Discover public ATS boards")
    parser.add_argument("--limit-per-ats", type=int, default=4000)
    args = parser.parse_args()

    existing = _load_existing()
    discovered = {}
    for ats, values in existing.items():
        if isinstance(values, list):
            discovered[ats] = {str(v) for v in values if v}
        else:
            discovered[ats] = set()
    for ats in ATS_PATTERNS:
        discovered.setdefault(ats, set())

    try:
        with httpx.Client(headers={"User-Agent": USER_AGENT}) as client:
            try:
                cdx_api = latest_cdx_api(client)
            except Exception as exc:  # noqa: BLE001 - discovery is optional
                print(f"[discover:cdx] unable to resolve CDX endpoint: {exc}")
                cdx_api = None

            if cdx_api:
                for ats, slugs in discover_cdx(
                    client, cdx_api, limit_per_ats=args.limit_per_ats
                ).items():
                    discovered.setdefault(ats, set()).update(slugs)
            else:
                print("[discover:cdx] no CDX endpoint available; skipping")

            for ats, slugs in discover_crt(client).items():
                discovered.setdefault(ats, set()).update(slugs)
    except Exception as exc:  # noqa: BLE001 - never fail the workflow
        print(f"[discover] discovery aborted: {exc}")

    payload = {
        ats: sorted(value for value in values if valid_slug(ats, value))
        for ats, values in sorted(discovered.items())
    }
    try:
        OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
        OUT_PATH.write_text(
            json.dumps(payload, indent=2, ensure_ascii=False) + "\n",
            encoding="utf-8",
        )
    except Exception as exc:  # noqa: BLE001
        print(f"[discover] unable to write {OUT_PATH}: {exc}")

    print(f"[discover] wrote {OUT_PATH}")
    for ats in sorted(payload):
        print(f"[discover] {ats}: {len(payload[ats])}")


if __name__ == "__main__":
    main()
