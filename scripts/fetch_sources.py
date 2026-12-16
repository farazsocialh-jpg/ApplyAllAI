#!/usr/bin/env python3
"""Fetch normalized job records from multiple sources for a region."""

import argparse
import asyncio
import csv
import json
import os
import re
import time
import xml.etree.ElementTree as ET
from datetime import datetime, date, timezone
from pathlib import Path
from typing import Any, Dict, List

import httpx
from urllib.parse import parse_qsl, urlencode, urlparse, urlunparse

ROOT = Path(__file__).resolve().parents[1]
REGIONS_PATH = ROOT / "data" / "regions.json"
SLUGS_PATH = ROOT / "data" / "company_slugs.json"
DISCOVERED_PATH = ROOT / "data" / "discovered_boards.json"
VERIFIED_BOARDS_PATH = ROOT / "data" / "verified_boards.json"

ATS_CONCURRENCY = 20

COUNTRY_NAME_TO_ISO = {
    "united states": "US", "usa": "US", "u.s.": "US", "united kingdom": "GB", "uk": "GB",
    "canada": "CA", "australia": "AU", "india": "IN", "germany": "DE", "austria": "AT",
    "switzerland": "CH", "france": "FR", "spain": "ES", "italy": "IT", "netherlands": "NL",
    "belgium": "BE", "ireland": "IE", "poland": "PL", "portugal": "PT", "sweden": "SE",
    "norway": "NO", "denmark": "DK", "finland": "FI", "brazil": "BR", "mexico": "MX",
    "japan": "JP", "china": "CN", "singapore": "SG", "south korea": "KR",
    "qatar": "QA", "doha": "QA",
    "united arab emirates": "AE", "uae": "AE", "dubai": "AE", "abu dhabi": "AE",
    "saudi arabia": "SA", "ksa": "SA", "riyadh": "SA", "jeddah": "SA",
    "bahrain": "BH", "manama": "BH", "kuwait": "KW", "oman": "OM", "muscat": "OM",
    "jordan": "JO", "pakistan": "PK", "islamabad": "PK", "lahore": "PK", "karachi": "PK",
    "south africa": "ZA", "nigeria": "NG", "kenya": "KE", "egypt": "EG", "turkey": "TR",
    "remote": "GLOBAL_REMOTE", "anywhere": "GLOBAL_REMOTE", "worldwide": "GLOBAL_REMOTE",
    "global": "GLOBAL_REMOTE", "global remote": "GLOBAL_REMOTE", "global_remote": "GLOBAL_REMOTE",
}


_STRIP_PARAMS = {
    "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
    "gh_src", "ref", "source",
}


def clean_apply_url(url: str) -> str:
    s = (url or "").strip()
    if not s:
        return ""
    try:
        p = urlparse(s)
        qs = [(k, v) for k, v in parse_qsl(p.query) if k.lower() not in _STRIP_PARAMS]
        return urlunparse((p.scheme, p.netloc, p.path.rstrip("/"), p.params, urlencode(qs), ""))
    except Exception:
        return s


def infer_country_from_location(location):
    if not location:
        return None
    low = str(location).lower()
    for name, iso in sorted(COUNTRY_NAME_TO_ISO.items(), key=lambda kv: -len(kv[0])):
        if re.search(rf"\b{re.escape(name)}\b", low):
            return iso
    return None


def normalize_country(value):
    if value is None:
        return None
    if isinstance(value, str):
        v = value.strip()
        if not v:
            return None
        if len(v) == 2 and v.isalpha():
            return v.upper()
        low = v.lower()
        if low in COUNTRY_NAME_TO_ISO:
            return COUNTRY_NAME_TO_ISO[low]
        return infer_country_from_location(v)
    if isinstance(value, dict):
        for key in ("iso", "code", "country_code", "alpha2", "iso2"):
            if value.get(key):
                return str(value[key]).upper()
        for key in ("name", "country", "country_name"):
            if value.get(key):
                return normalize_country(value.get(key))
    if isinstance(value, list) and value:
        return normalize_country(value[0])
    return None


def normalize_date(value):
    if value is None:
        return None
    if isinstance(value, (datetime, date)):
        return value.date().isoformat() if isinstance(value, datetime) else value.isoformat()
    if isinstance(value, (int, float)):
        try:
            return datetime.utcfromtimestamp(value / (1000 if value > 10**12 else 1)).date().isoformat()
        except Exception:
            return None
    s = str(value).strip()
    if not s:
        return None
    # handle ISO already
    try:
        from dateutil import parser as dparser
        return dparser.parse(s).date().isoformat()
    except Exception:
        pass
    for fmt in ("%Y-%m-%d", "%Y/%m/%d", "%d-%m-%Y", "%m/%d/%Y", "%B %d, %Y", "%b %d, %Y"):
        try:
            return datetime.strptime(s, fmt).date().isoformat()
        except ValueError:
            continue
    return None


def to_bool(value):
    if isinstance(value, bool):
        return value
    if value is None:
        return False
    s = str(value).strip().lower()
    return s in ("true", "1", "yes", "remote", "anywhere")


def to_float(value):
    if value is None:
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


QUOTE_PAIRS = {"\"": "\"", "'": "'", "“": "”", "‘": "’"}


def clean_text(value: Any) -> str:
    """Trim, drop wrapping quotes and collapse whitespace."""
    if not isinstance(value, str):
        return "" if value is None else str(value).strip()
    s = " ".join(value.split())
    while len(s) >= 2 and s[0] in QUOTE_PAIRS and s[-1] == QUOTE_PAIRS[s[0]]:
        s = " ".join(s[1:-1].split())
    return s


def clean_company(name: str, apply_url: str = "") -> str:
    s = clean_text(name)
    if not s or s.lower() in {"unknown", "unspecified", "confidential", "n/a"}:
        try:
            host = urlparse(apply_url).netloc.lower().removeprefix("www.")
            if host:
                return host.split(".")[0].capitalize()
        except Exception:
            pass
        return ""
    return s


def resolve_country(raw_country: Any, location: str, remote: bool, apply_url: str = "", country_hint: str | None = None) -> str:
    cc = normalize_country(raw_country)
    loc_low = (location or "").lower()
    if cc == "GL" and not ("greenland" in loc_low or "nuuk" in loc_low or ".gl/" in (apply_url or "").lower()):
        cc = None
    if not cc:
        cc = infer_country_from_location(location)
    if not cc and country_hint:
        cc = normalize_country(country_hint) or str(country_hint).strip().upper()
    if not cc:
        return "GLOBAL_REMOTE" if remote else "UNKNOWN"
    return cc


