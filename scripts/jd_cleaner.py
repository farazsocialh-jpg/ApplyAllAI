#!/usr/bin/env python3
"""Clean job descriptions and split them into deterministic sections.

The cleaner runs before any JD parser. It removes HTML, stray Markdown
formatting, double bullet prefixes and duplicate paragraphs/bullets. It also
flags descriptions that look cut off by the source API.
"""

from __future__ import annotations

import hashlib
import html
import json
import re
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

BULLET_RE = re.compile(r"^[\s]*(?:[•●▪◦‣·*\-–—]+(?:\s+|$))+(.*)$")
HEADING_PREFIX_RE = re.compile(r"^\s*(?:#{1,6}\s*)?(.*?)\s*:?\s*$")
SENTENCE_END = (".", "!", "?", "…", "。", "！", "？")
CLOSING_CHARS = "\"')]}»”’"
DANGLING_WORDS = {
    "a", "an", "and", "or", "the", "to", "of", "for", "with", "in", "on", "at",
    "by", "from", "as", "that", "which", "who", "our", "your", "their", "we",
    "you", "including", "such", "plus", "per", "via", "into", "about", "is",
    "are", "be", "will", "can", "may", "benefits", "people",
}

# Heading text -> canonical section key. Matching is case/punctuation
# insensitive and needs the whole heading to match one of these variants.
SECTION_HEADINGS: dict[str, set[str]] = {
    "overview": {
        "about the role", "role overview", "position overview", "job overview",
        "job summary", "role summary", "summary", "overview", "the role",
        "the opportunity", "about this role", "about this job", "description",
        "job description", "role description",
    },
    "responsibilities": {
        "responsibilities", "key responsibilities", "main responsibilities",
        "your responsibilities", "what you'll do", "what you will do",
        "what you'll be doing", "what you will be doing", "what you do",
        "duties", "key duties", "your role", "day to day", "day-to-day",
        "the work", "what the role involves", "role responsibilities",
    },
    "requirements": {
        "requirements", "key requirements", "minimum requirements",
        "your requirements", "qualifications", "minimum qualifications",
        "what we're looking for", "what we are looking for", "what we look for",
        "what you'll need", "what you will need", "what you need",
        "required skills", "required experience", "must have", "must-haves",
        "must haves", "who you are", "what you bring", "what you'll bring",
        "essential", "essential skills", "essential requirements",
        "skills & experience", "skills and experience", "experience required",
        "skills required", "about you", "candidate profile", "ideal candidate",
    },
    "preferred": {
        "preferred", "preferred skills", "preferred qualifications",
        "preferred experience", "nice to have", "nice-to-have", "nice to haves",
        "bonus", "bonus points", "bonus skills", "desirable", "desired",
        "desired skills", "good to have", "good-to-have", "advantageous",
        "what sets you apart", "extra credit", "plus", "pluses",
    },
    "company_pitch": {
        "why join", "why join us", "why work with us", "why work here",
        "why apply", "why us", "about us", "about the company", "who we are",
        "our mission", "our story", "life at", "working at", "company overview",
        "company profile", "who we're looking for", "the company",
    },
    "benefits": {
        "benefits", "benefits & perks", "benefits and perks", "perks",
        "what we offer", "we offer", "our benefits", "compensation & benefits",
        "compensation and benefits", "rewards", "why you'll love it",
        "what you'll get", "what we provide",
    },
}

LIST_SECTIONS = ("responsibilities", "requirements", "preferred", "benefits")

