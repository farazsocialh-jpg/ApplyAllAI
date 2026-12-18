#!/usr/bin/env python3
"""Aggregate country x category x company counts from the HF job catalog.

Run this locally, in GitHub Actions, or in Google Colab. It reads the
partitioned Parquet files directly from Hugging Face via DuckDB httpfs.
Outbound internet access is required.
"""
import os
import sys
import traceback
from pathlib import Path

import duckdb
from huggingface_hub import HfApi

REPO_ID = "Ferax12/applyallai-jobs"

# Only the columns the report needs. Keeping the projection small makes the
# one-time snapshot cheaper to download and to keep in memory.
COLS = "job_id, title, company, country, category"


def build_source(con):
    """Return (sql_fragment, params) for read_parquet over index.parquet files."""
    # Primary: glob over the hf:// filesystem.
    glob_base = "hf://datasets/Ferax12/applyallai-jobs/*/*/index.parquet"
    try:
        n = con.execute(
            "SELECT COUNT(*) FROM read_parquet(?, union_by_name=true)",
            [glob_base],
        ).fetchone()[0]
        print(f"Glob matched rows: {n}", file=sys.stderr)
        if n and n > 0:
            return "read_parquet(?, union_by_name=true)", [glob_base]
    except Exception as exc:
        print(f"Glob read failed: {exc}", file=sys.stderr)
        traceback.print_exc()

    # Fallback: enumerate index.parquet files via the Hugging Face API.
    try:
        files = HfApi(token=os.environ.get("HF_TOKEN")).list_repo_files(
            REPO_ID, repo_type="dataset"
        )
    except Exception as exc:
        print(f"Unable to list repo files: {exc}", file=sys.stderr)
        traceback.print_exc()
        return None, None

    index_files = [f for f in files if f.endswith("index.parquet")]
    print(f"Enumerated {len(index_files)} index.parquet files", file=sys.stderr)
    if not index_files:
        return None, None

    paths = [f"hf://datasets/{REPO_ID}/{f}" for f in index_files]
    return "read_parquet(?, union_by_name=true)", [paths]


def setup_hf_auth(con):
    """Use HF_TOKEN when present so requests are not limited as anonymous."""
    token = os.environ.get("HF_TOKEN")
    if token:
        try:
            cache = Path.home() / ".cache" / "huggingface"
            cache.mkdir(parents=True, exist_ok=True)
            token_file = cache / "token"
            token_file.write_text(token, encoding="utf-8")
            token_file.chmod(0o600)
        except OSError as exc:
            print(f"Could not store HF token: {exc}", file=sys.stderr)
    try:
        con.execute("CREATE SECRET (TYPE huggingface, PROVIDER credential_chain)")
    except Exception as exc:
        print(f"Hugging Face secret not set: {exc}", file=sys.stderr)


def load_snapshot(con):
    """Read the dataset once into a local table.

    Every report below then scans this table instead of downloading the
    partitions again. This keeps Hugging Face requests to one pass and avoids
    HTTP 429 rate limits in the middle of the report.
    """
    con.execute("SET http_retries=10")
    con.execute("SET http_retry_wait_ms=2000")
    con.execute("SET http_retry_backoff=2.0")

    sql_template, params = build_source(con)
    if sql_template is None:
        return False

    try:
        con.execute(
            f"CREATE TEMP TABLE jobs AS SELECT {COLS} FROM {sql_template}",
            params,
        )
    except Exception as exc:
        print(f"Snapshot load failed: {exc}", file=sys.stderr)
        traceback.print_exc()
        return False

    n = con.execute("SELECT COUNT(*) FROM jobs").fetchone()[0]
    print(f"Snapshot rows: {n}", file=sys.stderr)
    return n > 0


def report(con, title, sql):
    print(f"\n=== {title} ===")
    try:
        df = con.execute(sql).fetchdf()
        print(df.to_string(index=False))
    except Exception as exc:
        print(f"Query failed: {exc}", file=sys.stderr)
        traceback.print_exc()


def main():
    con = duckdb.connect()
    try:
        con.execute("INSTALL httpfs; LOAD httpfs;")
    except Exception as exc:
        print(f"httpfs load failed: {exc}", file=sys.stderr)

    setup_hf_auth(con)

    if not load_snapshot(con):
        print("No index.parquet rows found; aborting.")
        return

    report(
        con,
        "JOBS BY COUNTRY (MAX -> MIN)",
        "SELECT country, COUNT(*) AS jobs, COUNT(DISTINCT company) AS companies "
        "FROM jobs GROUP BY country ORDER BY jobs DESC",
    )

    report(
        con,
        "JOBS BY COUNTRY & CATEGORY (TOP 50)",
        "SELECT country, category, COUNT(*) AS jobs, "
        "COUNT(DISTINCT company) AS companies "
        "FROM jobs GROUP BY country, category ORDER BY jobs DESC LIMIT 50",
    )

    report(
        con,
        "TOP 30 COMPANIES",
        "SELECT company, COUNT(*) AS jobs, COUNT(DISTINCT country) AS countries, "
        "COUNT(DISTINCT category) AS categories "
        "FROM jobs WHERE coalesce(trim(company), '') <> '' "
        "GROUP BY company ORDER BY jobs DESC LIMIT 30",
    )

    report(
        con,
        "DUPLICATES BY job_id",
        "SELECT COUNT(*) AS total_rows, COUNT(DISTINCT job_id) AS distinct_job_ids, "
        "COUNT(*) - COUNT(DISTINCT job_id) AS extra_rows FROM jobs",
    )
    report(
        con,
        "TOP DUPLICATE job_ids",
        "SELECT job_id, COUNT(*) AS n FROM jobs GROUP BY job_id "
        "HAVING COUNT(*) > 1 ORDER BY n DESC, job_id LIMIT 20",
    )

    report(
        con,
        "DUPLICATES BY canonical key (company|title|country)",
        """
        WITH base AS (
            SELECT lower(trim(coalesce(company, ''))) || '|' ||
                   lower(trim(coalesce(title, ''))) || '|' ||
                   lower(trim(coalesce(country, ''))) AS ckey
            FROM jobs
        ),
        grouped AS (
            SELECT ckey, COUNT(*) AS cnt FROM base GROUP BY ckey
        )
        SELECT
            (SELECT COUNT(*) FROM base) AS total_rows,
            (SELECT COUNT(DISTINCT ckey) FROM base) AS distinct_keys,
            (SELECT COUNT(*) FROM base) - (SELECT COUNT(DISTINCT ckey) FROM base) AS extra_rows,
            (SELECT COUNT(*) FROM grouped WHERE cnt > 1) AS dup_groups
        """,
    )
    report(
        con,
        "TOP DUPLICATE canonical keys",
        """
        SELECT company, title, country, COUNT(*) AS n
        FROM jobs
        GROUP BY company, title, country
        HAVING COUNT(*) > 1
        ORDER BY n DESC, company, title
        LIMIT 20
        """,
    )


if __name__ == "__main__":
    main()
