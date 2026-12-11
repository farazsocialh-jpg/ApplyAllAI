#!/usr/bin/env python3
"""Sync active job records into a partitioned Hugging Face dataset."""

import argparse
import gzip
import json
import os
import sys
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path

import duckdb
from bs4 import BeautifulSoup
from huggingface_hub import HfApi

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

REPO_ID = "Ferax12/applyallai-jobs"


def load_records(path):
    path = Path(path)
    records = []
    if path.suffix.lower() == ".jsonl":
        with path.open(encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if line:
                    records.append(json.loads(line))
    elif path.suffix.lower() == ".json":
        data = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(data, dict):
            data = data.get("jobs", data.get("records", []))
        records = data
    elif path.suffix.lower() == ".csv":
        import csv
        with path.open(newline="", encoding="utf-8") as f:
            records = [r for r in csv.DictReader(f)]
    elif path.suffix.lower() == ".parquet":
        con = duckdb.connect()
        rows = con.execute("SELECT * FROM read_parquet(?)", [str(path)]).fetchall()
        cols = [d[0] for d in con.description]
        records = [dict(zip(cols, r)) for r in rows]
    return records


def write_jsonl(records, path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as f:
        for r in records:
            f.write(json.dumps(r, default=str, ensure_ascii=False) + "\n")


def strip_html(text):
    if not text:
        return ""
    return BeautifulSoup(str(text), "html.parser").get_text(" ", strip=True)


def generate_stub_records():
    return [
        {
            "job_id": "1",
            "title": "Backend Engineer",
            "company": "Acme Corp",
            "country": "US",
            "category": "engineering",
            "location": "Remote",
            "remote": True,
            "salary_min": 120000,
            "salary_max": 160000,
            "posted_at": "2026-11-01",
            "closing_date": "2026-12-31",
            "apply_url": "https://example.com/jobs/1",
            "description_text": "<p>Build APIs.</p>",
        },
        {
            "job_id": "2",
            "title": "Data Analyst",
            "company": "Globex",
            "country": "US",
            "category": "data",
            "location": "New York",
            "remote": False,
            "salary_min": 90000,
            "salary_max": 110000,
            "posted_at": "2026-10-15",
            "closing_date": None,
            "apply_url": "https://example.com/jobs/2",
            "description_text": "<div>Analyze data.</div>",
        },
    ]


def write_edge_shard(con, country: str, category: str, out_root: Path, max_rows: int = 400) -> Path:
    """Write a ~150-300 KB gzipped JSON shard for instant Android CDN hydration."""
    shard_dir = out_root / "shards" / str(country)
    shard_dir.mkdir(parents=True, exist_ok=True)
    shard_path = shard_dir / f"{category}.json.gz"

    rows = con.execute(
        """
        SELECT job_id, title, company, country, category, location, remote,
               salary_min, salary_max, CAST(posted_at AS VARCHAR) AS posted_at,
               CAST(closing_date AS VARCHAR) AS closing_date, apply_url
        FROM merged_index_dedup
        ORDER BY posted_at DESC NULLS LAST
        LIMIT ?
        """,
        [max_rows],
    ).fetchall()
    cols = ["id", "title", "company", "country", "category", "location_text",
            "remote", "salary_min", "salary_max", "posted_at", "closing_at", "job_url"]
    listings = []
    for row in rows:
        item = dict(zip(cols, row))
        item["source"] = "huggingface"
        item["work_mode"] = "remote" if item.pop("remote", False) else "unknown"
        item.setdefault("employment_type", "full-time")
        item.setdefault("description", f"{item.get('title', '')} at {item.get('company', '')}")
        item.setdefault("skills", [])
        item.setdefault("salary_currency", None)
        item.setdefault("remote_scope", "UNCLEAR")
        listings.append(item)

    with gzip.open(shard_path, "wt", encoding="utf-8") as gz:
        json.dump({"listings": listings}, gz, separators=(",", ":"), ensure_ascii=False)
    return shard_path


def sync_neon_hot_index(records: list[dict], dsn: str, keep_days: int = 14) -> int:
    """Upsert lean 14-day hot index into Neon and prune older rows."""
    if not dsn:
        return 0
    sys.path.insert(0, str(ROOT))
    from backend.app.services.job_index import NormalizedJob, PostgresJobIndex

    cutoff = datetime.now(timezone.utc) - timedelta(days=keep_days)
    hot_jobs: list[NormalizedJob] = []
    for r in records:
        posted = r.get("posted_at")
        if isinstance(posted, str) and posted[:10] < cutoff.strftime("%Y-%m-%d"):
            continue
        desc = (r.get("description_text") or "").strip()
        try:
            hot_jobs.append(
                NormalizedJob(
                    source=r.get("source") or "huggingface",
                    source_job_id=str(r.get("job_id") or "") or None,
                    title=r["title"],
                    company=r.get("company") or "Unspecified employer",
                    location_text=r.get("location"),
                    country=r.get("country"),
                    work_mode="remote" if r.get("remote") else (r.get("work_mode") or "unknown"),
                    employment_type=r.get("employment_type") or "full-time",
                    salary_min=r.get("salary_min"),
                    salary_max=r.get("salary_max"),
                    description=desc[:300] if desc else None,
                    posted_at=r.get("posted_at"),
                    closing_at=r.get("closing_date"),
                    job_url=r["apply_url"],
                    raw={},
                )
            )
        except Exception:
            continue

    index = PostgresJobIndex(dsn)
    added = index.upsert(hot_jobs)
    with index._connect() as conn:
        conn.execute(
            "DELETE FROM job_index WHERE posted_at IS NOT NULL AND posted_at < now() - (%s || ' days')::interval",
            [str(keep_days)],
        )
    return added


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--region", default=None)
    parser.add_argument("--chunk", type=int, default=0)
    parser.add_argument("--chunks", type=int, default=1)
    parser.add_argument("--input", nargs="+", default=None)
    parser.add_argument("--input-dir", default=None)
    parser.add_argument("--output-dir", default=None)
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()

    if args.input or args.input_dir:
        files = []
        if args.input:
            for p in args.input:
                files.append(Path(p))
        if args.input_dir:
            d = Path(args.input_dir)
            files.extend(sorted(d.glob("*.jsonl")))
        records = []
        for f in files:
            records.extend(load_records(f))
        import classify_jobs
        records = classify_jobs.classify_records(records)
        # skip the elif branch by setting a flag
        _loaded = True
    elif args.region:
        import fetch_sources
        import classify_jobs
        records = fetch_sources.fetch_region(args.region, chunk=args.chunk, chunks=args.chunks)
        records = classify_jobs.classify_records(records)
    else:
        records = generate_stub_records()
        import classify_jobs
        records = classify_jobs.classify_records(records)

    if not records:
        print("No records to sync.")
        return

    # strip html
    for r in records:
        r["description_text"] = strip_html(r.get("description_text"))

    # ensure job_id
    import hashlib
    for r in records:
        if not r.get("job_id"):
            base = (r.get("apply_url") or "") + "|" + (r.get("title") or "")
            r["job_id"] = hashlib.md5(base.encode()).hexdigest()
        if not r.get("country"):
            r["country"] = "GLOBAL_REMOTE" if r.get("remote") else "UNKNOWN"

    if args.output_dir:
        out_root = Path(args.output_dir)
    else:
        out_root = Path(tempfile.mkdtemp(prefix="hf_jobs_"))
    out_root.mkdir(parents=True, exist_ok=True)

    tmp_json = Path(tempfile.mktemp(suffix=".jsonl"))
    write_jsonl(records, tmp_json)

    con = duckdb.connect()
    con.execute(
        """
        CREATE TABLE raw AS
        SELECT
            CAST(job_id AS VARCHAR) AS job_id,
            CAST(title AS VARCHAR) AS title,
            CAST(company AS VARCHAR) AS company,
            CAST(country AS VARCHAR) AS country,
            CAST(category AS VARCHAR) AS category,
            CAST(location AS VARCHAR) AS location,
            CAST(remote AS BOOLEAN) AS remote,
            CAST(salary_min AS DOUBLE) AS salary_min,
            CAST(salary_max AS DOUBLE) AS salary_max,
            CAST(posted_at AS DATE) AS posted_at,
            CAST(closing_date AS DATE) AS closing_date,
            CAST(apply_url AS VARCHAR) AS apply_url,
            CAST(description_text AS VARCHAR) AS description_text
        FROM read_json_auto(?)
        """,
        [str(tmp_json)],
    )

    con.execute(
        """
        CREATE TABLE deduped AS
        SELECT * EXCLUDE (rn) FROM (
            SELECT *,
                ROW_NUMBER() OVER (
                    PARTITION BY md5(lower(trim(coalesce(company, '')) || '|' || trim(coalesce(title, '')) || '|' || trim(coalesce(country, ''))))
                    ORDER BY posted_at DESC NULLS LAST
                ) AS rn
            FROM raw
        ) WHERE rn = 1
        """
    )

    con.execute(
        """
        CREATE TABLE active AS
        SELECT * FROM deduped
        WHERE NOT (
            (closing_date IS NOT NULL AND closing_date < CURRENT_DATE)
            OR (closing_date IS NULL AND posted_at < CURRENT_DATE - INTERVAL '30 days')
        )
        """
    )

    partitions = con.execute(
        "SELECT DISTINCT country, category FROM active ORDER BY country, category"
    ).fetchall()

    INDEX_COLS = "job_id, title, company, country, category, location, remote, salary_min, salary_max, posted_at, closing_date, apply_url"

    token = os.environ.get("HF_TOKEN") if not args.dry_run else None

    def try_download(rel):
        if not token:
            return None
        try:
            from huggingface_hub import hf_hub_download
            return hf_hub_download(repo_id=REPO_ID, filename=rel, repo_type="dataset", token=token)
        except Exception:
            return None

    CANON = "md5(lower(trim(coalesce(company, '')) || '|' || trim(coalesce(title, '')) || '|' || trim(coalesce(country, ''))))"

    any_changed = False
    for country, category in partitions:
        folder = out_root / str(country) / str(category)
        folder.mkdir(parents=True, exist_ok=True)
        index_path = folder / "index.parquet"
        desc_path = folder / "descriptions.parquet"

        existing_index = try_download(f"{country}/{category}/index.parquet")
        existing_desc = try_download(f"{country}/{category}/descriptions.parquet")

        # existing signature for no-op detection
        existing_sig = set()
        if existing_index:
            try:
                rows = con.execute("SELECT job_id, posted_at FROM read_parquet(?)", [existing_index]).fetchall()
                existing_sig = set((str(r[0]), str(r[1])) for r in rows)
            except Exception:
                existing_sig = set()

        # merged_index with _prio
        if existing_index:
            try:
                con.execute(f"CREATE OR REPLACE TABLE merged_index AS SELECT {INDEX_COLS}, 0 AS _prio FROM read_parquet(?)", [existing_index])
            except Exception:
                con.execute(f"CREATE OR REPLACE TABLE merged_index AS SELECT {INDEX_COLS}, 0 AS _prio FROM active WHERE 1=0")
        else:
            con.execute(f"CREATE OR REPLACE TABLE merged_index AS SELECT {INDEX_COLS}, 0 AS _prio FROM active WHERE 1=0")
        con.execute(
            f"INSERT INTO merged_index ({INDEX_COLS}, _prio) SELECT {INDEX_COLS}, 1 FROM active WHERE country = ? AND category = ?",
            [country, category],
        )
        # canonical dedup
        con.execute(
            f"""
            CREATE OR REPLACE TABLE merged_index_dedup AS
            SELECT {INDEX_COLS} FROM (
                SELECT *,
                    ROW_NUMBER() OVER (
                        PARTITION BY {CANON}
                        ORDER BY posted_at DESC NULLS LAST, _prio DESC
                    ) AS _rn
                FROM merged_index
            ) WHERE _rn = 1
            """
        )
        # prune expired
        con.execute(
            """
            DELETE FROM merged_index_dedup
            WHERE (closing_date IS NOT NULL AND closing_date < CURRENT_DATE)
               OR (closing_date IS NULL AND posted_at < CURRENT_DATE - INTERVAL '30 days')
            """
        )

        # new signature
        new_rows = con.execute("SELECT job_id, posted_at FROM merged_index_dedup").fetchall()
        new_sig = set((str(r[0]), str(r[1])) for r in new_rows)

        if new_sig == existing_sig and existing_index is not None:
            # unchanged partition: skip writing
            continue

        any_changed = True

        con.execute(
            f"""
            COPY (
                SELECT {INDEX_COLS}
                FROM merged_index_dedup
                ORDER BY country, category, posted_at DESC NULLS LAST
            ) TO ? (FORMAT PARQUET, COMPRESSION ZSTD, ROW_GROUP_SIZE 10000)
            """,
            [str(index_path)],
        )

        # Edge shard for instant Android CDN hydration
        write_edge_shard(con, country, category, out_root)

        # descriptions merge (prefer new)
        con.execute("CREATE OR REPLACE TABLE merged_desc AS SELECT job_id, description_text, 0 AS _prio FROM active WHERE 1=0")
        if existing_desc:
            try:
                con.execute("INSERT INTO merged_desc (job_id, description_text, _prio) SELECT job_id, description_text, 0 FROM read_parquet(?)", [existing_desc])
            except Exception:
                pass
        con.execute(
            "INSERT INTO merged_desc (job_id, description_text, _prio) SELECT job_id, description_text, 1 FROM active WHERE country = ? AND category = ?",
            [country, category],
        )
        con.execute(
            """
            CREATE OR REPLACE TABLE merged_desc_dedup AS
            SELECT job_id, description_text FROM (
                SELECT job_id, description_text,
                       ROW_NUMBER() OVER (PARTITION BY job_id ORDER BY _prio DESC, (description_text IS NULL) ASC) AS _rn
                FROM merged_desc
            ) WHERE _rn = 1
            """
        )
        # keep descriptions 1:1 with merged_index_dedup
        con.execute(
            """
            DELETE FROM merged_desc_dedup
            WHERE job_id NOT IN (SELECT job_id FROM merged_index_dedup)
            """
        )
        con.execute(
            """
            COPY (
                SELECT job_id, description_text
                FROM merged_desc_dedup
            ) TO ? (FORMAT PARQUET, COMPRESSION ZSTD)
            """,
            [str(desc_path)],
        )

    try:
        tmp_json.unlink(missing_ok=True)
    except Exception:
        pass

    total = con.execute("SELECT COUNT(*) FROM active").fetchone()[0]
    print(f"Prepared {total} active jobs into {out_root} ({len(partitions)} partitions)")

    # Sync lean 14-day hot index to Neon (best-effort; requires NEON_DATABASE_URL).
    try:
        added = sync_neon_hot_index(records, os.environ.get("NEON_DATABASE_URL", ""))
        print(f"Synced {added} hot jobs to Neon")
    except Exception as exc:  # noqa: BLE001
        print(f"Neon hot index sync failed: {exc}")

    if args.dry_run:
        print("Dry run: skipping Hugging Face upload.")
        return

    if not any_changed:
        print("No partitions changed; skipping Hugging Face upload.")
        return

    token = os.environ.get("HF_TOKEN")
    if not token:
        raise RuntimeError("HF_TOKEN environment variable is required")

    api = HfApi(token=token)
    api.create_repo(REPO_ID, repo_type="dataset", private=False, exist_ok=True)
    api.upload_folder(
        folder_path=str(out_root),
        repo_id=REPO_ID,
        repo_type="dataset",
        commit_message="Sync active jobs",
    )
    print(f"Uploaded partitioned dataset from {out_root}")


if __name__ == "__main__":
    main()