def normalize_record(rec: Dict[str, Any], source: str) -> Dict[str, Any]:
    apply_url = clean_apply_url(
        rec.get("apply_url") or rec.get("url") or rec.get("absolute_url") or rec.get("hostedUrl") or rec.get("jobUrl") or ""
    )
    title = clean_text(rec.get("title") or rec.get("job_title") or "")
    job_id = rec.get("job_id") or rec.get("id") or rec.get("global_id") or rec.get("uuid")
    if not job_id:
        import hashlib
        job_id = hashlib.md5(f"{apply_url}|{title}".encode()).hexdigest()
    location = clean_text(rec.get("location") or rec.get("location_name") or "")
    remote = to_bool(rec.get("remote") if rec.get("remote") is not None else rec.get("is_remote"))
    raw_country = rec.get("country") or rec.get("country_iso") or rec.get("country_code") or rec.get("location_country")
    country = resolve_country(raw_country, location, remote, apply_url, rec.get("country_hint"))
    source_job_id = str(rec.get("source_job_id") or rec.get("job_id") or rec.get("id") or job_id)
    return {
        "job_id": str(job_id),
        "source_job_id": source_job_id,
        "title": title,
        "company": clean_company(rec.get("company") or rec.get("company_name") or rec.get("employer") or "", apply_url),
        "country": country,
        "country_code": country,
        "category": rec.get("category") or rec.get("job_category") or "",
        "location": location,
        "remote": remote,
        "work_mode": "remote" if remote else (rec.get("work_mode") or "unknown"),
        "description_text": rec.get("description") or rec.get("description_text") or rec.get("descriptionPlain") or "",
        "salary_min": to_float(rec.get("salary_min")),
        "salary_max": to_float(rec.get("salary_max")),
        "posted_at": normalize_date(rec.get("posted_at") or rec.get("date") or rec.get("published_at") or rec.get("created_at") or rec.get("releasedDate")),
        "closing_date": normalize_date(rec.get("closing_date") or rec.get("application_deadline") or rec.get("deadline")),
        "apply_url": apply_url,
        "source_url": apply_url,
        "source": source,
        "source_id": source,
        "collected_at": datetime.now(timezone.utc).isoformat(),
        "visa_sponsorship_status": "unknown",
        "work_authorization_evidence": [],
    }


def load_regions():
    return json.loads(REGIONS_PATH.read_text(encoding="utf-8"))


def _extract_slug_entries(values):
    entries = []
    for v in values:
        if isinstance(v, dict) and v.get("slug"):
            entries.append((str(v["slug"]).strip(), v.get("country_hint")))
        elif isinstance(v, str) and v.strip():
            entries.append((v.strip(), None))
    return entries


def load_slugs():
    """Merge curated, verified, and discovered board slugs.

    Priority/order:
    1) Curated seeds from ``company_slugs.json`` (backward compatible).
    2) Verified boards from ``verified_boards.json`` (only ``verified:true`` or
       schema-valid verified entries). These are safe, endpoint-checked slugs.
    3) Discovered candidates from ``discovered_boards.json`` as a fallback when
       no verified boards file/list is available.

    Returns ``{ats: [(slug, country_hint), ...]}`` so ATS fetchers can pass
    country_hint into normalize_record.
    """
    def _add_entries(target, ats, entries, stats):
        if not isinstance(entries, list):
            return
        bucket = target.setdefault(ats, [])
        seen = {item[0].lower() for item in bucket if isinstance(item, tuple) and item}
        for value in entries:
            hint = None
            slug = None
            if isinstance(value, dict):
                slug = value.get("slug")
                hint = value.get("country_hint")
            elif isinstance(value, str):
                slug = value
            slug = str(slug or "").strip()
            if not slug:
                stats["skipped_invalid"] += 1
                continue
            key = slug.lower()
            if key in seen:
                stats["skipped_duplicate"] += 1
                continue
            bucket.append((slug, hint))
            seen.add(key)
            stats["accepted"] += 1

    try:
        merged = json.loads(SLUGS_PATH.read_text(encoding="utf-8"))
    except Exception as exc:
        print(f"[slugs] unable to read {SLUGS_PATH}: {exc}")
        merged = {}
    if not isinstance(merged, dict):
        merged = {}

    normalised = {}
    seed_stats = {"accepted": 0, "skipped_duplicate": 0, "skipped_invalid": 0}
    for ats, values in merged.items():
        normalised.setdefault(ats, [])
        _add_entries(normalised, str(ats), values if isinstance(values, list) else [], seed_stats)

    verified_stats = {"accepted": 0, "skipped_duplicate": 0, "skipped_invalid": 0, "skipped_unverified": 0}
    verified_loaded = False
    verified_boards = []
    try:
        verified = json.loads(VERIFIED_BOARDS_PATH.read_text(encoding="utf-8"))
        verified_loaded = True
    except FileNotFoundError:
        verified = None
    except Exception as exc:
        print(f"[slugs] unable to read {VERIFIED_BOARDS_PATH}: {exc}")
        verified = None

    if isinstance(verified, dict):
        verified_boards = verified.get("boards", [])
    elif isinstance(verified, list):
        verified_boards = verified

    if verified_loaded and isinstance(verified_boards, list) and verified_boards:
        for item in verified_boards:
            if not isinstance(item, dict):
                verified_stats["skipped_invalid"] += 1
                continue
            ats = str(item.get("ats") or "").strip()
            slug = str(item.get("slug") or "").strip()
            if not ats or not slug:
                verified_stats["skipped_invalid"] += 1
                continue
            # Accept explicit verified=true, or schema entries produced by verify_boards.py
            # which are already endpoint-verified and may omit the boolean flag.
            verified_flag = item.get("verified")
            has_verification_evidence = bool(item.get("verified_at") or item.get("url"))
            if verified_flag is False or (verified_flag is not True and not has_verification_evidence):
                verified_stats["skipped_unverified"] += 1
                continue
            _add_entries(normalised, ats, [{"slug": slug, "country_hint": item.get("country_hint")}], verified_stats)
        print(
            "[slugs] verified boards loaded: "
            f"accepted={verified_stats['accepted']} duplicates={verified_stats['skipped_duplicate']} "
            f"invalid={verified_stats['skipped_invalid']} unverified={verified_stats['skipped_unverified']}"
        )
    else:
        # Backward-compatible fallback: only use discovered candidates when no verified
        # board list is available. This avoids letting unverified candidates bypass the
        # verification gate in normal operation.
        try:
            discovered = json.loads(DISCOVERED_PATH.read_text(encoding="utf-8"))
        except FileNotFoundError:
            discovered = {}
        except Exception as exc:
            print(f"[slugs] unable to read {DISCOVERED_PATH}: {exc}")
            discovered = {}

        discovered_stats = {"accepted": 0, "skipped_duplicate": 0, "skipped_invalid": 0}
        if isinstance(discovered, dict):
            for ats, values in discovered.items():
                _add_entries(normalised, str(ats), values if isinstance(values, list) else [], discovered_stats)
        if verified_loaded:
            print("[slugs] verified boards file present but no usable entries; fell back to discovered boards")
        print(
            "[slugs] discovered boards loaded: "
            f"accepted={discovered_stats['accepted']} duplicates={discovered_stats['skipped_duplicate']} invalid={discovered_stats['skipped_invalid']}"
        )

    total = sum(len(v) for v in normalised.values())
    print(f"[slugs] total merged slugs: {total} across {len(normalised)} ATS types")
    return normalised


