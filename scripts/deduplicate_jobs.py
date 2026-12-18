from __future__ import annotations

from collections import defaultdict
from urllib.parse import urlparse, urlunparse
from typing import Any


def canonicalize_url(raw_url: str | None) -> str:
    if not raw_url:
        return ""
    parsed = urlparse(raw_url.strip())
    if not parsed.scheme or not parsed.netloc:
        return raw_url.strip().lower()
    clean_path = parsed.path.rstrip("/") or "/"
    return urlunparse((parsed.scheme.lower(), parsed.netloc.lower(), clean_path, "", "", ""))


def deduplicate_canonical_jobs(jobs: list[dict[str, Any]]) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    canonical_by_key: dict[str, dict[str, Any]] = {}
    url_to_canonical_id: dict[str, str] = {}
    hash_to_canonical_id: dict[str, str] = {}
    occurrences: list[dict[str, Any]] = []

    for job in jobs:
        src_id = str(job.get("source_id") or "")
        src_job_id = str(job.get("source_job_id") or "")
        canon_url = canonicalize_url(job.get("application_url") or job.get("original_job_url"))
        content_hash = str(job.get("content_hash") or "")

        matched_id: str | None = None
        match_reason: str | None = None

        exact_key = f"{src_id}::{src_job_id}" if src_job_id else ""
        if exact_key and exact_key in canonical_by_key:
            matched_id = canonical_by_key[exact_key]["job_id"]
            match_reason = "EXACT_SOURCE_JOB_ID"
        elif canon_url and canon_url in url_to_canonical_id:
            existing_id = url_to_canonical_id[canon_url]
            matched_id = existing_id
            match_reason = "CANONICAL_APPLICATION_URL"
        elif content_hash and content_hash in hash_to_canonical_id:
            matched_id = hash_to_canonical_id[content_hash]
            match_reason = "CONTENT_HASH"

        if matched_id is None:
            record = dict(job)
            record.setdefault("sources_seen", [])
            if src_id and src_id not in record["sources_seen"]:
                record["sources_seen"].append(src_id)
            record["canonical_application_url"] = canon_url
            canonical_by_key[record["job_id"]] = record
            if exact_key:
                canonical_by_key[exact_key] = record
            if canon_url:
                url_to_canonical_id[canon_url] = record["job_id"]
            if content_hash:
                hash_to_canonical_id[content_hash] = record["job_id"]
        else:
            existing = canonical_by_key[matched_id]
            if src_id and src_id not in existing.setdefault("sources_seen", []):
                existing["sources_seen"].append(src_id)
            if (job.get("last_seen_at") or "") > (existing.get("last_seen_at") or ""):
                existing["last_seen_at"] = job.get("last_seen_at")
            occurrences.append(
                {
                    "canonical_job_id": matched_id,
                    "duplicate_job_id": job.get("job_id"),
                    "source_id": src_id,
                    "source_job_id": src_job_id,
                    "match_reason": match_reason,
                }
            )

    unique_records = [v for k, v in canonical_by_key.items() if "::" not in k]
    return unique_records, occurrences


def main() -> int:
    import argparse, json, sys
    from pathlib import Path
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", required=True)
    ap.add_argument("--output", required=True)
    ap.add_argument("--occurrences", default=None)
    args = ap.parse_args()

    jobs = []
    bad_lines = 0
    with Path(args.input).open("r", encoding="utf-8", errors="replace") as f:
        for lineno, line in enumerate(f, 1):
            line = line.strip()
            if not line:
                continue
            try:
                jobs.append(json.loads(line))
            except json.JSONDecodeError as exc:
                bad_lines += 1
                print(f"[dedupe] skipping malformed JSONL line {lineno}: {exc}", file=sys.stderr)

    unique, occurrences = deduplicate_canonical_jobs(jobs)

    out_path = Path(args.output)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with out_path.open("w", encoding="utf-8") as out:
        for j in unique:
            out.write(json.dumps(j, ensure_ascii=False))
            out.write("\n")

    if args.occurrences:
        occ_path = Path(args.occurrences)
        occ_path.parent.mkdir(parents=True, exist_ok=True)
        with occ_path.open("w", encoding="utf-8") as out:
            for o in occurrences:
                out.write(json.dumps(o, ensure_ascii=False))
                out.write("\n")

    print(f"[dedupe] read={len(jobs)} unique={len(unique)} duplicates={len(occurrences)} bad_lines={bad_lines}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