# ATS or board host -> user-facing source name. Never expose "huggingface".
SOURCE_HOSTS: list[tuple[str, str]] = [
    ("greenhouse.io", "Greenhouse"),
    ("greenhouse.com", "Greenhouse"),
    ("lever.co", "Lever"),
    ("myworkdayjobs.com", "Workday"),
    ("workday.com", "Workday"),
    ("ashbyhq.com", "Ashby"),
    ("smartrecruiters.com", "SmartRecruiters"),
    ("apple.com", "Apple Careers"),
    ("icims.com", "iCIMS"),
    ("taleo.net", "Taleo"),
    ("bamboohr.com", "BambooHR"),
    ("linkedin.com", "LinkedIn"),
    ("indeed.com", "Indeed"),
    ("jobvite.com", "Jobvite"),
    ("teamtailor.com", "Teamtailor"),
    ("recruitee.com", "Recruitee"),
    ("personio.de", "Personio"),
    ("personio.com", "Personio"),
    ("workable.com", "Workable"),
    ("jobscore.com", "JobScore"),
    ("breezy.hr", "Breezy HR"),
    ("dover.com", "Dover"),
    ("rippling.com", "Rippling"),
    ("paylocity.com", "Paylocity"),
    ("ultipro.com", "UKG"),
    ("successfactors.com", "SAP SuccessFactors"),
    ("oraclecloud.com", "Oracle"),
    ("jazzhr.com", "JazzHR"),
    ("clearcompany.com", "ClearCompany"),
    ("comeet.com", "Comeet"),
    ("avature.net", "Avature"),
    ("eightfold.ai", "Eightfold"),
    ("wellfound.com", "Wellfound"),
    ("glassdoor.com", "Glassdoor"),
    ("ziprecruiter.com", "ZipRecruiter"),
    ("monster.com", "Monster"),
    ("applytojob.com", "JazzHR"),
    ("recruitics.com", "Recruitics"),
    ("ycombinator.com", "Work at a Startup"),
]


def _strip_html(raw: str) -> str:
    text = str(raw or "")
    if not text.strip():
        return ""
    text = re.sub(r"(?is)<(script|style|head|noscript|template|svg)\b[^>]*>.*?</\1\s*>", " ", text)
    text = re.sub(r"(?i)<br\s*/?>", "\n", text)
    text = re.sub(r"(?i)<(hr)\s*/?>", "\n\n", text)
    text = re.sub(r"(?i)<h([1-6])[^>]*>", "\n\n## ", text)
    text = re.sub(r"(?i)</h[1-6]\s*>", "\n\n", text)
    text = re.sub(r"(?i)<li[^>]*>", "\n- ", text)
    text = re.sub(r"(?i)</li\s*>", "\n", text)
    text = re.sub(
        r"(?i)</(p|div|section|article|tr|table|ul|ol|blockquote|header|footer)\s*>",
        "\n\n",
        text,
    )
    text = re.sub(r"(?i)<(p|div|section|article|tr|table|ul|ol|blockquote|header|footer)\b[^>]*>", "\n", text)
    text = re.sub(r"(?s)<[^>]+>", " ", text)
    text = html.unescape(text)
    # A literal newline escape from JSON-encoded descriptions.
    text = text.replace("\\r\\n", "\n").replace("\\n", "\n")
    return text


def _normalize_space(value: str) -> str:
    return re.sub(r"[\t\u00a0\u200b\ufeff ]+", " ", value).strip()


def _clean_line(line: str) -> str:
    line = line.replace("\u2022", "•").replace("\u00b7", "·")
    # Remove raw Markdown bold/italic markers and table rules.
    line = re.sub(r"(\*\*\*|\*\*|__|~~|`)", "", line)
    line = re.sub(r"^\s*[-*_]{3,}\s*$", "", line)
    # Drop repeated bullet prefixes such as "• - " or "- • - ".
    bullet = BULLET_RE.match(line)
    if bullet:
        content = bullet.group(1)
        while True:
            nested = BULLET_RE.match(content)
            if not nested:
                break
            content = nested.group(1)
        return "- " + _normalize_space(content)
    return _normalize_space(line)


def _dedupe_key(text: str) -> str:
    key = text.lower()
    key = re.sub(r"^[\s\-•●▪◦‣·*]+", "", key)
    key = re.sub(r"[^a-z0-9]+", " ", key)
    return re.sub(r"\s+", " ", key).strip()