# ---------- Stapply ----------
def fetch_stapply(region_countries=None, chunk=0, chunks=1, lookback_days=3):
    out = []
    try:
        import duckdb
        con = duckdb.connect()
        con.execute("INSTALL httpfs; LOAD httpfs;")
        conditions = []
        params = []
        if region_countries:
            placeholders = ",".join(["?"] * len(region_countries))
            conditions.append(f"country_iso IN ({placeholders})")
            params = list(region_countries)
        if lookback_days and lookback_days > 0:
            conditions.append(f"CAST(posted_at AS DATE) >= CURRENT_DATE - INTERVAL '{int(lookback_days)} days'")
        where = (" WHERE " + " AND ".join(conditions)) if conditions else ""
        base = f"SELECT global_id, title, company, location, country_iso, is_remote, salary_min, salary_max, description, posted_at, application_deadline, apply_url, url FROM read_parquet('https://storage.stapply.ai/jobs/v1/all.parquet'){where}"
        if chunks and chunks > 1:
            query = f"SELECT * FROM ({base}) WHERE (row_number() OVER () - 1) % ? = ?"
            params = params + [chunks, chunk]
        else:
            query = base
        # stream via fetchmany to reduce memory
        res = con.execute(query, params)
        cols = [d[0] for d in res.description]
        while True:
            rows = res.fetchmany(5000)
            if not rows:
                break
            for r in rows:
                rec = dict(zip(cols, r))
                if not rec.get("country_iso"):
                    rec["country"] = "GLOBAL_REMOTE"
                else:
                    rec["country"] = rec.get("country_iso")
                rec["remote"] = rec.get("is_remote")
                rec["closing_date"] = rec.get("application_deadline")
                rec["apply_url"] = rec.get("apply_url") or rec.get("url")
                out.append(normalize_record(rec, "stapply"))
    except Exception as e:
        print(f"[stapply] error: {e}")
    return out


# ---------- ATS APIs ----------
async def _get(client, url, **kwargs):
    try:
        r = await client.get(url, timeout=30, **kwargs)
        r.raise_for_status()
        return r.json()
    except Exception as e:
        print(f"[ats] {url} -> {e}")
        return None


async def fetch_greenhouse(entries):
    out = []
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://boards-api.greenhouse.io/v1/boards/{slug}/jobs?content=true")
            if not data:
                continue
            for j in data.get("jobs", []):
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": None,
                    "country_hint": hint,
                    "location": (j.get("location") or {}).get("name"),
                    "remote": "remote" in str(j.get("location", {}).get("name", "")).lower(),
                    "description_text": j.get("content"),
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("updated_at"),
                    "closing_date": None,
                    "apply_url": j.get("absolute_url"),
                }
                out.append(normalize_record(rec, "greenhouse"))
    return out


async def fetch_lever(entries):
    out = []
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://api.lever.co/v0/postings/{slug}?mode=json")
            if not data:
                continue
            items = data if isinstance(data, list) else data.get("data", [])
            for j in items:
                cats = j.get("categories") or {}
                created = j.get("createdAt")
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("text"),
                    "company": slug,
                    "country": None,
                    "country_hint": hint,
                    "location": cats.get("location"),
                    "remote": "remote" in str(cats.get("location", "")).lower(),
                    "description_text": j.get("descriptionPlain") or j.get("description"),
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": created,
                    "closing_date": None,
                    "apply_url": j.get("hostedUrl") or j.get("applyUrl"),
                }
                out.append(normalize_record(rec, "lever"))
    return out


async def fetch_ashby(entries):
    out = []
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://api.ashbyhq.com/posting-api/job-board/{slug}")
            if not data:
                continue
            for j in data.get("jobs", []) or []:
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": None,
                    "country_hint": hint,
                    "location": j.get("location"),
                    "remote": j.get("isRemote", False),
                    "description_text": j.get("descriptionHtml") or j.get("description"),
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("publishedDate"),
                    "closing_date": None,
                    "apply_url": j.get("jobUrl") or j.get("applyUrl"),
                }
                out.append(normalize_record(rec, "ashby"))
    return out


async def fetch_workable(entries):
    out = []
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://apply.workable.com/api/v3/accounts/{slug}/jobs")
            if not data:
                continue
            for j in data.get("jobs", []) or []:
                loc = j.get("location") or {}
                rec = {
                    "job_id": j.get("id") or j.get("shortcode"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": loc.get("country"),
                    "country_hint": hint,
                    "location": loc.get("location_str") or loc.get("city"),
                    "remote": to_bool(j.get("remote") or loc.get("remote")),
                    "description_text": j.get("description"),
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("published") or j.get("created_at"),
                    "closing_date": None,
                    "apply_url": j.get("url") or j.get("application_url"),
                }
                out.append(normalize_record(rec, "workable"))
    return out


async def fetch_smartrecruiters(entries):
    out = []
    async with httpx.AsyncClient() as client:
        for slug, hint in entries:
            data = await _get(client, f"https://api.smartrecruiters.com/v1/companies/{slug}/postings")
            if not data:
                continue
            for j in data.get("content", []) or []:
                loc = j.get("location") or {}
                sections = (j.get("jobAd") or {}).get("sections", {})
                desc = (sections.get("jobDescription") or {}).get("text")
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("name"),
                    "company": slug,
                    "country": loc.get("country"),
                    "country_hint": hint,
                    "location": loc.get("city"),
                    "remote": to_bool(j.get("remote")),
                    "description_text": desc,
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("releasedDate"),
                    "closing_date": None,
                    "apply_url": j.get("applyUrl"),
                }
                out.append(normalize_record(rec, "smartrecruiters"))
    return out


async def _gather_board_tasks(tasks, label):
    """Gather per-board coroutines, isolating failures to a single board."""
    results = await asyncio.gather(*tasks, return_exceptions=True)
    out = []
    for result in results:
        if isinstance(result, list):
            out.extend(result)
        elif isinstance(result, Exception):
            print(f"[{label}] {result}")
    return out


async def fetch_workday(entries):
    """Fetch Workday boards. Entries are ``tenant|wd|site`` strings."""
    out = []
    if not entries:
        return out
    sem = asyncio.Semaphore(ATS_CONCURRENCY)
    async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
        async def one(entry):
            raw_entry, hint = entry if isinstance(entry, tuple) else (entry, None)
            try:
                tenant, wd, site = str(raw_entry).split("|")
            except ValueError:
                return []
            if not tenant or not wd or not site:
                return []
            url = f"https://{tenant}.{wd}.myworkdayjobs.com/wday/cxs/{tenant}/{site}/jobs"
            async with sem:
                try:
                    r = await client.post(
                        url,
                        json={"limit": 20, "offset": 0},
                        timeout=30,
                    )
                    r.raise_for_status()
                    data = r.json()
                except Exception as exc:
                    print(f"[workday] {tenant}/{site} -> {exc}")
                    return []
            rows = []
            base = f"https://{tenant}.{wd}.myworkdayjobs.com/{site}"
            for j in data.get("jobPostings", []) or []:
                external_path = j.get("externalPath") or ""
                location = j.get("locationsText") or ""
                rec = {
                    "job_id": j.get("jobReqId") or j.get("id") or external_path,
                    "title": j.get("title"),
                    "company": tenant,
                    "country": None,
                    "country_hint": hint,
                    "location": location,
                    "remote": "remote" in str(location).lower(),
                    "description_text": "",
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("postedOn"),
                    "closing_date": None,
                    "apply_url": f"{base}{external_path}" if external_path else url,
                }
                rows.append(normalize_record(rec, "workday"))
            return rows

        out.extend(await _gather_board_tasks([one(e) for e in entries], "workday"))
    return out


