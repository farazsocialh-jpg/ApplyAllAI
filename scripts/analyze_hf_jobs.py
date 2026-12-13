#!/usr/bin/env python3
"""Aggregate country x category x company counts from the HF job catalog.

Run this locally, in GitHub Actions, or in Google Colab. It reads the
partitioned Parquet files directly from Hugging Face via DuckDB httpfs.
Outbound internet access is required.
"""
import sys
import traceback

import duckdb
from huggingface_hub import HfApi

REPO_ID = "Ferax12/applyallai-jobs"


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
        files = HfApi().list_repo_files(REPO_ID, repo_type="dataset")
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


def main():
    con = duckdb.connect()
    try:
        con.execute("INSTALL httpfs; LOAD httpfs;")
    except Exception as exc:
        print(f"httpfs load failed: {exc}", file=sys.stderr)

    sql_template, params = build_source(con)
    if sql_template is None:
        print("No index.parquet files found; aborting.")
        return

    # The src fragment contains a ? placeholder; combine with the query's own
    # params by using a single execute with all params. We'll inline the fragment
    # and pass params first.
    src = sql_template  # "read_parquet(?, union_by_name=true)"

    print("=== JOBS BY COUNTRY (MAX -> MIN) ===")
    try:
        df = con.execute(
            f"SELECT country, COUNT(*) AS jobs, COUNT(DISTINCT company) AS companies "
            f"FROM {src} GROUP BY country ORDER BY jobs DESC",
            params,
        ).fetchdf()
        print(df.to_string(index=False))
    except Exception as exc:
        print(f"Query failed: {exc}", file=sys.stderr)
        traceback.print_exc()

    print("\n=== JOBS BY COUNTRY & CATEGORY (TOP 50) ===")
    try:
        df = con.execute(
            f"SELECT country, category, COUNT(*) AS jobs, COUNT(DISTINCT company) AS companies "
            f"FROM {src} GROUP BY country, category ORDER BY jobs DESC LIMIT 50",
            params,
        ).fetchdf()
        print(df.to_string(index=False))
    except Exception as exc:
        print(f"Query failed: {exc}", file=sys.stderr)
        traceback.print_exc()

    print("\n=== TOP 30 COMPANIES ===")
    try:
        df = con.execute(
            f"SELECT company, country, category, COUNT(*) AS jobs "
            f"FROM {src} GROUP BY company, country, category ORDER BY jobs DESC LIMIT 30",
            params,
        ).fetchdf()
        print(df.to_string(index=False))
    except Exception as exc:
        print(f"Query failed: {exc}", file=sys.stderr)
        traceback.print_exc()


if __name__ == "__main__":
    main()
