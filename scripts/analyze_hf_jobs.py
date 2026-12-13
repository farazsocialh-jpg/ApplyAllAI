#!/usr/bin/env python3
"""Aggregate country x category x company counts from the HF job catalog.

Run this locally, in GitHub Actions, or in Google Colab. It reads the
partitioned Parquet files directly from Hugging Face via DuckDB httpfs.
Outbound internet access is required.
"""
import duckdb

con = duckdb.connect()
con.execute("INSTALL httpfs; LOAD httpfs;")

base = "hf://datasets/Ferax12/applyallai-jobs/*/*/index.parquet"

print("=== JOBS BY COUNTRY (MAX -> MIN) ===")
print(con.execute(f"""
    SELECT country, COUNT(*) AS jobs, COUNT(DISTINCT company) AS companies
    FROM read_parquet('{base}', union_by_name=true)
    GROUP BY country
    ORDER BY jobs DESC
""").fetchdf().to_string(index=False))

print("\n=== JOBS BY COUNTRY & CATEGORY (TOP 50) ===")
print(con.execute(f"""
    SELECT country, category, COUNT(*) AS jobs, COUNT(DISTINCT company) AS companies
    FROM read_parquet('{base}', union_by_name=true)
    GROUP BY country, category
    ORDER BY jobs DESC
    LIMIT 50
""").fetchdf().to_string(index=False))

print("\n=== TOP 30 COMPANIES ===")
print(con.execute(f"""
    SELECT company, country, category, COUNT(*) AS jobs
    FROM read_parquet('{base}', union_by_name=true)
    GROUP BY company, country, category
    ORDER BY jobs DESC
    LIMIT 30
""").fetchdf().to_string(index=False))