async def fetch_personio(slugs):
    """Fetch Personio XML feeds (one <position> per job)."""
    out = []
    if not slugs:
        return out
    sem = asyncio.Semaphore(ATS_CONCURRENCY)
    async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
        async def one(entry):
            slug, hint = entry if isinstance(entry, tuple) else (entry, None)
            url = f"https://{slug}.jobs.personio.de/xml"
            async with sem:
                try:
                    r = await client.get(url, timeout=30)
                    r.raise_for_status()
                    root = ET.fromstring(r.content)
                except Exception as exc:
                    print(f"[personio] {slug} -> {exc}")
                    return []
            rows = []
            for pos in root.findall(".//position"):
                job_id = pos.findtext("id")
                title = pos.findtext("name") or pos.findtext("title")
                if not title:
                    continue
                office = pos.findtext("office") or ""
                rec = {
                    "job_id": job_id,
                    "title": title,
                    "company": slug,
                    "country": None,
                    "country_hint": hint,
                    "location": office,
                    "remote": "remote" in office.lower(),
                    "description_text": "",
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": pos.findtext("createdAt"),
                    "closing_date": None,
                    "apply_url": (
                        f"https://{slug}.jobs.personio.de/job/{job_id}"
                        if job_id
                        else f"https://{slug}.jobs.personio.de/"
                    ),
                }
                rows.append(normalize_record(rec, "personio"))
            return rows

        out.extend(await _gather_board_tasks([one(s) for s in slugs], "personio"))
    return out


async def fetch_recruitee(slugs):
    """Fetch Recruitee public offers API."""
    out = []
    if not slugs:
        return out
    sem = asyncio.Semaphore(ATS_CONCURRENCY)
    async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
        async def one(entry):
            slug, hint = entry if isinstance(entry, tuple) else (entry, None)
            async with sem:
                data = await _get(client, f"https://{slug}.recruitee.com/api/offers/")
            if not isinstance(data, dict):
                return []
            rows = []
            for j in data.get("offers", []) or []:
                location = j.get("location") or j.get("city") or ""
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": j.get("country_code") or j.get("country"),
                    "country_hint": hint,
                    "location": location,
                    "remote": to_bool(j.get("remote")) or "remote" in str(location).lower(),
                    "description_text": j.get("description") or j.get("requirements") or "",
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("published_at") or j.get("created_at"),
                    "closing_date": j.get("closing_at"),
                    "apply_url": j.get("careers_url") or j.get("careers_apply_url") or j.get("url"),
                }
                rows.append(normalize_record(rec, "recruitee"))
            return rows

        out.extend(await _gather_board_tasks([one(s) for s in slugs], "recruitee"))
    return out


async def fetch_bamboohr(slugs):
    """Fetch BambooHR public careers lists."""
    out = []
    if not slugs:
        return out
    sem = asyncio.Semaphore(ATS_CONCURRENCY)
    async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
        async def one(entry):
            slug, hint = entry if isinstance(entry, tuple) else (entry, None)
            async with sem:
                data = await _get(client, f"https://{slug}.bamboohr.com/careers/list")
            if not isinstance(data, dict):
                return []
            rows = []
            for j in data.get("result", []) or []:
                loc = j.get("location") or {}
                if isinstance(loc, dict):
                    parts = [loc.get("city"), loc.get("state"), loc.get("country")]
                    location = ", ".join(str(p) for p in parts if p)
                    country = loc.get("country")
                else:
                    location = str(loc)
                    country = None
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("jobOpeningName"),
                    "company": slug,
                    "country": country,
                    "country_hint": hint,
                    "location": location,
                    "remote": "remote" in location.lower(),
                    "description_text": j.get("jobDescription") or "",
                    "salary_min": None,
                    "salary_max": None,
                    "posted_at": j.get("datePosted"),
                    "closing_date": None,
                    "apply_url": j.get("jobOpeningShareUrl") or "",
                }
                rows.append(normalize_record(rec, "bamboohr"))
            return rows

        out.extend(await _gather_board_tasks([one(s) for s in slugs], "bamboohr"))
    return out


async def fetch_ats_all(slugs, chunk=0, chunks=1):
    """Fetch every ATS board, sliced across ``chunks`` so the global-snapshot
    matrix can poll thousands of boards in parallel without timing out."""
    def sliced(values):
        items = list(values or [])
        if chunks and chunks > 1:
            return items[chunk::chunks]
        return items

    tasks = [
        fetch_greenhouse(sliced(slugs.get("greenhouse", []))),
        fetch_lever(sliced(slugs.get("lever", []))),
        fetch_ashby(sliced(slugs.get("ashby", []))),
        fetch_workable(sliced(slugs.get("workable", []))),
        fetch_smartrecruiters(sliced(slugs.get("smartrecruiters", []))),
        fetch_workday(sliced(slugs.get("workday", []))),
        fetch_personio(sliced(slugs.get("personio", []))),
        fetch_recruitee(sliced(slugs.get("recruitee", []))),
        fetch_bamboohr(sliced(slugs.get("bamboohr", []))),
    ]
    return await _gather_board_tasks(tasks, "ats")


