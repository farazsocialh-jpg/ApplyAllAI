#!/usr/bin/env python3
"""One-time cleanup of the existing Ferax12/applyallai-jobs dataset."""

import argparse
import os
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import duckdb
from huggingface_hub import HfApi

REPO_ID = "Ferax12/applyallai-jobs"
INDEX_COLS = "job_id, title, company, country, category, location, remote, salary_min, salary_max, posted_at, closing_date, apply_url"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--token", default=os.environ.get("HF_TOKEN"))
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    token = args.token
    if not token and not args.dry_run:
        raise SystemExit("HF_TOKEN is required")

    api = HfApi(token=token) if token else None
    files = api.list_repo_files(REPO_ID, repo_type="dataset") if api else []
    index_paths = [f for f in files if f.count("/") == 2 and f.endswith("/index.parquet")]
    print(f"Found {len(index_paths)} index partitions")

    con = duckdb.connect()
    idx_local = []
    desc_local = []
    for rel in index_paths:
        if not token:
            continue
        from huggingface_hub import hf_hub_download
        p = hf_hub_download(repo_id=REPO_ID, filename=rel, repo_type="dataset", token=token)
        idx_local.append((rel, p))
        drel = rel.replace("index.parquet", "descriptions.parquet")
        try:
            dp = hf_hub_download(repo_id=REPO_ID, filename=drel, repo_type="dataset", token=token)
            desc_local.append((drel, dp))
        except Exception:
            pass

    if not idx_local:
        print("No index files downloaded; nothing to do.")
        return

    idx_paths = [p for _, p in idx_local]
    con.execute(
        f"CREATE TABLE idx AS SELECT {INDEX_COLS} FROM read_parquet(?, union_by_name=true)",
        [idx_paths],
    )

    desc_paths = [p for _, p in desc_local]
    if desc_paths:
        con.execute(
            "CREATE TABLE dsc AS SELECT job_id, description_text FROM read_parquet(?, union_by_name=true)",
            [desc_paths],
        )
    else:
        con.execute("CREATE TABLE dsc AS SELECT CAST(NULL AS VARCHAR) AS job_id, CAST(NULL AS VARCHAR) AS description_text WHERE 1=0")

    con.execute(
        """
        CREATE TABLE joined AS
        SELECT i.*, COALESCE(d.description_text, '') AS description_text
        FROM idx i LEFT JOIN dsc d ON i.job_id = d.job_id
        """
    )

    # "GL" is not Greenland here: sources use it as a global placeholder.
    # Infer the real country from the location text instead.
    import fetch_sources
    gl_rows = con.execute(
        "SELECT job_id, location, remote FROM joined WHERE upper(coalesce(country, '')) = 'GL'"
    ).fetchall()
    fixes = []
    for job_id, location, remote in gl_rows:
        iso = fetch_sources.infer_country_from_location(location)
        if not iso:
            loc = str(location or "").lower()
            globalish = bool(remote) or any(
                word in loc for word in ("global", "remote", "worldwide", "anywhere")
            )
            iso = "GLOBAL_REMOTE" if globalish else "UNKNOWN"
        if iso.upper() == "GL" and "greenland" not in str(location or "").lower():
            iso = "UNKNOWN"
        fixes.append((job_id, iso))
    if fixes:
        con.execute("CREATE TABLE glfix (job_id VARCHAR, new_country VARCHAR)")
        con.executemany("INSERT INTO glfix VALUES (?, ?)", fixes)
        con.execute(
            "UPDATE joined SET country = g.new_country FROM glfix g WHERE joined.job_id = g.job_id"
        )
        print(f"Remapped {len(fixes)} GL rows from location")

    # Strip wrapping quotes and extra spaces so company/title counts merge.
    for col in ("company", "title"):
        con.execute(
            f"""
            UPDATE joined SET {col} = regexp_replace(
                regexp_replace(trim(coalesce({col}, '')), '^[\"''“”‘’]+', ''),
                '[\"''“”‘’]+$', ''
            )
            """
        )
        con.execute(
            f"UPDATE joined SET {col} = regexp_replace(trim({col}), '\\s+', ' ', 'g')"
        )

    rows = con.execute("SELECT * FROM joined WHERE lower(coalesce(category, '')) = 'general'").fetchall()
    cols = [d[0] for d in con.description]
    import classify_jobs
    recs = [dict(zip(cols, r)) for r in rows]
    recs = classify_jobs.classify_records(recs)
    for rec in recs:
        con.execute(
            "UPDATE joined SET category = ? WHERE job_id = ?",
            [rec.get("category", "general"), str(rec.get("job_id"))],
        )

    con.execute(
        """
        CREATE TABLE deduped AS
        SELECT * EXCLUDE (rn) FROM (
            SELECT *, ROW_NUMBER() OVER (PARTITION BY job_id ORDER BY posted_at DESC NULLS LAST) AS rn
            FROM joined
        ) WHERE rn = 1
        """
    )

    total = con.execute("SELECT COUNT(*) FROM deduped").fetchone()[0]
    print(f"Cleaned rows: {total}")

    if args.dry_run:
        print("Dry run: not writing or uploading.")
        return

    out_root = Path(tempfile.mkdtemp(prefix="hf_cleanup_"))
    out_root.mkdir(parents=True, exist_ok=True)
    (out_root / "README.md").write_text(
        "---\n"
        "configs:\n"
        "  - config_name: default\n"
        "    data_files:\n"
        "      - split: train\n"
        "        path: \"*/*/index.parquet\"\n"
        "---\n"
        "\n# ApplyAllAI Jobs\n",
        encoding="utf-8",
    )

    partitions = con.execute("SELECT DISTINCT country, category FROM deduped ORDER BY country, category").fetchall()
    for country, category in partitions:
        folder = out_root / str(country) / str(category)
        folder.mkdir(parents=True, exist_ok=True)
        con.execute(
            f"COPY (SELECT {INDEX_COLS} FROM deduped WHERE country = ? AND category = ?) TO ? (FORMAT PARQUET, COMPRESSION ZSTD)",
            [country, category, str(folder / "index.parquet")],
        )
        con.execute(
            """
            COPY (
                SELECT job_id, description_text FROM deduped
                WHERE country = ? AND category = ?
            ) TO ? (FORMAT PARQUET, COMPRESSION ZSTD)
            """,
            [country, category, str(folder / "descriptions.parquet")],
        )

    api.create_repo(REPO_ID, repo_type="dataset", private=False, exist_ok=True)
    api.upload_folder(
        folder_path=str(out_root),
        repo_id=REPO_ID,
        repo_type="dataset",
        commit_message="One-time cleanup: remap GL, reclassify, dedup job_id",
        # Remove partitions that the cleaned data no longer has (empty
        # country/category pairs). Edge shards stay untouched.
        delete_patterns="*/*/*.parquet",
    )
    print(f"Uploaded cleaned dataset from {out_root}")


if __name__ == "__main__":
    main()
