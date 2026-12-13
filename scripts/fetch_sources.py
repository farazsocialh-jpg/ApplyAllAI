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
from datetime import datetime, date
from pathlib import Path
from typing import Any, Dict, List

import httpx

ROOT = Path(__file__).resolve().parents[1]
REGIONS_PATH = ROOT / "data" / "regions.json"
SLUGS_PATH = ROOT / "data" / "company_slugs.json"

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
}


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


def normalize_record(rec: Dict[str, Any], source: str) -> Dict[str, Any]:
    job_id = rec.get("job_id") or rec.get("id") or rec.get("global_id") or rec.get("uuid")
    if not job_id:
        import hashlib
        base = (rec.get("apply_url") or rec.get("url") or "") + "|" + (rec.get("title") or "")
        job_id = hashlib.md5(base.encode()).hexdigest()
    return {
        "job_id": str(job_id),
        "title": rec.get("title") or rec.get("job_title") or "",
        "company": rec.get("company") or rec.get("company_name") or rec.get("employer") or "",
        "country": normalize_country(rec.get("country") or rec.get("country_iso") or rec.get("country_code") or rec.get("location_country")),
        "category": rec.get("category") or rec.get("job_category") or "",
        "location": rec.get("location") or rec.get("location_name") or "",
        "remote": to_bool(rec.get("remote") if rec.get("remote") is not None else rec.get("is_remote")),
        "description_text": rec.get("description") or rec.get("description_text") or rec.get("descriptionPlain") or "",
        "salary_min": to_float(rec.get("salary_min")),
        "salary_max": to_float(rec.get("salary_max")),
        "posted_at": normalize_date(rec.get("posted_at") or rec.get("date") or rec.get("published_at") or rec.get("created_at") or rec.get("releasedDate")),
        "closing_date": normalize_date(rec.get("closing_date") or rec.get("application_deadline") or rec.get("deadline")),
        "apply_url": rec.get("apply_url") or rec.get("url") or rec.get("absolute_url") or rec.get("hostedUrl") or rec.get("jobUrl") or "",
        "source": source,
    }


def load_regions():
    return json.loads(REGIONS_PATH.read_text(encoding="utf-8"))


def load_slugs():
    return json.loads(SLUGS_PATH.read_text(encoding="utf-8"))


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


async def fetch_greenhouse(slugs):
    out = []
    async with httpx.AsyncClient() as client:
        for slug in slugs:
            data = await _get(client, f"https://boards-api.greenhouse.io/v1/boards/{slug}/jobs?content=true")
            if not data:
                continue
            for j in data.get("jobs", []):
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": None,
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


async def fetch_lever(slugs):
    out = []
    async with httpx.AsyncClient() as client:
        for slug in slugs:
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