# ---------- JobSpy ----------
def fetch_jobspy(region_name, region_cfg):
    out = []
    try:
        from jobspy import scrape_jobs
    except Exception as e:
        print(f"[jobspy] import error: {e}")
        return out
    import time as _t
    regions = load_regions()
    country_boards = regions.get("country_boards", {})
    default_boards = regions.get("default_country_boards", ["indeed", "linkedin"])
    delay = regions.get("jobspy_delay_seconds", 2)
    skip = set(regions.get("skip_jobspy_countries", []))
    terms = ["software", "data", "finance", "sales", "engineer", "healthcare"]
    search_term = terms[int(_t.time() // 21600) % len(terms)]
    countries = region_cfg.get("countries", [])
    country_names = regions.get("jobspy_country_indeed", {})
    for country in countries:
        if country in skip:
            continue
        boards = country_boards.get(country, default_boards)
        boards = [b for b in boards if b in (region_cfg.get("jobspy_boards") or boards)]
        if not boards:
            boards = default_boards
        indeed_country = country_names.get(country)
        location_query = indeed_country or country
        for board in boards:
            try:
                kwargs = dict(
                    site_name=[board],
                    search_term=search_term,
                    location=location_query,
                    results_wanted=40,
                    hours_old=24,
                    country_indeed=indeed_country,
                )
                df = scrape_jobs(**{k: v for k, v in kwargs.items() if v is not None})
                if df is None or len(df) == 0:
                    continue
                for _, row in df.iterrows():
                    rec = {
                        "job_id": row.get("id") if "id" in df.columns else None,
                        "title": row.get("title"),
                        "company": row.get("company"),
                        "country": country,
                        "location": row.get("location"),
                        "remote": row.get("is_remote") if "is_remote" in df.columns else row.get("remote"),
                        "description_text": row.get("description"),
                        "salary_min": row.get("min_amount"),
                        "salary_max": row.get("max_amount"),
                        "posted_at": row.get("date_posted"),
                        "closing_date": None,
                        "apply_url": row.get("job_url"),
                    }
                    out.append(normalize_record(rec, f"jobspy:{board}"))
                _t.sleep(delay)
            except Exception as e:
                print(f"[jobspy] {board}/{country} skipped: {e}")
                continue
    return out


# ---------- Portals ----------
async def fetch_remotive():
    out = []
    try:
        async with httpx.AsyncClient() as client:
            r = await client.get("https://remotive.com/api/remote-jobs", timeout=30)
            r.raise_for_status()
            data = r.json()
        for j in data.get("jobs", []):
            rec = {
                "job_id": j.get("id"),
                "title": j.get("title"),
                "company": j.get("company_name"),
                "country": "GLOBAL_REMOTE",
                "location": j.get("candidate_required_location"),
                "remote": True,
                "description_text": j.get("description"),
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("publication_date"),
                "closing_date": None,
                "apply_url": j.get("url"),
            }
            out.append(normalize_record(rec, "remotive"))
    except Exception as e:
        print(f"[remotive] error: {e}")
    return out


async def fetch_arbeitnow():
    out = []
    try:
        async with httpx.AsyncClient() as client:
            r = await client.get("https://www.arbeitnow.com/api/job-board-api", timeout=30)
            r.raise_for_status()
            data = r.json()
        for j in data.get("data", []):
            rec = {
                "job_id": j.get("slug"),
                "title": j.get("title"),
                "company": j.get("company_name"),
                "country": None,
                "location": j.get("location"),
                "remote": j.get("remote", False),
                "description_text": j.get("description"),
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("created_at"),
                "closing_date": None,
                "apply_url": j.get("url"),
            }
            out.append(normalize_record(rec, "arbeitnow"))
    except Exception as e:
        print(f"[arbeitnow] error: {e}")
    return out


async def fetch_remoteok():
    out = []
    try:
        async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await client.get("https://remoteok.com/api", timeout=30)
            r.raise_for_status()
            data = r.json()
        for j in data:
            if not isinstance(j, dict) or "id" not in j:
                continue
            rec = {
                "job_id": j.get("id"),
                "title": j.get("position"),
                "company": j.get("company"),
                "country": "GLOBAL_REMOTE",
                "location": j.get("location"),
                "remote": True,
                "description_text": j.get("description"),
                "salary_min": j.get("salary_min"),
                "salary_max": j.get("salary_max"),
                "posted_at": j.get("date"),
                "closing_date": None,
                "apply_url": j.get("url"),
            }
            out.append(normalize_record(rec, "remoteok"))
    except Exception as e:
        print(f"[remoteok] error: {e}")
    return out


async def fetch_weworkremotely_rss():
    out = []
    try:
        async with httpx.AsyncClient() as client:
            r = await client.get("https://weworkremotely.com/remote-jobs.rss", timeout=30)
            r.raise_for_status()
            root = ET.fromstring(r.text)
        for item in root.findall(".//item"):
            title = item.findtext("title") or ""
            link = item.findtext("link") or ""
            desc = item.findtext("description") or ""
            pub = item.findtext("pubDate")
            rec = {
                "job_id": None,
                "title": title,
                "company": "",
                "country": "GLOBAL_REMOTE",
                "location": "Remote",
                "remote": True,
                "description_text": desc,
                "salary_min": None,
                "salary_max": None,
                "posted_at": pub,
                "closing_date": None,
                "apply_url": link,
            }
            out.append(normalize_record(rec, "weworkremotely"))
    except Exception as e:
        print(f"[weworkremotely] error: {e}")
    return out


async def fetch_reliefweb():
    out = []
    appname = os.environ.get("RELIEFWEB_APPNAME", "applyallai")
    try:
        async with httpx.AsyncClient() as client:
            for offset in range(0, 1000, 100):
                url = f"https://api.reliefweb.int/v2/jobs?appname={appname}&limit=100&offset={offset}"
                r = await client.get(url, timeout=30)
                r.raise_for_status()
                data = r.json()
                page = data.get("data", []) or []
                if not page:
                    break
                for j in page:
                    f = j.get("fields", {}) or {}
                    countries = f.get("country") or []
                    country = None
                    if isinstance(countries, list) and countries:
                        c0 = countries[0] or {}
                        country = c0.get("iso2") or c0.get("name") or c0.get("iso3")
                    rec = {
                        "job_id": j.get("id"),
                        "title": f.get("title"),
                        "company": (f.get("source") or [{}])[0].get("name") if isinstance(f.get("source"), list) else f.get("source"),
                        "country": country,
                        "location": None,
                        "remote": False,
                        "description_text": f.get("body") or f.get("summary"),
                        "salary_min": None,
                        "salary_max": None,
                        "posted_at": (f.get("date") or {}).get("created"),
                        "closing_date": (f.get("date") or {}).get("closing"),
                        "apply_url": f.get("url"),
                    }
                    out.append(normalize_record(rec, "reliefweb"))
                if len(page) < 100:
                    break
    except Exception as e:
        print(f"[reliefweb] error: {e}")
    return out


async def fetch_usajobs():
    """Fetch USAJOBS public API with pagination.

    Requires USAJOBS_API_KEY and USAJOBS_USER_AGENT. Respects API limits and
    fails gracefully without affecting other sources.
    """
    out = []
    key = os.environ.get("USAJOBS_API_KEY")
    user_agent = os.environ.get("USAJOBS_USER_AGENT")
    if not key or not user_agent:
        # Missing credentials: skip without pretending source is active.
        return out
    try:
        headers = {
            "Authorization-Key": key,
            "User-Agent": user_agent,
            "Host": "data.usajobs.gov",
        }
        max_pages = 10  # safety cap (1000 results max at 100/page)
        async with httpx.AsyncClient(headers=headers) as client:
            for page in range(1, max_pages + 1):
                r = await client.get(
                    "https://data.usajobs.gov/api/search",
                    params={"ResultsPerPage": 100, "Page": page},
                    timeout=30,
                )
                if r.status_code == 429:
                    print("[usajobs] rate limited (429); stopping pagination")
                    break
                r.raise_for_status()
                data = r.json() or {}
                sr = data.get("SearchResult", {}) or {}
                items = sr.get("SearchResultItems", []) or []
                if not items:
                    break
                for item in items:
                    d = item.get("MatchedObjectDescriptor", {}) or {}
                    locs = d.get("PositionLocation", []) or []
                    location = locs[0].get("LocationName") if locs else None
                    rem = (d.get("UserArea") or {}).get("Details", {}).get("TeleworkEligible")
                    rec = {
                        "job_id": d.get("PositionID"),
                        "title": d.get("PositionTitle"),
                        "company": d.get("OrganizationName"),
                        "country": "US",
                        "location": location,
                        "remote": bool(rem) if rem is not None else ("remote" in str(location or "").lower()),
                        "description_text": (d.get("UserArea") or {}).get("Details", {}).get("JobSummary"),
                        "salary_min": (d.get("PositionRemuneration") or [{}])[0].get("MinimumRange"),
                        "salary_max": (d.get("PositionRemuneration") or [{}])[0].get("MaximumRange"),
                        "posted_at": d.get("PublicationStartDate"),
                        "closing_date": d.get("ApplicationCloseDate"),
                        "apply_url": d.get("PositionURI"),
                    }
                    out.append(normalize_record(rec, "usajobs"))
                total = int(sr.get("SearchResultCountAll") or 0)
                if page * 100 >= total:
                    break
    except Exception as e:
        print(f"[usajobs] error: {e}")
    return out


async def fetch_getonbrd():
    out = []
    try:
        async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
            for cat in ("programming", "data-science-analytics", "design-ux", "sysadmin-devops-qa"):
                r = await client.get(f"https://www.getonbrd.com/api/v0/categories/{cat}/jobs?per_page=100", timeout=30)
                if r.status_code != 200:
                    continue
                for item in r.json().get("data", []):
                    attr = item.get("attributes", {})
                    countries = attr.get("countries") or []
                    rec = {
                        "job_id": f"getonbrd:{item.get('id')}",
                        "title": attr.get("title"),
                        "company": (attr.get("company") or {}).get("data", {}).get("attributes", {}).get("name", ""),
                        "country": countries[0] if countries else ("GLOBAL_REMOTE" if attr.get("remote") else "CL"),
                        "location": ", ".join(countries) or "LATAM",
                        "remote": bool(attr.get("remote")),
                        "description_text": attr.get("description", ""),
                        "salary_min": attr.get("min_salary"),
                        "salary_max": attr.get("max_salary"),
                        "posted_at": attr.get("published_at"),
                        "apply_url": (item.get("links") or {}).get("public_url", ""),
                    }
                    out.append(normalize_record(rec, "getonbrd"))
    except Exception as e:
        print(f"[getonbrd] error: {e}")
    return out


async def fetch_portals(region_cfg):
    feeds = set(region_cfg.get("feeds", []))
    countries = {str(c).upper() for c in (region_cfg.get("countries", []) or [])}
    out = []
    tasks = []
    if "remotive" in feeds:
        tasks.append(fetch_remotive())
    if "arbeitnow" in feeds:
        tasks.append(fetch_arbeitnow())
    if "remoteok" in feeds:
        tasks.append(fetch_remoteok())
    if "weworkremotely" in feeds:
        tasks.append(fetch_weworkremotely_rss())
    if "reliefweb" in feeds:
        tasks.append(fetch_reliefweb())
    if "getonbrd" in feeds:
        tasks.append(fetch_getonbrd())
    # USAJOBS must run in default US discovery paths (explicit feed or US region).
    if "usajobs" in feeds or "US" in countries:
        tasks.append(fetch_usajobs())
    results = await asyncio.gather(*tasks, return_exceptions=True)
    for r in results:
        if isinstance(r, list):
            out.extend(r)
        elif isinstance(r, Exception):
            print(f"[portals] {r}")
    return out


# ---------- National / global public feeds ----------
async def fetch_arbeitsagentur():
    """German Bundesagentur fuer Arbeit job board (public API key)."""
    out = []
    ref = None
    try:
        headers = {
            "X-API-Key": "jobboerse-jobsuche",
            "User-Agent": "ApplyAllAI",
        }
        async with httpx.AsyncClient(headers=headers) as client:
            r = await client.get(
                "https://rest.arbeitsagentur.de/jobboerse/jobsuche-service/pc/v4/jobs",
                params={"size": 100},
                timeout=30,
            )
            r.raise_for_status()
            data = r.json()
        for j in data.get("stellenangebote", []) or []:
            if not isinstance(j, dict):
                continue
            ort = j.get("arbeitsort") or {}
            if not isinstance(ort, dict):
                ort = {}
            ref = j.get("refnr") or j.get("hashId")
            title = j.get("titel") or j.get("beruf")
            if not title:
                continue
            location = ort.get("ort") or ort.get("region") or ""
            apply_url = j.get("externeUrl")
            if not apply_url and ref:
                apply_url = f"https://www.arbeitsagentur.de/jobsuche/jobdetail/{ref}"
            rec = {
                "job_id": ref,
                "title": title,
                "company": j.get("arbeitgeber") or "",
                "country": "DE",
                "location": location,
                "remote": "remote" in str(location).lower()
                or "homeoffice" in str(j.get("arbeitszeit") or "").lower(),
                "description_text": j.get("stellenbeschreibung") or "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("aktuelleVeroeffentlichungsdatum")
                or j.get("veroeffentlichungsdatum"),
                "closing_date": None,
                "apply_url": apply_url or "",
            }
            out.append(normalize_record(rec, "arbeitsagentur"))
    except Exception as exc:
        print(f"[arbeitsagentur] error: {exc}")
    return out


async def fetch_jobtech():
    """Swedish JobTech Dev search API."""
    out = []
    try:
        async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await client.get(
                "https://jobsearch.api.jobtechdev.se/search",
                params={"limit": 100},
                timeout=30,
            )
            r.raise_for_status()
            data = r.json()
        for h in data.get("hits", []) or []:
            addr = h.get("workplace_address") or {}
            if not isinstance(addr, dict):
                addr = {}
            country = addr.get("country_code")
            if not country:
                raw_country = str(addr.get("country") or "")
                if "sverige" in raw_country.lower() or "sweden" in raw_country.lower():
                    country = "SE"
                else:
                    country = raw_country or None
            desc = h.get("description") or {}
            application = h.get("application_details") or {}
            headline = h.get("headline")
            location = addr.get("municipality") or addr.get("region") or addr.get("country")
            rec = {
                "job_id": h.get("id"),
                "title": headline,
                "company": (h.get("employer") or {}).get("name"),
                "country": country,
                "location": location,
                "remote": "remote" in str(headline or "").lower()
                or "remote" in str(desc.get("text") or "").lower(),
                "description_text": desc.get("text") if isinstance(desc, dict) else "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": h.get("publication_date"),
                "closing_date": h.get("application_deadline"),
                "apply_url": application.get("url") or h.get("webpage_url"),
            }
            out.append(normalize_record(rec, "jobtech"))
    except Exception as exc:
        print(f"[jobtech] error: {exc}")
    return out


async def fetch_mycareersfuture():
    """Singapore MyCareersFuture public jobs API."""
    out = []
    try:
        async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await client.get(
                "https://api.mycareersfuture.gov.sg/v2/jobs",
                params={"limit": 100},
                timeout=30,
            )
            r.raise_for_status()
            data = r.json()
        for j in data.get("results", []) or []:
            if not isinstance(j, dict):
                continue
            uuid = j.get("uuid") or j.get("id")
            company = j.get("postedCompany") or j.get("company") or {}
            if isinstance(company, dict):
                company_name = company.get("name")
            else:
                company_name = str(company)
            address = j.get("address") or {}
            if isinstance(address, dict):
                location = (
                    address.get("region")
                    or address.get("street")
                    or j.get("location")
                )
            else:
                location = str(address)
            meta = j.get("meta") or {}
            rec = {
                "job_id": uuid,
                "title": j.get("title"),
                "company": company_name,
                "country": "SG",
                "location": location,
                "remote": "remote" in str(location or "").lower(),
                "description_text": j.get("description") or "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("postedDate") or (meta.get("createdAt") if isinstance(meta, dict) else None),
                "closing_date": j.get("expiryDate"),
                "apply_url": j.get("applyUrl")
                or (f"https://www.mycareersfuture.gov.sg/job/{uuid}" if uuid else ""),
            }
            out.append(normalize_record(rec, "mycareersfuture"))
    except Exception as exc:
        print(f"[mycareersfuture] error: {exc}")
    return out


def _join_locations(value):
    if isinstance(value, list):
        parts = []
        for item in value:
            if isinstance(item, dict):
                parts.append(item.get("name") or "")
            elif item:
                parts.append(str(item))
        return ", ".join(p for p in parts if p)
    if value:
        return str(value)
    return ""


async def fetch_himalayas():
    """Himalayas remote jobs feed."""
    out = []
    try:
        async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await client.get("https://himalayas.app/jobs/api", timeout=30)
            r.raise_for_status()
            data = r.json()
        for j in data.get("jobs", []) or []:
            location = _join_locations(
                j.get("locationRestrictions") or j.get("locations")
            ) or "Remote"
            rec = {
                "job_id": j.get("guid") or j.get("id"),
                "title": j.get("title"),
                "company": j.get("companyName") or j.get("company"),
                "country": "GLOBAL_REMOTE",
                "location": location,
                "remote": True,
                "description_text": j.get("description") or j.get("excerpt") or "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("pubDate"),
                "closing_date": None,
                "apply_url": j.get("applicationLink") or j.get("url") or "",
            }
            out.append(normalize_record(rec, "himalayas"))
    except Exception as exc:
        print(f"[himalayas] error: {exc}")
    return out


async def fetch_jobicy():
    """Jobicy remote jobs feed."""
    out = []
    try:
        async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await client.get(
                "https://jobicy.com/api/v2/remote-jobs",
                params={"count": 100},
                timeout=30,
            )
            r.raise_for_status()
            data = r.json()
        for j in data.get("jobs", []) or []:
            rec = {
                "job_id": j.get("id"),
                "title": j.get("jobTitle"),
                "company": j.get("companyName"),
                "country": "GLOBAL_REMOTE",
                "location": j.get("jobGeo") or "Remote",
                "remote": True,
                "description_text": j.get("jobDescription") or "",
                "salary_min": j.get("annualSalaryMin"),
                "salary_max": j.get("annualSalaryMax"),
                "posted_at": j.get("pubDate"),
                "closing_date": None,
                "apply_url": j.get("url") or "",
            }
            out.append(normalize_record(rec, "jobicy"))
    except Exception as exc:
        print(f"[jobicy] error: {exc}")
    return out


async def fetch_workingnomads():
    """Working Nomads remote jobs feed."""
    out = []
    try:
        async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
            r = await client.get("https://workingnomads.com/api/external", timeout=30)
            r.raise_for_status()
            data = r.json()
        jobs = data if isinstance(data, list) else data.get("jobs", [])
        for j in jobs or []:
            if not isinstance(j, dict):
                continue
            rec = {
                "job_id": j.get("id"),
                "title": j.get("title"),
                "company": j.get("company_name") or j.get("company"),
                "country": "GLOBAL_REMOTE",
                "location": j.get("location") or "Remote",
                "remote": True,
                "description_text": j.get("description") or "",
                "salary_min": None,
                "salary_max": None,
                "posted_at": j.get("pub_date") or j.get("published"),
                "closing_date": None,
                "apply_url": j.get("url") or "",
            }
            out.append(normalize_record(rec, "workingnomads"))
    except Exception as exc:
        print(f"[workingnomads] error: {exc}")
    return out


async def fetch_themuse():
    """The Muse public jobs API (paginated)."""
    out = []
    try:
        async with httpx.AsyncClient(headers={"User-Agent": "ApplyAllAI"}) as client:
            for page in range(1, 4):
                try:
                    r = await client.get(
                        "https://www.themuse.com/api/public/jobs",
                        params={"page": page},
                        timeout=30,
                    )
                    r.raise_for_status()
                    data = r.json()
                except Exception as exc:
                    print(f"[themuse] page {page} -> {exc}")
                    break
                results = data.get("results", []) or []
                for j in results:
                    company = j.get("company") or {}
                    company_name = (
                        company.get("name") if isinstance(company, dict) else company
                    )
                    location = _join_locations(j.get("locations"))
                    refs = j.get("refs") or {}
                    rec = {
                        "job_id": j.get("id"),
                        "title": j.get("name"),
                        "company": company_name,
                        "country": None,
                        "location": location,
                        "remote": "remote" in location.lower(),
                        "description_text": j.get("contents") or "",
                        "salary_min": None,
                        "salary_max": None,
                        "posted_at": j.get("publication_date"),
                        "closing_date": None,
                        "apply_url": refs.get("landing_page") if isinstance(refs, dict) else None,
                    }
                    out.append(normalize_record(rec, "themuse"))
                if not results:
                    break
    except Exception as exc:
        print(f"[themuse] error: {exc}")
    return out


async def fetch_jooble():
    """Jooble aggregator is disabled (zero-paid-API compliance)."""
    return []


async def fetch_adzuna():
    """Adzuna aggregator is disabled (zero-paid-API compliance)."""
    return []


async def fetch_reed():
    """Reed.co.uk API is disabled (zero-paid-API compliance)."""
    return []


# Free zero-key national/global sources only. Jooble, Adzuna and Reed are
# deliberately absent: they are disabled paid third-party job APIs.
NATIONAL_SOURCES = {
    "arbeitsagentur": fetch_arbeitsagentur,
    "jobtech": fetch_jobtech,
    "mycareersfuture": fetch_mycareersfuture,
    "himalayas": fetch_himalayas,
    "jobicy": fetch_jobicy,
    "workingnomads": fetch_workingnomads,
    "themuse": fetch_themuse,
}

# Run national feeds once for the global snapshot, and a relevant subset when a
# region is fetched on its own (e.g. manual/scheduled regional runs).
REGION_NATIONAL_SOURCES = {
    "global_snapshot": list(NATIONAL_SOURCES),
    "europe": ["arbeitsagentur", "jobtech"],
    "americas": [],
    "mena": [],
    "apac": ["mycareersfuture"],
    "africa_remote": [],
}


async def fetch_national_sources(region_name, chunk=0, chunks=1):
    """Fetch public national/global feeds for a region, isolating failures."""
    names = REGION_NATIONAL_SOURCES.get(region_name, [])
    if not names:
        return []
    # Global snapshot runs as N chunks; the feeds are not chunkable, so run
    # them once in the first chunk to avoid N-fold duplicate API consumption.
    if region_name == "global_snapshot" and chunks > 1 and chunk != 0:
        return []

    selected = []
    for name in names:
        fn = NATIONAL_SOURCES.get(name)
        if fn:
            selected.append((name, fn()))
    if not selected:
        return []

    results = await asyncio.gather(
        *(coro for _name, coro in selected), return_exceptions=True
    )
    out = []
    for (name, _coro), result in zip(selected, results):
        if isinstance(result, list):
            out.extend(result)
        elif isinstance(result, Exception):
            print(f"[{name}] {result}")
    return out


async def fetch_region_async(region_name, chunk=0, chunks=1, lookback_days=3, source_filter=None):
    regions = load_regions()
    region_cfg = dict(regions["regions"].get(region_name, {}) or {})
    source_filter = (source_filter or "all").strip().lower()
    out = []

    def _source_enabled(name: str) -> bool:
        return source_filter in ("", "all", name.lower())

    if region_name == "global_snapshot":
        # Layer a: stapply global snapshot (chunkable, incremental)
        if _source_enabled("stapply") or _source_enabled("stapply_parquet"):
            out.extend(fetch_stapply(None, chunk=chunk, chunks=chunks, lookback_days=lookback_days))
        # Layer b: ATS boards are chunkable by slug, so every matrix chunk polls
        # its own slice of the discovered catalog.
        if _source_enabled("ats"):
            try:
                slugs = load_slugs()
                ats_records = await fetch_ats_all(slugs, chunk=chunk, chunks=chunks)
                if source_filter not in ("", "all", "ats"):
                    ats_records = [r for r in ats_records if str(r.get("source", "")).lower() == source_filter]
                out.extend(ats_records)
            except Exception as e:
                print(f"[ats] {e}")
        # Layer c: portals and national APIs are single calls, not chunkable, so
        # run them once in the first chunk instead of hitting them six times.
        if chunk == 0:
            # Layer c: global remote portals once
            try:
                portal_cfg = {"feeds": ["remotive", "arbeitnow", "remoteok", "weworkremotely"], "countries": []}
                portal_records = await fetch_portals(portal_cfg)
                if source_filter not in ("", "all"):
                    portal_records = [r for r in portal_records if str(r.get("source", "")).lower() == source_filter]
                out.extend(portal_records)
            except Exception as e:
                print(f"[portals] {e}")
            try:
                national_records = await fetch_national_sources(region_name, chunk=chunk, chunks=chunks)
                if source_filter not in ("", "all"):
                    national_records = [r for r in national_records if str(r.get("source", "")).lower() == source_filter]
                out.extend(national_records)
            except Exception as e:
                print(f"[national] {e}")
    else:
        # Regional runs: only jobspy + configured portals + regional feeds
        if _source_enabled("jobspy"):
            try:
                out.extend(fetch_jobspy(region_name, region_cfg))
            except Exception as e:
                print(f"[jobspy] {e}")
        if _source_enabled("portals") or any(_source_enabled(f) for f in region_cfg.get("feeds", [])) or source_filter in ("", "all", "usajobs"):
            try:
                portal_records = await fetch_portals(region_cfg)
                if source_filter not in ("", "all", "portals"):
                    portal_records = [r for r in portal_records if str(r.get("source", "")).lower() == source_filter]
                out.extend(portal_records)
            except Exception as e:
                print(f"[portals] {e}")
        if chunk == 0:
            try:
                national_records = await fetch_national_sources(region_name, chunk=chunk, chunks=chunks)
                if source_filter not in ("", "all"):
                    national_records = [r for r in national_records if str(r.get("source", "")).lower() == source_filter]
                out.extend(national_records)
            except Exception as e:
                print(f"[national] {e}")

    for r in out:
        if not r.get("country"):
            inferred = infer_country_from_location(r.get("location"))
            if inferred:
                r["country"] = inferred
            else:
                r["country"] = "GLOBAL_REMOTE" if r.get("remote") else "UNKNOWN"
    return out


def fetch_region(region_name, chunk=0, chunks=1, lookback_days=3, source_filter=None):
    return asyncio.run(
        fetch_region_async(
            region_name,
            chunk=chunk,
            chunks=chunks,
            lookback_days=lookback_days,
            source_filter=source_filter,
        )
    )


def write_jsonl(records, path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as f:
        for r in records:
            f.write(json.dumps(r, default=str, ensure_ascii=False) + "\n")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--region", default="global_snapshot")
    parser.add_argument("--country", default="", help="Optional ISO country code filter (post-fetch)")
    parser.add_argument("--source", default="all", help="Optional source filter (e.g. usajobs, greenhouse, ats, portals)")
    parser.add_argument("--career-family", default="all", help="Accepted for workflow compatibility; fetch stage is source-oriented")
    parser.add_argument("--chunk", type=int, default=0)
    parser.add_argument("--chunks", type=int, default=1)
    parser.add_argument("--lookback-days", type=int, default=3)
    parser.add_argument("--full-refresh", action="store_true", help="Use full lookback window")
    parser.add_argument("--incremental", action="store_true", help="Use incremental lookback window")
    parser.add_argument("--output", default=None)
    args = parser.parse_args()

    if args.full_refresh and args.incremental:
        raise SystemExit("Use only one of --full-refresh or --incremental")
    lookback_days = args.lookback_days
    if args.full_refresh:
        lookback_days = 0
    elif args.incremental:
        lookback_days = args.lookback_days

    records = fetch_region(
        args.region,
        chunk=args.chunk,
        chunks=args.chunks,
        lookback_days=lookback_days,
        source_filter=args.source,
    )

    country = (args.country or "").strip().upper()
    if country:
        records = [r for r in records if str(r.get("country") or "").upper() == country]

    if args.output:
        out_path = Path(args.output)
    else:
        suffix = f"_{country.lower()}" if country else ""
        out_path = ROOT / "data" / f"fetched_{args.region}{suffix}.jsonl"
    write_jsonl(records, out_path)
    print(
        f"Fetched {len(records)} records -> {out_path} "
        f"(region={args.region}, country={country or 'all'}, source={args.source}, "
        f"career_family={args.career_family}, lookback_days={lookback_days})"
    )


if __name__ == "__main__":
    main()
