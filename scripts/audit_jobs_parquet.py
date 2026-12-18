#!/usr/bin/env python3
"""Audit ApplyAllAI job Parquet shards with DuckDB.

Reports per {country}/{category} shard: total jobs, empty/near-empty
descriptions, missing/invalid apply URLs, duplicate ratios, and the top
unrecognised technical tokens.  Uses duckdb + stdlib only.
"""

from __future__ import annotations

import argparse
import json
import os
import re
from pathlib import Path

import duckdb

STOPWORDS = {
    "the", "a", "an", "and", "or", "of", "to", "in", "for", "with", "on", "at", "by",
    "is", "are", "be", "as", "we", "you", "our", "your", "this", "that", "job", "role",
    "will", "have", "has", "had", "not", "from", "it", "its", "i", "me", "my", "they",
    "them", "their", "he", "she", "him", "her", "us", "am", "was", "were", "been",
    "being", "do", "does", "did", "can", "could", "should", "would", "may", "might",
    "must", "shall", "if", "then", "else", "when", "where", "why", "how", "all", "any",
    "both", "each", "few", "more", "most", "other", "some", "such", "no", "nor", "only",
    "own", "same", "so", "than", "too", "very", "just", "about", "into", "through",
    "during", "before", "after", "above", "below", "between", "out", "off", "over",
    "under", "again", "further", "once", "here", "there", "also", "well", "able",
}

TOKEN_RE = re.compile(r"[A-Za-z0-9+#.]{2,}")


def _load_known_skills(path: str | None) -> set[str]:
    if not path:
        return set()
    skills: set[str] = set()
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            val = line.strip().lower()
            if val:
                skills.add(val)
    return skills


def _index_path(base: str, country: str, category: str, local: bool) -> str:
    if local:
        return str(Path(base) / country / category / "index.parquet")
    return f"hf://datasets/Ferax12/applyallai-jobs/{country}/{category}/index.parquet"


def _desc_path(base: str, country: str, category: str, local: bool) -> str:
    if local:
        return str(Path(base) / country / category / "descriptions.parquet")
    return f"hf://datasets/Ferax12/applyallai-jobs/{country}/{category}/descriptions.parquet"


def _connect(local: bool):
    con = duckdb.connect()
    if not local:
        con.execute("INSTALL httpfs; LOAD httpfs;")
    return con