def clean_text(raw: str) -> str:
    """Return clean plain text with normalized lines and no duplicate blocks."""
    text = _strip_html(raw)
    if not text.strip():
        return ""
    merged = False
    lines: list[str] = []
    for original in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        candidate = _clean_line(original)
        if not candidate:
            if lines and lines[-1] != "":
                lines.append("")
            continue
        if candidate.startswith("## "):
            heading = _normalize_space(candidate[3:])
            if heading:
                lines.append("## " + heading)
            continue
        lines.append(candidate)
        merged = True

    cleaned: list[str] = []
    seen_blocks: set[str] = set()
    seen_bullets: set[str] = set()
    for line in lines:
        if not line:
            if cleaned and cleaned[-1] != "":
                cleaned.append("")
            continue
        is_heading = line.startswith("## ")
        is_bullet = line.startswith("- ")
        key = _dedupe_key(line)
        if key and len(key) >= 3:
            if is_bullet:
                if key in seen_bullets:
                    continue
                seen_bullets.add(key)
            elif not is_heading:
                if key in seen_blocks:
                    continue
                seen_blocks.add(key)
        cleaned.append(line)

    # Join a bullet marker that got split onto its own line.
    collapsed: list[str] = []
    for line in cleaned:
        if line == "-" and collapsed and not collapsed[-1].startswith("- "):
            collapsed[-1] = "- " + collapsed[-1]
            continue
        collapsed.append(line)
    out = "\n".join(collapsed)
    out = re.sub(r"[ \t]+\n", "\n", out)
    out = re.sub(r"\n{3,}", "\n\n", out)
    return out.strip()


def looks_truncated(text: str) -> bool:
    """Detect descriptions clipped mid-sentence or mid-word by the source."""
    value = (text or "").strip()
    if len(value) < 80:
        return False
    last_line = next((line.strip() for line in reversed(value.splitlines()) if line.strip()), "")
    if not last_line:
        return False
    # A trailing heading with no body is also a sign of a clipped record.
    if last_line.startswith("## "):
        return True
    stripped = last_line.rstrip(CLOSING_CHARS)
    if not stripped:
        return False
    if stripped.endswith(SENTENCE_END):
        return False
    if stripped.endswith((",", ";", ":", "-", "–", "—", "/", "&", "(")):
        return True
    last_word = re.sub(r"[^A-Za-z]+", "", stripped.split()[-1]).lower()
    if last_word in DANGLING_WORDS:
        return True
    # Long unpunctuated final paragraph usually means the API cut it off.
    return len(stripped) > 140


def _heading_key(line: str) -> str | None:
    if not line or line.startswith("- "):
        return None
    candidate = line
    if candidate.startswith("## "):
        candidate = candidate[3:]
    candidate = HEADING_PREFIX_RE.match(candidate).group(1) if HEADING_PREFIX_RE.match(candidate) else candidate
    candidate = _normalize_space(candidate).strip(" :*-–—")
    if not candidate or len(candidate) > 80:
        return None
    if candidate.endswith((".", "!", "?")) and len(candidate.split()) > 6:
        return None
    key = re.sub(r"[’`]", "'", candidate.lower())
    key = re.sub(r"\s+", " ", key).strip()
    for section, variants in SECTION_HEADINGS.items():
        if key in variants:
            return section
    return None


def _split_items(lines: list[str]) -> list[str]:
    items: list[str] = []
    seen: set[str] = set()
    buffer: list[str] = []
    for line in lines:
        if not line:
            if buffer:
                items.append(_normalize_space(" ".join(buffer)))
                buffer = []
            continue
        if line.startswith("- "):
            if buffer:
                items.append(_normalize_space(" ".join(buffer)))
                buffer = []
            items.append(_normalize_space(line[2:]))
        else:
            buffer.append(line)
    if buffer:
        items.append(_normalize_space(" ".join(buffer)))
    out: list[str] = []
    for item in items:
        if not item:
            continue
        key = _dedupe_key(item)
        if key and key in seen:
            continue
        seen.add(key)
        out.append(item)
    return out


