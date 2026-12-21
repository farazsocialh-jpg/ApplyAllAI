#!/usr/bin/env python3
"""Audit and normalize every */*/index.parquet schema in the HF job dataset."""

import os
from pathlib import Path
import duckdb
from huggingface_hub import HfApi, hf_hub_download

REPO_ID = "Ferax12/applyallai-jobs"
TOKEN = os.environ.get("HF_TOKEN")

# Canonical column list and types. Keep this aligned with INDEX_COLS in
# scripts/sync_hf_jobs.py so future syncs cannot reintroduce drift.
EXPECTED_COLS = [
    ("job_id", "VARCHAR"),
    ("title", "VARCHAR"),
    ("company", "VARCHAR"),
    ("country", "VARCHAR"),
    ("category", "VARCHAR"),
    ("location", "VARCHAR"),
    ("remote", "BOOLEAN"),
    ("salary_min", "BIGINT"),
    ("salary_max", "BIGINT"),
    ("posted_at", "VARCHAR"),
    ("closing_date", "VARCHAR"),
    ("apply_url", "VARCHAR"),
    ("skills_tags", "VARCHAR"),
    ("region", "VARCHAR"),
    ("remote_scope", "VARCHAR"),
    ("source_id", "VARCHAR"),
    ("source_name", "VARCHAR"),
    ("source_url", "VARCHAR"),
    ("source_job_id", "VARCHAR"),
    ("first_seen_at", "VARCHAR"),
    ("last_seen_at", "VARCHAR"),
    ("ingested_at", "VARCHAR"),
    ("country_code", "VARCHAR"),
    ("career_family", "VARCHAR"),
    ("content_hash", "VARCHAR"),
    ("deduplication_key", "VARCHAR"),
    ("parse_status", "VARCHAR"),
    ("parse_confidence", "DOUBLE"),
    ("min_years_exp", "INTEGER"),
    ("work_mode", "VARCHAR"),
    ("visa_sponsorship", "VARCHAR"),
    ("required_skills_json", "VARCHAR"),
    ("preferred_skills_json", "VARCHAR"),
    ("domain_tags_json", "VARCHAR"),
    ("freshness_days", "INTEGER"),
    ("is_truncated", "BOOLEAN"),
]

CANONICAL_CASTS = """
    TRY_CAST(job_id AS VARCHAR) AS job_id,
    TRY_CAST(title AS VARCHAR) AS title,
    TRY_CAST(company AS VARCHAR) AS company,
    TRY_CAST(country AS VARCHAR) AS country,
    TRY_CAST(category AS VARCHAR) AS category,
    TRY_CAST(location AS VARCHAR) AS location,
    TRY_CAST(remote AS BOOLEAN) AS remote,
    CASE WHEN isfinite(TRY_CAST(salary_min AS DOUBLE))
         THEN TRY_CAST(salary_min AS BIGINT) ELSE NULL END AS salary_min,
    CASE WHEN isfinite(TRY_CAST(salary_max AS DOUBLE))
         THEN TRY_CAST(salary_max AS BIGINT) ELSE NULL END AS salary_max,
    TRY_CAST(posted_at AS VARCHAR) AS posted_at,
    TRY_CAST(closing_date AS VARCHAR) AS closing_date,
    TRY_CAST(apply_url AS VARCHAR) AS apply_url,
    TRY_CAST(skills_tags AS VARCHAR) AS skills_tags,
    TRY_CAST(region AS VARCHAR) AS region,
    TRY_CAST(remote_scope AS VARCHAR) AS remote_scope,
    TRY_CAST(source_id AS VARCHAR) AS source_id,
    TRY_CAST(source_name AS VARCHAR) AS source_name,
    TRY_CAST(source_url AS VARCHAR) AS source_url,
    TRY_CAST(source_job_id AS VARCHAR) AS source_job_id,
    TRY_CAST(first_seen_at AS VARCHAR) AS first_seen_at,
    TRY_CAST(last_seen_at AS VARCHAR) AS last_seen_at,
    TRY_CAST(ingested_at AS VARCHAR) AS ingested_at,
    TRY_CAST(country_code AS VARCHAR) AS country_code,
    TRY_CAST(career_family AS VARCHAR) AS career_family,
    TRY_CAST(content_hash AS VARCHAR) AS content_hash,
    TRY_CAST(deduplication_key AS VARCHAR) AS deduplication_key,
    TRY_CAST(parse_status AS VARCHAR) AS parse_status,
    TRY_CAST(parse_confidence AS DOUBLE) AS parse_confidence,
    TRY_CAST(min_years_exp AS INTEGER) AS min_years_exp,
    TRY_CAST(work_mode AS VARCHAR) AS work_mode,
    TRY_CAST(visa_sponsorship AS VARCHAR) AS visa_sponsorship,
    TRY_CAST(required_skills_json AS VARCHAR) AS required_skills_json,
    TRY_CAST(preferred_skills_json AS VARCHAR) AS preferred_skills_json,
    TRY_CAST(domain_tags_json AS VARCHAR) AS domain_tags_json,
    TRY_CAST(freshness_days AS INTEGER) AS freshness_days,
    TRY_CAST(is_truncated AS BOOLEAN) AS is_truncated
"""

api = HfApi(token=TOKEN)
files = [f for f in api.list_repo_files(REPO_ID, repo_type="dataset") if f.endswith("/index.parquet")]
print(f"Found {len(files)} index.parquet files")

out_dir = Path("tmp_schema_fix")
out_dir.mkdir(exist_ok=True)
con = duckdb.connect()
uploads = []

for path in sorted(files):
    local = hf_hub_download(REPO_ID, filename=path, repo_type="dataset", token=TOKEN)
    desc = [(r[0], r[1]) for r in con.execute("DESCRIBE SELECT * FROM read_parquet(?)", [local]).fetchall()]
    if desc == EXPECTED_COLS:
        continue
    print(f"MISMATCH: {path} -> {desc}")
    existing_names = {name for name, _ in desc}
    select_parts = []
    for name, typ in EXPECTED_COLS:
        if name in existing_names:
            select_parts.append(f'TRY_CAST("{name}" AS {typ}) AS "{name}"')
        else:
            select_parts.append(f"CAST(NULL AS {typ}) AS \"{name}\"")
    fixed_path = out_dir / path.replace("/", "__")
    con.execute(
        f"COPY (SELECT {', '.join(select_parts)} FROM read_parquet(?)) "
        f"TO ? (FORMAT PARQUET, COMPRESSION ZSTD, ROW_GROUP_SIZE 10000)",
        [local, str(fixed_path)],
    )
    uploads.append((fixed_path, path))

print(f"Fixed {len(uploads)} mismatched files.")
if uploads and os.environ.get("APPLY_FIX") == "1":
    from huggingface_hub import CommitOperationAdd
    ops = [CommitOperationAdd(path_in_repo=repo_path, path_or_fileobj=str(fp)) for fp, repo_path in uploads]
    api.create_commit(repo_id=REPO_ID, repo_type="dataset", operations=ops, commit_message="Normalize index.parquet schemas")
    print("Uploaded all fixes in a single commit.")
PY