async def fetch_ashby(slugs):
    out = []
    async with httpx.AsyncClient() as client:
        for slug in slugs:
            data = await _get(client, f"https://api.ashbyhq.com/posting-api/job-board/{slug}")
            if not data:
                continue
            for j in data.get("jobs", []) or []:
                rec = {
                    "job_id": j.get("id"),
                    "title": j.get("title"),
                    "company": slug,
                    "country": None,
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


async def fetch_workable(slugs):
    out = []
    async with httpx.AsyncClient() as client:
        for slug in slugs:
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


async def fetch_smartrecruiters(slugs):
    out = []
    async with httpx.AsyncClient() as client:
        for slug in slugs:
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


async def fetch_ats_all(slugs):
    out = []
    out += await fetch_greenhouse(slugs.get("greenhouse", []))
    out += await fetch_lever(slugs.get("lever", []))
    out += await fetch_ashby(slugs.get("ashby", []))
    out += await fetch_workable(slugs.get("workable", []))
    out += await fetch_smartrecruiters(slugs.get("smartrecruiters", []))
    return out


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
    countries = region_cfg.get("countries", [])
    country_names = regions.get("jobspy_country_indeed", {})
    for country in countries:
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
                    search_term="jobs",
                    location=location_query,
                    results_wanted=15,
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
        url = f"https://api.reliefweb.int/v2/jobs?appname={appname}&limit=100"
        async with httpx.AsyncClient() as client:
            r = await client.get(url, timeout=30)
            r.raise_for_status()
            data = r.json()
        for j in data.get("data", []):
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
    except Exception as e:
        print(f"[reliefweb] error: {e}")
    return out


async def fetch_usajobs():
    out = []
    key = os.environ.get("USAJOBS_API_KEY")
    if not key:
        return out
    try:
        headers = {
            "Authorization-Key": key,
            "User-Agent": os.environ.get("USAJOBS_USER_AGENT", "applyallai@example.com"),
        }
        async with httpx.AsyncClient(headers=headers) as client:
            r = await client.get("https://data.usajobs.gov/api/search?ResultsPerPage=100", timeout=30)
            r.raise_for_status()
            data = r.json()
        for item in data.get("SearchResult", {}).get("SearchResultItems", []):
            d = item.get("MatchedObjectDescriptor", {})
            locs = d.get("PositionLocation", []) or []
            country = "US"
            location = locs[0].get("LocationName") if locs else None
            rec = {
                "job_id": d.get("PositionID"),
                "title": d.get("PositionTitle"),
                "company": d.get("OrganizationName"),
                "country": country,
                "location": location,
                "remote": "remote" in str(location or "").lower(),
                "description_text": d.get("UserArea", {}).get("Details", {}).get("JobSummary"),
                "salary_min": (d.get("PositionRemuneration") or [{}])[0].get("MinimumRange"),
                "salary_max": (d.get("PositionRemuneration") or [{}])[0].get("MaximumRange"),
                "posted_at": d.get("PublicationStartDate"),
                "closing_date": d.get("ApplicationCloseDate"),
                "apply_url": d.get("PositionURI"),
            }
            out.append(normalize_record(rec, "usajobs"))
    except Exception as e:
        print(f"[usajobs] error: {e}")
    return out


async def fetch_portals(region_cfg):
    feeds = region_cfg.get("feeds", [])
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
    # usajobs only for americas
    if "usajobs" in feeds or region_cfg.get("countries", []) and "US" in region_cfg.get("countries", []):
        tasks.append(fetch_usajobs())
    results = await asyncio.gather(*tasks, return_exceptions=True)
    for r in results:
        if isinstance(r, list):
            out.extend(r)
        elif isinstance(r, Exception):
            print(f"[portals] {r}")
    return out


async def fetch_region_async(region_name, chunk=0, chunks=1, lookback_days=3):
    regions = load_regions()
    region_cfg = regions["regions"].get(region_name, {})
    out = []

    if region_name == "global_snapshot":
        # Layer a: stapply global snapshot (incremental)
        out.extend(fetch_stapply(None, chunk=chunk, chunks=chunks, lookback_days=lookback_days))
        # Layer b: ATS (global only)
        try:
            slugs = load_slugs()
            out.extend(await fetch_ats_all(slugs))
        except Exception as e:
            print(f"[ats] {e}")
        # Global remote portals once
        try:
            out.extend(await fetch_portals({"feeds": ["remotive", "arbeitnow", "remoteok", "weworkremotely"], "countries": []}))
        except Exception as e:
            print(f"[portals] {e}")
    else:
        # Regional runs: only jobspy + configured portals
        try:
            out.extend(fetch_jobspy(region_name, region_cfg))
        except Exception as e:
            print(f"[jobspy] {e}")
        try:
            out.extend(await fetch_portals(region_cfg))
        except Exception as e:
            print(f"[portals] {e}")

    for r in out:
        if not r.get("country"):
            inferred = infer_country_from_location(r.get("location"))
            if inferred:
                r["country"] = inferred
            else:
                r["country"] = "GLOBAL_REMOTE" if r.get("remote") else "UNKNOWN"
    return out


def fetch_region(region_name, chunk=0, chunks=1, lookback_days=3):
    return asyncio.run(fetch_region_async(region_name, chunk=chunk, chunks=chunks, lookback_days=lookback_days))


def write_jsonl(records, path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as f:
        for r in records:
            f.write(json.dumps(r, default=str, ensure_ascii=False) + "\n")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--region", default="global_snapshot")
    parser.add_argument("--lookback-days", type=int, default=3)
    parser.add_argument("--output", default=None)
    args = parser.parse_args()
    records = fetch_region(args.region, lookback_days=args.lookback_days)
    if args.output:
        out_path = Path(args.output)
    else:
        out_path = ROOT / "data" / f"fetched_{args.region}.jsonl"
    write_jsonl(records, out_path)
    print(f"Fetched {len(records)} records -> {out_path}")


if __name__ == "__main__":
    main()