def split_sections(text: str) -> dict[str, Any]:
    """Split clean description text into deterministic section keys.

    Empty sections are omitted. ``overview`` is a string; the remaining
    sections are lists of clean lines/paragraphs.
    """
    if not text or not text.strip():
        return {}
    buckets: dict[str, list[str]] = {}
    current = "overview"
    for raw_line in text.split("\n"):
        line = raw_line.strip()
        if not line:
            buckets.setdefault(current, []).append("")
            continue
        heading = _heading_key(line)
        if heading is not None:
            current = heading
            buckets.setdefault(current, [])
            continue
        buckets.setdefault(current, []).append(line)

    sections: dict[str, Any] = {}
    overview_lines = [line for line in buckets.get("overview", []) if line]
    if overview_lines:
        sections["overview"] = _normalize_space(" ".join(overview_lines))
    for key in LIST_SECTIONS:
        items = _split_items(buckets.get(key, []))
        if items:
            sections[key] = items
    pitch = _split_items(buckets.get("company_pitch", []))
    if pitch:
        sections["company_pitch"] = pitch
    return sections


def clean_description(raw: str) -> dict[str, Any]:
    """Clean one description and return text, sections, hash and truncation."""
    text = clean_text(raw)
    sections = split_sections(text)
    return {
        "text": text,
        "sections": sections,
        "description_hash": hashlib.sha256(text.encode("utf-8")).hexdigest() if text else "",
        "is_truncated": looks_truncated(text),
    }


def derive_source_name(url: str | None, fallback: str | None = None) -> str:
    """Return a user-facing source name from the real job URL.

    The internal dataset name (``huggingface``) must never reach the UI.
    """
    raw_url = (url or "").strip()
    if raw_url and "://" not in raw_url:
        raw_url = "https://" + raw_url
    host = ""
    try:
        parsed = urlparse(raw_url)
        host = (parsed.hostname or "").lower()
    except Exception:
        host = ""
    for pattern, label in SOURCE_HOSTS:
        if host == pattern or host.endswith("." + pattern):
            return label
    existing = (fallback or "").strip()
    existing_lower = existing.lower()
    if (
        existing
        and "huggingface" not in existing_lower
        and "hf_catalog" not in existing_lower
        and "stapply" not in existing_lower
    ):
        if existing_lower not in {"source", "catalog", "unknown", "schema_jsonld"}:
            return existing
    if host:
        parts = [part for part in host.split(".") if part and part not in {"www", "jobs", "job", "careers", "apply"}]
        if parts:
            # Skip second-level suffixes such as "co" in jobs.example.co.uk.
            if (
                len(parts) >= 3
                and parts[-2] in {"co", "com", "org", "net", "gov", "ac", "edu"}
            ):
                name = parts[-3]
            else:
                name = parts[-2] if len(parts) >= 2 else parts[0]
            label = name.replace("-", " ").replace("_", " ").title()
            if label and label.lower() != "stapply":
                return label
    return "Direct employer"


def clean_record(record: dict[str, Any]) -> dict[str, Any]:
    """Return a copy of a job record with clean text and derived source name."""
    out = dict(record)
    raw = out.get("description_text") or out.get("description") or ""
    cleaned = clean_description(raw)
    out["description_text"] = cleaned["text"]
    out["sections_json"] = json.dumps(cleaned["sections"], ensure_ascii=False, separators=(",", ":"))
    out["description_hash"] = cleaned["description_hash"]
    out["is_truncated"] = cleaned["is_truncated"]
    out["source_name"] = derive_source_name(
        out.get("apply_url") or out.get("job_url") or out.get("url") or out.get("source_url"),
        out.get("source_name") or out.get("source"),
    )
    return out


if __name__ == "__main__":  # pragma: no cover - small manual helper
    import sys

    data = Path(sys.argv[1]).read_text(encoding="utf-8") if len(sys.argv) > 1 else sys.stdin.read()
    result = clean_description(data)
    print(json.dumps(result, indent=2, ensure_ascii=False))
