#!/usr/bin/env python3
"""Reusable GCC employer ATS adapters (zero-key, public endpoints only).

Reads ``data/gcc_employers.json`` and fetches jobs from each verified GCC
employer careers/ATS endpoint.  Every employer is isolated: a 403, timeout or
HTML-only page never crashes the run and is recorded as its own source
execution in the manifest for per-employer health reporting.

Use ``python3 scripts/gcc_ats.py --dry-run --limit 3`` for the smoke table.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import re
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any
from urllib.parse import quote, urljoin, urlparse

import httpx
from bs4 import BeautifulSoup

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import fetch_sources  # noqa: E402
import html_text  # noqa: E402
import source_runtime  # noqa: E402
from source_runtime import BLOCKED_EXTERNAL, FAILED, SourceRun, request_with_retry  # noqa: E402

REGISTRY_PATH = ROOT / "data" / "gcc_employers.json"
GCC_COUNTRIES = ("QA", "AE", "SA", "KW", "BH", "OM")
DEFAULT_LIMIT = 200
DEFAULT_CONCURRENCY = 8
USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/124 Safari/537.36"
BLOCKED_STATUSES = {401, 403, 429}

PRIMARY_ADAPTERS = {
    "oracle_recruiting_cloud",
    "smartrecruiters",
    "lever",
    "successfactors",
    "sniperhire",
}
SECONDARY_ADAPTERS = {"taleo", "teamtailor", "workday", "phenom", "avature"}

# Nationalization / work-authorization signals stated in the posting text.
# Open roles without these signals are never dropped or filtered.
NATIONALIZATION_PATTERNS: list[tuple[str, str, re.Pattern[str]]] = [
    ("Emiratisation", "Emirati only", re.compile(r"\bemirat(?:i|isation|ization|is(?:e|ed|ing))\b|\bemirati\s+(?:only|nationals?)\b|\buae\s+nationals?\b", re.I)),
    ("Saudization", "Saudi national", re.compile(r"\bsaud(?:i[sz]ation|ization)\b|\bsaudi\s+nationals?\b|\bsaudi\s+only\b|\bksa\s+nationals?\b", re.I)),
    ("Qatarisation", "Qatari national", re.compile(r"\bqatari[sz](?:ation|ization)\b|\bqatari\s+nationals?\b|\bqatari\s+only\b", re.I)),
    ("Kuwaitisation", "Kuwaiti national", re.compile(r"\bkuwaiti[sz](?:ation|ization)\b|\bkuwaiti\s+nationals?\b|\bkuwaiti\s+only\b", re.I)),
    ("Bahrainisation", "Bahraini national", re.compile(r"\bbahraini[sz](?:ation|ization)\b|\bbahraini\s+nationals?\b|\bbahraini\s+only\b", re.I)),
    ("Omanisation", "Omani national", re.compile(r"\bomani[sz](?:ation|ization)\b|\bomani\s+nationals?\b|\bomani\s+only\b", re.I)),
]


class GccHttpError(Exception):
    """Raised when an employer endpoint returns a non-success HTTP status."""

    def __init__(self, status: int, message: str = "") -> None:
        super().__init__(message or f"HTTP {status}")
        self.status = status


class AdapterNote(Exception):
    """Non-fatal adapter result (for example JS-only or empty listing page)."""

    def __init__(self, status: int, note: str) -> None:
        super().__init__(note)
        self.status = status
        self.note = note


def load_registry(path: Path | str | None = None) -> list[dict[str, Any]]:
    target = Path(path) if path else REGISTRY_PATH
    data = json.loads(target.read_text(encoding="utf-8"))
    employers = data.get("employers", data) if isinstance(data, dict) else data
    return [e for e in employers if isinstance(e, dict) and e.get("name") and e.get("endpoint")]


def slugify(value: str) -> str:
    return re.sub(r"[^a-z0-9]+", "_", str(value or "").lower()).strip("_") or "employer"


def source_id_for(employer: dict[str, Any]) -> str:
    return f"gcc_{slugify(employer.get('ats', 'ats'))}_{slugify(employer.get('name', ''))}"


def detect_nationalization(text: str) -> list[dict[str, str]]:
    """Return explicit nationalization signals with the matched phrase."""
    source = text or ""
    signals: list[dict[str, str]] = []
    for scheme, label, pattern in NATIONALIZATION_PATTERNS:
        match = pattern.search(source)
        if match:
            signals.append({
                "scheme": scheme,
                "label": label,
                "quote": " ".join(match.group(0).split()),
            })
    return signals


def apply_nationalization(record: dict[str, Any], title: str, description: str) -> None:
    """Tag national-only signals into existing eligibility/work-auth fields."""
    signals = detect_nationalization(f"{title or ''}\n{description or ''}")
    if not signals:
        return
    evidence = [
        f"{item['scheme']} signal ({item['label']}): \"{item['quote']}\"" for item in signals
    ]
    existing = record.get("work_authorization_evidence")
    if not isinstance(existing, list):
        existing = []
    for line in evidence:
        if line not in existing:
            existing.append(line)
    record["work_authorization_evidence"] = existing
    record["eligibility_evidence"] = [
        {
            "source": item["scheme"],
            "method": "nationalization_pattern",
            "label": item["label"],
            "quote": item["quote"],
        }
        for item in signals
    ]
    record["eligibility_blockers"] = [f"national_only:{item['scheme'].lower()}" for item in signals]
    record["eligibility"] = "UNCLEAR"
    record["nationalization_signals"] = [item["scheme"] for item in signals]


# ---------- HTTP helpers ----------

async def _get(client: httpx.AsyncClient, url: str, *, method: str = "GET", timeout: float = 15.0, **kwargs: Any) -> httpx.Response:
    response = await request_with_retry(
        client, method, url, timeout=timeout, max_attempts=2, **kwargs
    )
    status = int(getattr(response, "status_code", 0) or 0)
    if status in BLOCKED_STATUSES:
        raise GccHttpError(status, f"HTTP {status} blocked/rate-limited")
    if status >= 400:
        raise GccHttpError(status, f"HTTP {status}")
    return response


def _strip_html(value: Any, max_chars: int = 40000) -> str:
    if not value:
        return ""
    try:
        return html_text.html_to_markdown(str(value), max_chars=max_chars)
    except Exception:
        return " ".join(str(value).split())[:max_chars]


def _soup_text(html: str, max_chars: int = 20000) -> str:
    soup = BeautifulSoup(html or "", "html.parser")
    for tag in soup(["script", "style", "noscript", "svg", "header", "footer", "nav"]):
        tag.decompose()
    main = soup.find("main") or soup.find("article") or soup.body or soup
    text = " ".join(main.get_text(" ", strip=True).split())
    return text[:max_chars]


def _same_host_base(endpoint: str, scheme: str = "https") -> str:
    raw = str(endpoint or "").strip()
    if raw.startswith("http://") or raw.startswith("https://"):
        raw = raw.split("://", 1)[1]
    return f"{scheme}://{raw}".rstrip("/")


# ---------- Primary adapters ----------

async def _adapter_oracle(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    endpoint = str(emp.get("endpoint") or "")
    base = _same_host_base(endpoint)
    if "oraclecloud" not in urlparse(base).netloc:
        raise AdapterNote(200, f"endpoint {endpoint} is an HTML careers page, not an Oracle REST host")
    site = str(emp.get("site") or "CX")
    perf = min(max(limit, 1), 50)
    requisitions: list[dict[str, Any]] = []
    offset = 0
    total = None
    status = 200
    while len(requisitions) < limit and offset < 500:
        url = (
            f"{base}/hcmRestApi/resources/latest/recruitingCEJobRequisitions"
            f"?onlyData=true&expand=requisitionList&finder=findReqs;siteNumber={quote(site)}"
            f"&limit={perf}&offset={offset}"
        )
        response = await _get(client, url, timeout=20)
        status = response.status_code
        try:
            payload = response.json()
        except Exception as exc:
            raise AdapterNote(status, f"invalid Oracle JSON: {exc}")
        items = payload.get("items") or []
        page_reqs = list((items[0] if items else {}).get("requisitionList") or [])
        if total is None:
            total = int((items[0] if items else {}).get("TotalJobsCount") or len(page_reqs))
        if not page_reqs:
            break
        requisitions.extend(page_reqs)
        offset += len(page_reqs)
        if total is not None and offset >= total:
            break
    requisitions = requisitions[:limit]

    sem = asyncio.Semaphore(6)

    async def detail(req: dict[str, Any]) -> dict[str, Any] | None:
        rid = req.get("Id")
        if not rid:
            return None
        durl = (
            f"{base}/hcmRestApi/resources/latest/recruitingCEJobRequisitionDetails"
            f"?finder=ById;Id={quote(str(rid))},siteNumber={quote(site)}&onlyData=true"
        )
        async with sem:
            try:
                r = await _get(client, durl, timeout=15)
                data = r.json()
                items = data.get("items") or []
                return items[0] if items and isinstance(items[0], dict) else None
            except Exception:
                return None

    details = await asyncio.gather(*(detail(req) for req in requisitions), return_exceptions=True)
    records: list[dict[str, Any]] = []
    for req, det in zip(requisitions, details):
        d = det if isinstance(det, dict) else {}
        rid = str(d.get("Id") or req.get("Id") or "")
        title = fetch_sources.clean_text(d.get("Title") or req.get("Title") or "")
        if not title:
            continue
        description_parts = [
            d.get("ExternalDescriptionStr"),
            d.get("ExternalResponsibilitiesStr"),
            d.get("ExternalQualificationsStr"),
        ]
        description = "\n\n".join(_strip_html(part) for part in description_parts if part)
        if not description:
            description = _strip_html(req.get("ShortDescriptionStr") or "")
        location = fetch_sources.clean_text(d.get("PrimaryLocation") or req.get("PrimaryLocation") or "")
        country = fetch_sources.normalize_country(
            d.get("PrimaryLocationCountry") or req.get("PrimaryLocationCountry")
        ) or emp.get("country")
        workplace = str(d.get("WorkplaceType") or "").lower()
        remote = "remote" in workplace or "remote" in location.lower()
        apply_url = f"{base}/hcmUI/CandidateExperience/en/sites/{quote(site)}/job/{quote(rid)}" if rid else ""
        records.append({
            "job_id": rid or apply_url,
            "title": title,
            "company": emp["name"],
            "country": country,
            "country_hint": emp.get("country"),
            "location": location,
            "remote": remote,
            "description": description,
            "posted_at": d.get("ExternalPostedStartDate") or req.get("PostedDate"),
            "closing_date": d.get("ExternalPostedEndDate") or req.get("PostingEndDate"),
            "apply_url": apply_url,
        })
    note = "" if records else "Oracle list returned no requisitions"
    return records, status, note


async def _adapter_smartrecruiters(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    endpoint = str(emp.get("endpoint") or "")
    parsed = urlparse(_same_host_base(endpoint))
    parts = [p for p in parsed.path.split("/") if p]
    slug = parts[-1] if parts else str(emp.get("name") or "").replace(" ", "")
    postings: list[dict[str, Any]] = []
    offset = 0
    status = 200
    page_size = min(max(limit, 1), 100)
    while len(postings) < limit:
        url = (
            f"https://api.smartrecruiters.com/v1/companies/{quote(slug)}/postings"
            f"?limit={page_size}&offset={offset}"
        )
        response = await _get(client, url, timeout=20)
        status = response.status_code
        payload = response.json()
        content = payload.get("content") or []
        if not content:
            break
        postings.extend(content)
        offset += len(content)
        total = int(payload.get("totalFound") or 0)
        if total and offset >= total:
            break
    postings = postings[:limit]
    sem = asyncio.Semaphore(fetch_sources.SMARTRECRUITERS_DETAIL_CONCURRENCY)
    details = await asyncio.gather(
        *(
            fetch_sources._smartrecruiters_detail(
                client, fetch_sources._smartrecruiters_detail_url(slug, job), sem
            )
            for job in postings
        ),
        return_exceptions=True,
    )
    records: list[dict[str, Any]] = []
    for job, detail in zip(postings, details):
        d = detail if isinstance(detail, dict) else {}
        loc = d.get("location") or job.get("location") or {}
        company_slug = (d.get("company") or {}).get("identifier") or (job.get("company") or {}).get("identifier") or slug
        job_id = d.get("id") or job.get("id")
        description = fetch_sources._smartrecruiters_description(d) or fetch_sources._smartrecruiters_description(job)
        records.append({
            "job_id": job_id,
            "title": d.get("name") or job.get("name"),
            "company": emp["name"],
            "country": fetch_sources.normalize_country(loc.get("country")) or emp.get("country"),
            "country_hint": emp.get("country"),
            "location": loc.get("city") or loc.get("fullLocation") or "",
            "remote": fetch_sources.to_bool(d.get("remote") if d.get("remote") is not None else job.get("remote")),
            "description": description,
            "posted_at": d.get("releasedDate") or job.get("releasedDate"),
            "apply_url": fetch_sources._smartrecruiters_posting_url(
                company_slug, job_id, d.get("applyUrl"), d.get("postingUrl")
            ),
        })
    note = "" if records else "SmartRecruiters returned no postings"
    return records, status, note


async def _adapter_lever(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    endpoint = str(emp.get("endpoint") or "")
    parsed = urlparse(_same_host_base(endpoint))
    parts = [p for p in parsed.path.split("/") if p]
    slug = parts[-1] if parts else str(emp.get("name") or "")
    url = f"https://api.lever.co/v0/postings/{quote(slug)}?mode=json"
    response = await _get(client, url, timeout=20)
    payload = response.json()
    items = payload if isinstance(payload, list) else payload.get("data", [])
    records: list[dict[str, Any]] = []
    for job in items[:limit]:
        cats = job.get("categories") or {}
        location = cats.get("location") or ""
        description = "\n\n".join(
            part for part in [job.get("descriptionPlain"), job.get("additionalPlain")] if part
        ) or _strip_html(job.get("description") or "")
        records.append({
            "job_id": job.get("id"),
            "title": job.get("text"),
            "company": emp["name"],
            "country": emp.get("country"),
            "country_hint": emp.get("country"),
            "location": location,
            "remote": "remote" in str(location).lower(),
            "description": description,
            "posted_at": job.get("createdAt"),
            "apply_url": job.get("hostedUrl") or job.get("applyUrl"),
        })
    note = "" if records else "Lever returned no postings"
    return records, response.status_code, note


def _sf_job_links(html: str, base_url: str) -> list[tuple[str, str]]:
    soup = BeautifulSoup(html or "", "html.parser")
    found: list[tuple[str, str]] = []
    seen: set[str] = set()
    for anchor in soup.find_all("a", href=True):
        href = str(anchor.get("href") or "").strip()
        if not href or href.startswith("#") or href.startswith("javascript:"):
            continue
        low = href.lower()
        if "/job/" not in low and "/jobs/" not in low:
            continue
        if any(b in low for b in ("/search", "cookie", "privacy", "login")):
            continue
        absolute = fetch_sources.clean_apply_url(urljoin(base_url, href))
        if not absolute or absolute in seen:
            continue
        seen.add(absolute)
        title = " ".join(anchor.get_text(" ", strip=True).split())
        found.append((absolute, title))
    return found


async def _adapter_successfactors(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    endpoints = [str(emp.get("endpoint") or "")]
    if emp.get("website"):
        endpoints.append(str(emp.get("website")))
    links: list[tuple[str, str]] = []
    seen: set[str] = set()
    status = 200
    last_note = ""
    for endpoint in endpoints:
        base = _same_host_base(endpoint)
        host_links: list[tuple[str, str]] = []
        startrow = 0
        for _page in range(3):
            url = f"{base}/search/?q=&locationsearch=&startrow={startrow}"
            try:
                response = await _get(client, url, timeout=20)
                status = response.status_code
                last_note = ""
            except GccHttpError as exc:
                last_note = str(exc)
                break
            page_links = _sf_job_links(response.text, str(response.url))
            new_links = [item for item in page_links if item[0] not in {l[0] for l in host_links}]
            if not new_links:
                break
            host_links.extend(new_links)
            startrow += max(len(page_links), 25)
            if len(host_links) >= limit:
                break
        if not host_links:
            try:
                sm = await _get(client, f"{base}/sitemap.xml", timeout=15)
                for loc in re.findall(r"<loc>\s*([^<\s]+)\s*</loc>", sm.text, re.I):
                    lowered = loc.lower()
                    if "/job/" in lowered or "/jobs/" in lowered:
                        host_links.append((fetch_sources.clean_apply_url(loc), ""))
                        if len(host_links) >= limit:
                            break
            except Exception:
                pass
        for absolute, title in host_links:
            if absolute in seen:
                continue
            seen.add(absolute)
            links.append((absolute, title))
        if links:
            break
        if not last_note:
            last_note = "no job links in SuccessFactors search/sitemap HTML (JS-rendered?)"

    links = links[:limit]
    sem = asyncio.Semaphore(6)

    async def detail(item: tuple[str, str]) -> dict[str, str]:
        url, title = item
        async with sem:
            try:
                r = await _get(client, url, timeout=15)
                soup = BeautifulSoup(r.text or "", "html.parser")
                page_title = ""
                for selector in ("h1", "h2"):
                    tag = soup.find(selector)
                    if tag and tag.get_text(strip=True):
                        page_title = " ".join(tag.get_text(" ", strip=True).split())
                        break
                if not page_title and soup.title:
                    page_title = " ".join(soup.title.get_text(" ", strip=True).split())
                return {"title": title or page_title, "description": _soup_text(r.text or "")}
            except Exception:
                return {"title": title, "description": ""}

    details = await asyncio.gather(*(detail(item) for item in links), return_exceptions=True)
    records: list[dict[str, Any]] = []
    for (url, title), det in zip(links, details):
        d = det if isinstance(det, dict) else {}
        final_title = fetch_sources.clean_text(title or d.get("title") or "")
        if not final_title:
            final_title = url.rstrip("/").split("/")[-1].replace("-", " ")
        records.append({
            "job_id": url,
            "title": final_title,
            "company": emp["name"],
            "country": emp.get("country"),
            "country_hint": emp.get("country"),
            "location": "",
            "description": d.get("description") or final_title,
            "apply_url": url,
        })
    note = "" if records else (last_note or "SuccessFactors returned no job listings")
    return records, status, note


async def _adapter_sniperhire(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    endpoint = str(emp.get("endpoint") or "")
    base = _same_host_base(endpoint)
    response = await _get(client, base, timeout=20)
    html = response.text or ""
    soup = BeautifulSoup(html, "html.parser")
    links: list[str] = []
    seen: set[str] = set()
    for anchor in soup.find_all("a", href=True):
        href = str(anchor.get("href") or "").strip()
        low = href.lower()
        if "vacancy" not in low and "vacancydetail" not in low:
            continue
        absolute = urljoin(str(response.url), href)
        absolute = absolute.split("#", 1)[0]
        if absolute in seen:
            continue
        seen.add(absolute)
        links.append(absolute)
    links = links[:limit]
    if not links:
        return [], response.status_code, "no vacancy links in Sniperhire listing HTML (JS-rendered?)"

    sem = asyncio.Semaphore(5)

    async def detail(url: str) -> dict[str, str]:
        async with sem:
            try:
                r = await _get(client, url, timeout=15)
                s = BeautifulSoup(r.text or "", "html.parser")
                title = ""
                for selector in ("h1", "h2", ".job-title", ".vacancy-title"):
                    tag = s.find(selector)
                    if tag and tag.get_text(strip=True):
                        title = " ".join(tag.get_text(" ", strip=True).split())
                        break
                if not title and s.title:
                    title = " ".join(s.title.get_text(" ", strip=True).split())
                return {"title": title, "description": _soup_text(r.text or "")}
            except Exception as exc:
                return {"title": "", "description": "", "error": str(exc)}

    details = await asyncio.gather(*(detail(url) for url in links), return_exceptions=True)
    records: list[dict[str, Any]] = []
    for url, det in zip(links, details):
        d = det if isinstance(det, dict) else {}
        title = fetch_sources.clean_text(d.get("title") or "")
        if not title:
            title = url.rstrip("/").split("/")[-1].replace("-", " ")
        description = d.get("description") or title
        records.append({
            "job_id": url,
            "title": title,
            "company": emp["name"],
            "country": emp.get("country"),
            "country_hint": emp.get("country"),
            "location": "",
            "description": description,
            "apply_url": url,
        })
    return records, response.status_code, ""


# ---------- Secondary adapters (behind --include-secondary) ----------

async def _adapter_teamtailor(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    base = _same_host_base(str(emp.get("endpoint") or ""))
    rss_url = base if base.lower().endswith(".rss") else f"{base}/jobs.rss"
    response = await _get(client, rss_url, timeout=20)
    records: list[dict[str, Any]] = []
    try:
        root = ET.fromstring(response.content)
    except Exception as exc:
        return [], response.status_code, f"invalid Teamtailor RSS: {exc}"
    for item in root.findall(".//item")[:limit]:
        title = fetch_sources.clean_text(item.findtext("title") or "")
        link = fetch_sources.clean_text(item.findtext("link") or "")
        if not title or not link:
            continue
        location = ""
        for child in item:
            if str(child.tag).lower().endswith("location") and child.text:
                location = fetch_sources.clean_text(child.text)
                break
        records.append({
            "job_id": link,
            "title": title,
            "company": emp["name"],
            "country": fetch_sources.infer_country_from_location(location) or emp.get("country"),
            "country_hint": emp.get("country"),
            "location": location,
            "description": _strip_html(item.findtext("description") or ""),
            "posted_at": item.findtext("pubDate"),
            "apply_url": link,
        })
    return records, response.status_code, "" if records else "Teamtailor RSS returned no items"


async def _adapter_phenom(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    base = _same_host_base(str(emp.get("endpoint") or ""))
    url = f"{base}/search-results?keywords="
    response = await _get(client, url, timeout=20)
    html = response.text or ""
    marker = "phApp.ddo"
    idx = html.find(marker)
    if idx < 0:
        return [], response.status_code, "Phenom page has no phApp.ddo state (JS-only?)"
    start = html.find("{", idx)
    if start < 0:
        return [], response.status_code, "Phenom page has no state object"
    depth = 0
    end = -1
    for i in range(start, len(html)):
        ch = html[i]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                end = i + 1
                break
    if end < 0:
        return [], response.status_code, "Phenom state object is truncated"
    try:
        ddo = json.loads(html[start:end])
    except Exception as exc:
        return [], response.status_code, f"Phenom state JSON failed: {exc}"
    data = ((ddo.get("eagerLoadRefineSearch") or {}).get("data") or {})
    jobs = data.get("jobs") or []
    records: list[dict[str, Any]] = []
    for job in jobs[:limit]:
        title = fetch_sources.clean_text(job.get("title") or "")
        if not title:
            continue
        job_id = str(job.get("jobId") or job.get("reqId") or "")
        location = fetch_sources.clean_text(job.get("location") or job.get("city") or job.get("address") or "")
        ml = job.get("ml_job_parser") or {}
        description = fetch_sources.clean_text(
            ml.get("descriptionTeaser") or job.get("descriptionTeaser") or ""
        )
        skills = job.get("ml_skills") or []
        if isinstance(skills, list) and skills:
            description = (description + "\n\nSkills: " + ", ".join(str(s) for s in skills[:20])).strip()
        records.append({
            "job_id": job_id or title,
            "title": title,
            "company": emp["name"],
            "country": emp.get("country"),
            "country_hint": emp.get("country"),
            "location": location,
            "remote": "remote" in location.lower(),
            "description": description,
            "posted_at": job.get("postedDate") or job.get("dateCreated"),
            "apply_url": f"{base}/job/{quote(job_id)}" if job_id else base,
        })
    return records, response.status_code, "" if records else "Phenom state had no jobs"


async def _adapter_avature(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    endpoint = str(emp.get("endpoint") or "")
    base = _same_host_base(endpoint)
    search_url = base
    if "login" in search_url.lower():
        search_url = re.sub(r"Login/?$", "SearchJobs", search_url, flags=re.I)
        search_url = f"{search_url}?jobRecordsPerPage={min(max(limit, 1), 50)}"
    response = await _get(client, search_url, timeout=20)
    soup = BeautifulSoup(response.text or "", "html.parser")
    records: list[dict[str, Any]] = []
    for anchor in soup.find_all("a", href=True):
        href = str(anchor.get("href") or "")
        if "JobDetail" not in href and "jobdetail" not in href.lower():
            continue
        title = " ".join(anchor.get_text(" ", strip=True).split())
        if not title:
            continue
        absolute = urljoin(str(response.url), href)
        records.append({
            "job_id": absolute,
            "title": title,
            "company": emp["name"],
            "country": emp.get("country"),
            "country_hint": emp.get("country"),
            "location": "",
            "description": title,
            "apply_url": absolute,
        })
        if len(records) >= limit:
            break
    return records, response.status_code, "" if records else "Avature SearchJobs returned no listings (session required)"


async def _adapter_taleo(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    base = _same_host_base(str(emp.get("endpoint") or ""))
    response = await _get(
        client, f"{base}/jobsearch.ftl?lang=en", timeout=20,
        headers={"Accept-Encoding": "identity"},
    )
    try:
        html = response.text or ""
    except Exception as exc:
        return [], response.status_code, f"Taleo response could not be decoded: {exc}"
    soup = BeautifulSoup(html, "html.parser")
    records: list[dict[str, Any]] = []
    seen: set[str] = set()
    for anchor in soup.find_all("a", href=True):
        href = str(anchor.get("href") or "")
        low = href.lower()
        if "jobdetail" not in low and "/job/" not in low and "requisition" not in low:
            continue
        title = " ".join(anchor.get_text(" ", strip=True).split())
        if not title:
            continue
        absolute = urljoin(str(response.url), href)
        if absolute in seen:
            continue
        seen.add(absolute)
        records.append({
            "job_id": absolute,
            "title": title,
            "company": emp["name"],
            "country": emp.get("country"),
            "country_hint": emp.get("country"),
            "location": "",
            "description": title,
            "apply_url": absolute,
        })
        if len(records) >= limit:
            break
    return records, response.status_code, "" if records else "Taleo search page returned no job links (JS/anti-bot)"


async def _adapter_workday(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> tuple[list[dict[str, Any]], int, str]:
    endpoint = str(emp.get("endpoint") or "")
    parsed = urlparse(_same_host_base(endpoint))
    host = parsed.netloc
    parts = [p for p in parsed.path.split("/") if p]
    if len(host.split(".")) < 3 or not parts:
        return [], 0, f"invalid Workday endpoint {endpoint}"
    tenant = host.split(".")[0]
    wd = host.split(".")[1]
    site = parts[0]
    api = f"https://{host}/wday/cxs/{tenant}/{site}/jobs"
    response = await _get(
        client, api, method="POST", timeout=20,
        json={"appliedFacets": {}, "limit": min(max(limit, 1), 20), "offset": 0, "searchText": ""},
    )
    payload = response.json()
    jobs = payload.get("jobPostings") or []
    records: list[dict[str, Any]] = []
    for job in jobs[:limit]:
        ext = str(job.get("externalPath") or "")
        title = fetch_sources.clean_text(job.get("title") or "")
        if not title:
            continue
        location = fetch_sources.clean_text(job.get("locationsText") or "")
        apply_url = f"https://{host}/{site}{ext}" if ext.startswith("/") else f"https://{host}/{site}/{ext}"
        records.append({
            "job_id": ext or apply_url,
            "title": title,
            "company": emp["name"],
            "country": emp.get("country"),
            "country_hint": emp.get("country"),
            "location": location,
            "remote": "remote" in location.lower(),
            "description": title,
            "posted_at": job.get("postedOn"),
            "apply_url": apply_url,
        })
    return records, response.status_code, "" if records else "Workday returned no job postings"


ADAPTERS = {
    "oracle_recruiting_cloud": _adapter_oracle,
    "smartrecruiters": _adapter_smartrecruiters,
    "lever": _adapter_lever,
    "successfactors": _adapter_successfactors,
    "sniperhire": _adapter_sniperhire,
    "taleo": _adapter_taleo,
    "teamtailor": _adapter_teamtailor,
    "workday": _adapter_workday,
    "phenom": _adapter_phenom,
    "avature": _adapter_avature,
}


# ---------- Runner ----------

def _runnable(employer: dict[str, Any], include_secondary: bool, include_disabled: bool) -> bool:
    if not include_disabled and not employer.get("enabled", True):
        return False
    ats = str(employer.get("ats") or "").lower()
    if ats in PRIMARY_ADAPTERS:
        return ats in ADAPTERS
    if include_secondary and ats in ADAPTERS:
        return True
    return False


async def _run_employer(client: httpx.AsyncClient, emp: dict[str, Any], limit: int) -> dict[str, Any]:
    sid = source_id_for(emp)
    run = SourceRun(
        sid,
        category="gcc_employer_ats",
        country=emp.get("country"),
        region="mena",
        metadata={
            "employer": emp.get("name"),
            "ats": emp.get("ats"),
            "endpoint": emp.get("endpoint"),
            "sector": emp.get("sector"),
        },
    )
    http_status: int | None = None
    jobs_found = 0
    error = ""
    note = ""
    records: list[dict[str, Any]] = []
    try:
        adapter = ADAPTERS[str(emp.get("ats") or "").lower()]
        raw_records, http_status, note = await adapter(client, emp, limit)
        normalized: list[dict[str, Any]] = []
        seen: set[str] = set()
        for raw in raw_records:
            title = fetch_sources.clean_text(raw.get("title") or "")
            if not title:
                run.reject()
                continue
            raw.setdefault("company", emp["name"])
            raw.setdefault("country", emp.get("country"))
            raw["country_hint"] = emp.get("country")
            rec = fetch_sources.normalize_record(raw, sid)
            apply_nationalization(rec, title, raw.get("description") or "")
            key = rec.get("apply_url") or rec.get("job_id")
            if key in seen:
                run.duplicate()
                continue
            seen.add(key)
            normalized.append(rec)
        records = normalized[:limit]
        jobs_found = len(records)
        if http_status is not None:
            run.http(http_status)
        if note:
            run.warning(note)
            run.metadata["note"] = note
        if not records:
            run.metadata["jobs_found"] = 0
            if note:
                run._status = run._status or None
                run._error_message = note
            run.finish([], discovered=0)
        else:
            run.finish(records, discovered=jobs_found)
        error = note if not records else ""
    except AdapterNote as exc:
        http_status = exc.status
        error = exc.note
        run.http(http_status)
        run.warning(error)
        run.finish([], discovered=0)
    except GccHttpError as exc:
        http_status = exc.status
        error = str(exc)
        run.http(http_status)
        if exc.status in BLOCKED_STATUSES:
            run.blocked(error)
        else:
            run.fail(error, http_status=http_status)
        run.finish([], discovered=0)
    except (httpx.TimeoutException, httpx.ConnectError, httpx.NetworkError, OSError) as exc:
        error = f"{type(exc).__name__}: {exc}"
        run.blocked(error, retry_eligible=True)
        run.finish([], discovered=0)
    except Exception as exc:  # isolate one employer from the rest of the run
        error = f"{type(exc).__name__}: {exc}"
        if http_status is not None:
            run.http(http_status)
        run.fail(error, http_status=http_status)
        run.finish([], discovered=0)
    return {
        "source_id": sid,
        "employer": emp.get("name"),
        "country": emp.get("country"),
        "ats": emp.get("ats"),
        "endpoint": emp.get("endpoint"),
        "http_status": http_status,
        "jobs_found": jobs_found,
        "error": error,
        "note": note,
        "records": records,
    }


async def fetch_employers_async(
    *,
    limit: int = DEFAULT_LIMIT,
    include_secondary: bool = False,
    include_disabled: bool = False,
    country: str | None = None,
    ats: str | None = None,
    concurrency: int = DEFAULT_CONCURRENCY,
) -> list[dict[str, Any]]:
    employers = load_registry()
    selected = []
    for emp in employers:
        if country and str(emp.get("country") or "").upper() != country.strip().upper():
            continue
        if ats and str(emp.get("ats") or "").lower() != ats.strip().lower():
            continue
        if not _runnable(emp, include_secondary, include_disabled):
            continue
        selected.append(emp)
    if not selected:
        return []
    sem = asyncio.Semaphore(max(1, concurrency))
    headers = {"User-Agent": USER_AGENT, "Accept": "application/json,text/html;q=0.9,*/*;q=0.8"}
    async with httpx.AsyncClient(follow_redirects=True, headers=headers, timeout=20.0) as client:
        async def one(emp: dict[str, Any]) -> dict[str, Any]:
            async with sem:
                return await _run_employer(client, emp, limit)
        return list(await asyncio.gather(*(one(emp) for emp in selected)))


def fetch_employers(**kwargs: Any) -> list[dict[str, Any]]:
    return asyncio.run(fetch_employers_async(**kwargs))


async def fetch_gcc_records(
    country_filter: str | None = None,
    limit: int | None = None,
    include_secondary: bool | None = None,
) -> list[dict[str, Any]]:
    """Pipeline entry point: fetch all enabled GCC employer jobs."""
    import os

    if limit is None:
        try:
            limit = int(os.environ.get("GCC_MAX_JOBS_PER_EMPLOYER", str(DEFAULT_LIMIT)))
        except ValueError:
            limit = DEFAULT_LIMIT
    if include_secondary is None:
        include_secondary = str(os.environ.get("GCC_INCLUDE_SECONDARY_ATS", "")).strip().lower() in ("1", "true", "yes")
    rows = await fetch_employers_async(
        limit=limit,
        include_secondary=include_secondary,
        country=country_filter or None,
    )
    records: list[dict[str, Any]] = []
    seen: set[str] = set()
    for row in rows:
        for rec in row.get("records") or []:
            key = rec.get("apply_url") or rec.get("job_id")
            if key in seen:
                continue
            seen.add(key)
            records.append(rec)
    return records


def render_table(rows: list[dict[str, Any]]) -> str:
    headers = ["employer", "country", "ats", "http_status", "jobs_found", "error"]
    table_rows = []
    for row in rows:
        table_rows.append([
            str(row.get("employer") or ""),
            str(row.get("country") or ""),
            str(row.get("ats") or ""),
            "" if row.get("http_status") is None else str(row.get("http_status")),
            str(row.get("jobs_found") or 0),
            str(row.get("error") or "")[:70],
        ])
    widths = [len(h) for h in headers]
    for r in table_rows:
        for i, value in enumerate(r):
            widths[i] = max(widths[i], len(value))
    def fmt(values: list[str]) -> str:
        return " | ".join(value.ljust(widths[i]) for i, value in enumerate(values))
    lines = [fmt(headers), "-|-".join("-" * w for w in widths)]
    lines.extend(fmt(r) for r in table_rows)
    return "\n".join(lines)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Fetch GCC employer ATS jobs or run the dry-run smoke table.")
    parser.add_argument("--dry-run", action="store_true", help="Fetch and print the per-employer smoke table without writing data")
    parser.add_argument("--limit", type=int, default=10, help="Maximum jobs fetched per employer")
    parser.add_argument("--include-secondary", action="store_true", help="Also run secondary adapters (Taleo, Teamtailor, Workday, Phenom, Avature)")
    parser.add_argument("--include-disabled", action="store_true", help="Include employers tagged enabled: false")
    parser.add_argument("--country", default="", help="Filter by country code (QA, AE, SA, KW, BH, OM, GCC)")
    parser.add_argument("--ats", default="", help="Filter by ATS adapter name")
    parser.add_argument("--json", action="store_true", help="Print JSON rows instead of the table")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    rows = fetch_employers(
        limit=max(1, args.limit),
        include_secondary=args.include_secondary,
        include_disabled=args.include_disabled,
        country=args.country or None,
        ats=args.ats or None,
    )
    if args.json:
        print(json.dumps([{k: v for k, v in row.items() if k != "records"} for row in rows], indent=2, ensure_ascii=False))
    else:
        print(render_table(rows))
        total_jobs = sum(int(row.get("jobs_found") or 0) for row in rows)
        with_jobs = sum(1 for row in rows if row.get("jobs_found"))
        blocked = sum(1 for row in rows if row.get("http_status") in BLOCKED_STATUSES or "Timeout" in str(row.get("error")) or "Connect" in str(row.get("error")))
        print(f"\nemployers={len(rows)} with_jobs={with_jobs} blocked_or_timeout={blocked} total_jobs={total_jobs}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
