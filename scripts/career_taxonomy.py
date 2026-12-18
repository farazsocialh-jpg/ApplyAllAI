"""Career-family taxonomy and filtering for the global ingestion pipeline."""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
TAXONOMY_PATH = ROOT / "data" / "career_family_taxonomy.json"

_ALL = "all"


def load_taxonomy(path: Path | str | None = None) -> dict[str, dict[str, Any]]:
    target = Path(path) if path else TAXONOMY_PATH
    data = json.loads(target.read_text(encoding="utf-8"))
    return dict(data.get("families") or {})


def available_families(path: Path | str | None = None) -> list[str]:
    return sorted(load_taxonomy(path).keys())


def normalize_family(value: str | None, taxonomy: dict[str, dict[str, Any]] | None = None) -> str:
    """Return a canonical family id (or ``all``). Raises ValueError if unknown."""
    tax = taxonomy if taxonomy is not None else load_taxonomy()
    raw = (value or "").strip().lower()
    if raw in ("", _ALL, "general/all"):
        return _ALL
    slug = re.sub(r"[^a-z0-9]+", "-", raw).strip("-")
    if slug in tax:
        return slug
    for fid, cfg in tax.items():
        if slug == fid:
            return fid
        if slug == re.sub(r"[^a-z0-9]+", "-", str(cfg.get("display_name", "")).lower()).strip("-"):
            return fid
    raise ValueError(
        f"unknown career family {value!r}; valid values: {', '.join([_ALL] + sorted(tax))}"
    )


def search_terms(value: str, taxonomy: dict[str, dict[str, Any]] | None = None) -> list[str]:
    tax = taxonomy if taxonomy is not None else load_taxonomy()
    fid = normalize_family(value, tax)
    if fid == _ALL:
        return []
    return list(tax[fid].get("search_terms") or [])


def _phrase_hit(phrase: str, text: str) -> bool:
    p = phrase.strip().lower()
    if not p:
        return False
    # Word-boundary match for short tokens, substring for multi-word phrases.
    if re.fullmatch(r"[a-z0-9+#.]+", p):
        return re.search(rf"(?<![a-z0-9]){re.escape(p)}(?![a-z0-9])", text) is not None
    return p in text


def classify_record(record: dict[str, Any], taxonomy: dict[str, dict[str, Any]] | None = None) -> dict[str, Any]:
    """Attach transparent career-family fields to a record.

    Title hits weigh 2, description hits weigh 1. The best family wins; ties
    fall back to the first declared family in taxonomy order. Records without a
    hit are classified as ``general`` with confidence 0.0.
    """
    tax = taxonomy if taxonomy is not None else load_taxonomy()
    title = str(record.get("title") or "").lower()
    desc = str(record.get("description_text") or record.get("description") or "").lower()[:4000]
    best_family = "general"
    best_score = 0
    best_evidence: list[str] = []
    for fid, cfg in tax.items():
        if fid == "general":
            continue
        score = 0
        evidence: list[str] = []
        for phrase in cfg.get("title_patterns") or []:
            if _phrase_hit(str(phrase), title):
                score += 2
                evidence.append(f"title:{phrase}")
        for phrase in cfg.get("search_terms") or []:
            if _phrase_hit(str(phrase), desc) and f"title:{phrase}" not in evidence:
                score += 1
                evidence.append(f"description:{phrase}")
        if score > best_score:
            best_family, best_score, best_evidence = fid, score, evidence
    if best_score > 0:
        confidence = min(1.0, round(best_score / 4.0, 2))
    else:
        confidence = 0.0
    record["career_family"] = best_family
    record["career_family_confidence"] = confidence
    record["career_family_evidence"] = best_evidence[:3]
    return record


def classify_records(records: list[dict[str, Any]], taxonomy: dict[str, dict[str, Any]] | None = None) -> list[dict[str, Any]]:
    tax = taxonomy if taxonomy is not None else load_taxonomy()
    return [classify_record(dict(r), tax) for r in records]


def filter_records(
    records: list[dict[str, Any]],
    family: str,
    taxonomy: dict[str, dict[str, Any]] | None = None,
) -> tuple[list[dict[str, Any]], int]:
    """Classify and filter records by career family.

    Returns ``(matched_records, rejected_count)``. ``all`` keeps every record
    but still attaches classification fields.
    """
    tax = taxonomy if taxonomy is not None else load_taxonomy()
    fid = normalize_family(family, tax)
    classified = classify_records(records, tax)
    if fid == _ALL:
        return classified, 0
    if fid == "general":
        matched = [r for r in classified if r.get("career_family") == "general"]
    else:
        matched = [r for r in classified if r.get("career_family") == fid]
    return matched, len(classified) - len(matched)