def audit_partition(con, base, country, category, local, known_skills):
    ipath = _index_path(base, country, category, local)
    dpath = _desc_path(base, country, category, local)
    result = {
        "country": country,
        "category": category,
        "total_jobs": 0,
        "empty_or_near_empty_descriptions": 0,
        "missing_or_invalid_apply_urls": 0,
        "duplicate_ratio_apply_url": 0.0,
        "duplicate_ratio_employer_title": 0.0,
        "top_unrecognised_tokens": [],
    }
    try:
        total = con.execute(f"SELECT COUNT(*) FROM read_parquet('{ipath}')").fetchone()[0]
    except Exception as exc:  # noqa: BLE001
        result["error"] = str(exc)
        return result
    result["total_jobs"] = int(total)
    if total == 0:
        return result

    # missing/invalid apply urls
    try:
        bad_urls = con.execute(
            f"SELECT COUNT(*) FROM read_parquet('{ipath}') "
            f"WHERE apply_url IS NULL OR TRIM(apply_url) = '' "
            f"OR NOT (LOWER(apply_url) LIKE 'http://%') "
            f"AND NOT (LOWER(apply_url) LIKE 'https://%')"
        ).fetchone()[0]
    except Exception:
        bad_urls = con.execute(
            f"SELECT COUNT(*) FROM read_parquet('{ipath}') "
            f"WHERE apply_url IS NULL OR TRIM(apply_url) = ''"
        ).fetchone()[0]
    result["missing_or_invalid_apply_urls"] = int(bad_urls)

    # duplicate ratio by normalized apply url
    try:
        rows = con.execute(
            f"SELECT apply_url FROM read_parquet('{ipath}')"
        ).fetchall()
        urls = [str(r[0] or "").strip().lower() for r in rows]
        norm = []
        for u in urls:
            # strip tracking query params: keep host+path
            if "://" in u:
                hostpath = u.split("?", 1)[0]
            else:
                hostpath = u
            norm.append(hostpath)
        unique = len(set(norm))
        result["duplicate_ratio_apply_url"] = round(1.0 - (unique / max(1, len(norm))), 4)
    except Exception:
        pass

    # duplicate ratio by (employer|title)
    try:
        rows = con.execute(
            f"SELECT COALESCE(company,''), COALESCE(title,'') FROM read_parquet('{ipath}')"
        ).fetchall()
        fps = [f"{str(a).strip().lower()}|{str(b).strip().lower()}" for a, b in rows]
        unique = len(set(fps))
        result["duplicate_ratio_employer_title"] = round(1.0 - (unique / max(1, len(fps))), 4)
    except Exception:
        pass

    # empty/near-empty descriptions via descriptions.parquet
    try:
        q = (
            f"SELECT COUNT(*) FROM read_parquet('{ipath}') i "
            f"LEFT JOIN read_parquet('{dpath}') d ON CAST(i.job_id AS VARCHAR) = CAST(d.job_id AS VARCHAR) "
            f"WHERE d.description_text IS NULL OR LENGTH(TRIM(d.description_text)) < 120"
        )
        empty = con.execute(q).fetchone()[0]
        result["empty_or_near_empty_descriptions"] = int(empty)
    except Exception:
        # fallback: maybe description column in index
        try:
            empty = con.execute(
                f"SELECT COUNT(*) FROM read_parquet('{ipath}') "
                f"WHERE description IS NULL OR LENGTH(TRIM(description)) < 120"
            ).fetchone()[0]
            result["empty_or_near_empty_descriptions"] = int(empty)
        except Exception:
            pass

    # top unrecognised tokens from descriptions
    try:
        desc_rows = con.execute(f"SELECT description_text FROM read_parquet('{dpath}')").fetchall()
    except Exception:
        try:
            desc_rows = con.execute(f"SELECT description FROM read_parquet('{ipath}')").fetchall()
        except Exception:
            desc_rows = []
    counts: dict[str, int] = {}
    for (text,) in desc_rows:
        if not text:
            continue
        for tok in TOKEN_RE.findall(str(text)):
            low = tok.lower()
            if low in STOPWORDS or low in known_skills:
                continue
            if low.isdigit():
                continue
            counts[low] = counts.get(low, 0) + 1
    top = sorted(counts.items(), key=lambda kv: (-kv[1], kv[0]))[:50]
    result["top_unrecognised_tokens"] = [{"token": t, "count": c} for t, c in top]

    return result


def discover_partitions(local, base):
    if local:
        parts = []
        root = Path(base)
        if not root.exists():
            return parts
        for country_dir in sorted(root.iterdir()):
            if not country_dir.is_dir():
                continue
            for cat_dir in sorted(country_dir.iterdir()):
                if cat_dir.is_dir() and (cat_dir / "index.parquet").exists():
                    parts.append((country_dir.name, cat_dir.name))
        return parts
    return []


def main():
    parser = argparse.ArgumentParser(description="Audit ApplyAllAI job Parquet shards.")
    parser.add_argument("--local-dir", help="Local directory containing country/category shards.")
    parser.add_argument("--hf", action="store_true", help="Query Hugging Face httpfs (default remote).")
    parser.add_argument("--partitions", nargs="*", help="country/category pairs, e.g. US/it_software")
    parser.add_argument("--base", default=".", help="Base path for local mode.")
    parser.add_argument("--known-skills", help="File with one known skill per line.")
    parser.add_argument("--json", help="Write JSON summary to this path.")
    args = parser.parse_args()

    local = bool(args.local_dir)
    base = args.local_dir if local else (args.base or ".")
    known_skills = _load_known_skills(args.known_skills)

    if args.partitions:
        parts = []
        for p in args.partitions:
            if "/" in p:
                c, cat = p.split("/", 1)
                parts.append((c, cat))
    elif local:
        parts = discover_partitions(local, base)
    else:
        # default common partitions
        parts = [("GLOBAL_REMOTE", "general")]

    con = _connect(local or args.hf)
    reports = []
    for country, category in parts:
        rep = audit_partition(con, base, country, category, local, known_skills)
        reports.append(rep)
        print(f"{country}/{category}: total={rep.get('total_jobs', 0)} "
              f"empty_desc={rep.get('empty_or_near_empty_descriptions', 0)} "
              f"bad_url={rep.get('missing_or_invalid_apply_urls', 0)} "
              f"dup_url={rep.get('duplicate_ratio_apply_url', 0)} "
              f"dup_fp={rep.get('duplicate_ratio_employer_title', 0)}")

    if args.json:
        with open(args.json, "w", encoding="utf-8") as fh:
            json.dump(reports, fh, indent=2)
    con.close()


if __name__ == "__main__":
    main()
