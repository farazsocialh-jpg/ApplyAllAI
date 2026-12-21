#!/usr/bin/env python3
"""One-time cleanup of the Ferax12/applyallai-jobs dataset.

Safety safeguards for this destructive-capable operation:

* Dry-run is the default.  No write or upload happens unless ``--apply`` is set.
* Actual deletion requires ``--confirm-delete DELETE`` and the target dataset
  must match the expected dataset id (``--confirm-dataset``).
* Only partitions that the cleaned dataset no longer contains are eligible for
  deletion (explicit ``<country>/<category>/(index|descriptions).parquet``).
* A large deletion requires a second confirmation (``--confirm-large-delete``).
* Existing files are downloaded to a backup directory before deletion.
* Every run writes a JSON audit log with the affected paths and counts.
* Jobs are never deleted because an upstream source stopped returning them;
  the cleanup only re-partitions the dataset's own existing records.
"""

import argparse
import json
import os
import re
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import duckdb
try:
    from huggingface_hub import HfApi
except Exception:  # pragma: no cover - optional in test-only environments
    HfApi = None

EXPECTED_REPO_ID = "Ferax12/applyallai-jobs"
REPO_ID = EXPECTED_REPO_ID
INDEX_COLS = "job_id, title, company, country, category, location, remote, salary_min, salary_max, posted_at, closing_date, apply_url"
PARTITION_FILE_RE = re.compile(r"^[^/]+/[^/]+/(index|descriptions)\.parquet$")
DELETE_CONFIRMATION = "DELETE"


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Safely clean and re-partition the HF jobs dataset.")
    parser.add_argument("--token", default=os.environ.get("HF_TOKEN"))
    parser.add_argument("--repo", default=EXPECTED_REPO_ID, help="Target dataset repo id (must match the expected dataset)")
    parser.add_argument(
        "--dry-run",
        dest="dry_run",
        action="store_true",
        default=True,
        help="Dry run: inspect and report only (default).",
    )
    parser.add_argument("--apply", dest="dry_run", action="store_false", help="Apply changes (requires confirmations).")
    parser.add_argument(
        "--confirm-delete",
        default="",
        help="Must equal DELETE together with --apply to allow any upload/deletion",
    )
    parser.add_argument(
        "--confirm-dataset",
        default="",
        help="Must equal the target repo id to allow deletion",
    )
    parser.add_argument(
        "--large-delete-threshold",
        type=int,
        default=50,
        help="If affected files >= threshold, --confirm-large-delete must also be provided",
    )
    parser.add_argument("--confirm-large-delete", default="", help="Must equal DELETE-LARGE for large deletions")
    parser.add_argument("--backup-dir", default="cleanup_backup", help="Local directory to back up files before deletion")
    parser.add_argument("--audit-log", default="cleanup_audit.json", help="Audit log JSON output path")
    parser.add_argument(
        "--prune-expired-days",
        type=int,
        default=0,
        help="Optional: drop jobs whose closing_date passed more than N days ago (0 keeps all).",
    )
    return parser


def validate_apply_guards(args) -> list[str]:
    """Return guard errors that block a destructive apply."""
    errors = []
    if args.repo != EXPECTED_REPO_ID:
        errors.append(f"target dataset {args.repo!r} does not match expected {EXPECTED_REPO_ID!r}")
    if args.dry_run:
        return errors
    if args.confirm_delete != DELETE_CONFIRMATION:
        errors.append("--apply requires --confirm-delete DELETE")
    if args.confirm_dataset != args.repo:
        errors.append("--apply requires --confirm-dataset to equal the target repo id")
    return errors


def partition_path(country, category, filename: str) -> str:
    """Dataset-relative path for one partition file."""
    return f"{country}/{category}/{filename}"


def eligible_removals(existing_files: list[str], written_files: set[str]) -> list[str]:
    """Explicitly eligible deletion targets: partition parquet files absent from output."""
    out = []
    for f in existing_files:
        if PARTITION_FILE_RE.match(f) and f not in written_files:
            out.append(f)
    return sorted(out)


def main(argv=None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    guard_errors = validate_apply_guards(args)
    if guard_errors and not args.dry_run:
        for err in guard_errors:
            print(f"[cleanup] BLOCKED: {err}", file=sys.stderr)
        _write_audit(args, {"blocked": True, "errors": guard_errors})
        return 2
    if args.repo != EXPECTED_REPO_ID:
        print(f"[cleanup] invalid target dataset: {args.repo}", file=sys.stderr)
        return 2
    token = args.token
    if not token:
        print("[cleanup] HF_TOKEN is not set; nothing can be inspected or changed. Dry-run only.")
        _write_audit(args, {"dry_run": True, "note": "no HF_TOKEN; no dataset access"})
        return 0

    if HfApi is None:
        print("[cleanup] huggingface_hub is not installed; dry-run only.")
        _write_audit(args, {"dry_run": True, "note": "huggingface_hub not installed"})
        return 0
    api = HfApi(token=token)
    files = api.list_repo_files(args.repo, repo_type="dataset")
    index_paths = [f for f in files if f.count("/") == 2 and f.endswith("/index.parquet")]
    print(f"Found {len(index_paths)} index partitions")

    con = duckdb.connect()
    files_set = set(files)
    idx_local = []
    desc_local = []

    def _download_one(rel):
        from huggingface_hub import hf_hub_download
        p = hf_hub_download(repo_id=args.repo, filename=rel, repo_type="dataset", token=token)
        drel = rel.replace("index.parquet", "descriptions.parquet")
        dp = None
        if drel in files_set:
            try:
                dp = hf_hub_download(repo_id=args.repo, filename=drel, repo_type="dataset", token=token)
            except Exception:
                dp = None
        return rel, p, drel, dp

    from concurrent.futures import ThreadPoolExecutor, as_completed
    with ThreadPoolExecutor(max_workers=8) as executor:
        futures = [executor.submit(_download_one, rel) for rel in index_paths]
        for future in as_completed(futures):
            rel, p, drel, dp = future.result()
            idx_local.append((rel, p))
            if dp is not None:
                desc_local.append((drel, dp))

    if not idx_local:
        print("No index files downloaded; nothing to do.")
        _write_audit(args, {"dry_run": args.dry_run, "note": "no index files"})
        return 0

    idx_paths = [p for _, p in idx_local]
    # Preserve every column in the existing index partitions. Projecting a
    # fixed subset here silently dropped newer fields such as skills_tags and
    # content_hash on every apply.
    con.execute(
        "CREATE TABLE idx AS SELECT * FROM read_parquet(?, union_by_name=true)",
        [idx_paths],
    )

    desc_paths = [p for _, p in desc_local]
    if desc_paths:
        con.execute(
            "CREATE TABLE dsc_raw AS SELECT * FROM read_parquet(?, union_by_name=true)",
            [desc_paths],
        )
        desc_names = [d[0] for d in con.execute("SELECT * FROM dsc_raw LIMIT 0").description]
        dsc_parts = ["COALESCE(CAST(job_id AS VARCHAR), '') AS job_id"]
        for col, default in (
            ("description_text", "''"),
            ("sections_json", "'{}'"),
            ("requirements_detail_json", "'[]'"),
            ("description_hash", "''"),
        ):
            if col in desc_names:
                if default == "''":
                    dsc_parts.append(f"COALESCE(CAST({col} AS VARCHAR), '') AS {col}")
                else:
                    dsc_parts.append(f"COALESCE(NULLIF(CAST({col} AS VARCHAR), ''), {default}) AS {col}")
            else:
                dsc_parts.append(f"{default} AS {col}")
        if "is_truncated" in desc_names:
            dsc_parts.append("COALESCE(TRY_CAST(is_truncated AS BOOLEAN), FALSE) AS is_truncated")
        else:
            dsc_parts.append("FALSE AS is_truncated")
        con.execute(f"CREATE TABLE dsc AS SELECT {', '.join(dsc_parts)} FROM dsc_raw")
    else:
        con.execute(
            "CREATE TABLE dsc AS SELECT CAST(NULL AS VARCHAR) AS job_id, "
            "CAST(NULL AS VARCHAR) AS description_text, "
            "CAST('{}' AS VARCHAR) AS sections_json, "
            "CAST('[]' AS VARCHAR) AS requirements_detail_json, "
            "CAST('' AS VARCHAR) AS description_hash, "
            "CAST(FALSE AS BOOLEAN) AS is_truncated WHERE 1=0"
        )

    idx_names = [d[0] for d in con.execute("SELECT * FROM idx LIMIT 0").description]
    joined_desc_cols = (
        "description_text",
        "sections_json",
        "requirements_detail_json",
        "description_hash",
        "is_truncated",
    )
    overlap = [c for c in joined_desc_cols if c in idx_names]
    idx_select_sql = "i.*" if not overlap else "i.* EXCLUDE (" + ", ".join(overlap) + ")"
    prev_truncated = "i.is_truncated" if "is_truncated" in idx_names else "FALSE"
    con.execute(
        f"""
        CREATE TABLE joined AS
        SELECT {idx_select_sql},
               COALESCE(d.description_text, '') AS description_text,
               COALESCE(d.sections_json, '{{}}') AS sections_json,
               COALESCE(d.requirements_detail_json, '[]') AS requirements_detail_json,
               COALESCE(d.description_hash, '') AS description_hash,
               COALESCE(d.is_truncated, {prev_truncated}) AS is_truncated
        FROM idx i LEFT JOIN dsc d ON i.job_id = d.job_id
        """
    )

    orig_counts = {
        (str(cc or ""), str(cat or "")): count
        for cc, cat, count in con.execute(
            "SELECT country, category, COUNT(*) FROM joined GROUP BY 1, 2"
        ).fetchall()
    }
    affected_partitions: set[tuple[str, str]] = set()

    # "GL" is not Greenland here: sources use it as a global placeholder.
    # Infer the real country from the location text instead.
    import fetch_sources
    gl_rows = con.execute(
        "SELECT job_id, location, remote, category FROM joined WHERE upper(coalesce(country, '')) = 'GL'"
    ).fetchall()
    fixes = []
    for job_id, location, remote, category in gl_rows:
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
        affected_partitions.add(("GL", str(category or "")))
        affected_partitions.add((str(iso), str(category or "")))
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
                regexp_replace(trim(coalesce({col}, '')), '^["''“”‘’]+', ''),
                '["''“”‘’]+$', ''
            )
            """
        )
        con.execute(
            f"UPDATE joined SET {col} = regexp_replace(trim({col}), '\\\\s+', ' ', 'g')"
        )

    rows = con.execute("SELECT * FROM joined WHERE lower(coalesce(category, '')) = 'general'").fetchall()
    cols = [d[0] for d in con.description]
    import classify_jobs
    recs = [dict(zip(cols, r)) for r in rows]
    recs = classify_jobs.classify_records(recs)
    old_category = {str(r[0]): str(r[1] or "general") for r in con.execute(
        "SELECT job_id, category FROM joined WHERE lower(coalesce(category, '')) = 'general'"
    ).fetchall()}
    category_fixes = []
    for rec in recs:
        job_id = str(rec.get("job_id"))
        new_category = str(rec.get("category", "general"))
        if old_category.get(job_id, "general") != new_category:
            affected_partitions.add((str(rec.get("country") or ""), "general"))
            affected_partitions.add((str(rec.get("country") or ""), new_category))
            category_fixes.append((job_id, new_category))
    if category_fixes:
        con.execute("CREATE TABLE catfix (job_id VARCHAR, new_category VARCHAR)")
        con.executemany("INSERT INTO catfix VALUES (?, ?)", category_fixes)
        con.execute(
            "UPDATE joined SET category = c.new_category FROM catfix c WHERE joined.job_id = c.job_id"
        )

    pruned_expired = 0
    if args.prune_expired_days and args.prune_expired_days > 0:
        names = [d[0] for d in con.execute("SELECT * FROM joined LIMIT 0").description]
        if "closing_date" in names:
            before_prune = con.execute("SELECT COUNT(*) FROM joined").fetchone()[0]
            con.execute(
                """
                DELETE FROM joined
                WHERE closing_date IS NOT NULL AND TRIM(CAST(closing_date AS VARCHAR)) <> ''
                  AND TRY_CAST(closing_date AS TIMESTAMP)
                      < now() - (? * INTERVAL '1 day')
                """,
                [args.prune_expired_days],
            )
            pruned_expired = before_prune - con.execute("SELECT COUNT(*) FROM joined").fetchone()[0]
            print(f"Pruned {pruned_expired} expired rows")

    con.execute(
        """
        CREATE TABLE deduped_id AS
        SELECT * EXCLUDE (rn) FROM (
            SELECT *, ROW_NUMBER() OVER (PARTITION BY job_id ORDER BY posted_at DESC NULLS LAST) AS rn
            FROM joined
        ) WHERE rn = 1
        """
    )

    deduped_names = [d[0] for d in con.execute("SELECT * FROM deduped_id LIMIT 0").description]
    if "content_hash" in deduped_names:
        # Same content-hash rule as sync_hf_jobs: identical postings collapse
        # even when two sources assigned different job ids.
        con.execute(
            """
            CREATE TABLE deduped AS
            SELECT * EXCLUDE (rn2) FROM (
                SELECT *, ROW_NUMBER() OVER (
                    PARTITION BY CASE
                        WHEN content_hash IS NULL OR TRIM(CAST(content_hash AS VARCHAR)) = '' THEN job_id
                        ELSE CAST(content_hash AS VARCHAR)
                    END
                    ORDER BY posted_at DESC NULLS LAST
                ) AS rn2
                FROM deduped_id
            ) WHERE rn2 = 1
            """
        )
        con.execute("DROP TABLE deduped_id")
    else:
        con.execute("ALTER TABLE deduped_id RENAME TO deduped")

    total = con.execute("SELECT COUNT(*) FROM deduped").fetchone()[0]
    print(f"Cleaned rows: {total}")

    partitions = con.execute("SELECT DISTINCT country, category FROM deduped ORDER BY country, category").fetchall()
    new_counts = {
        (str(cc or ""), str(cat or "")): count
        for cc, cat, count in con.execute(
            "SELECT country, category, COUNT(*) FROM deduped GROUP BY 1, 2"
        ).fetchall()
    }
    written_files: set[str] = set()
    all_plans = []
    for country, category in partitions:
        written_files.add(partition_path(country, category, "index.parquet"))
        written_files.add(partition_path(country, category, "descriptions.parquet"))
        all_plans.append((country, category))

    # Only write partitions whose rows changed, or that do not exist yet.
    plans = [
        (country, category)
        for country, category in all_plans
        if (str(country or ""), str(category or "")) in affected_partitions
        or orig_counts.get((str(country or ""), str(category or ""))) != new_counts.get((str(country or ""), str(category or "")))
    ]
    unchanged_partitions = len(all_plans) - len(plans)
    skipped_level_cols = None
    deduped_cols = [d[0] for d in con.execute("SELECT * FROM deduped LIMIT 0").description]
    description_only_cols = {
        "description_text",
        "sections_json",
        "requirements_detail_json",
        "description_hash",
    }
    index_cols = [c for c in deduped_cols if c not in description_only_cols]
    index_cols_sql = ", ".join('"' + c.replace('"', '""') + '"' for c in index_cols)
    description_cols = ["job_id"] + [
        c
        for c in (
            "description_text",
            "sections_json",
            "requirements_detail_json",
            "is_truncated",
            "description_hash",
        )
        if c in deduped_cols
    ]
    description_cols_sql = ", ".join('"' + c.replace('"', '""') + '"' for c in description_cols)

    # Never delete edge shards or non-partition files; only explicit partition files.
    removals = eligible_removals(files, written_files)
    print(
        f"Partitions to write: {len(plans)} (unchanged: {unchanged_partitions}); "
        f"existing partition files eligible for removal: {len(removals)}"
    )
    if removals:
        for rel in removals[:20]:
            print(f"  [eligible-removal] {rel}")
        if len(removals) > 20:
            print(f"  ... and {len(removals) - 20} more")

    if args.dry_run:
        print("Dry run: not writing or uploading.")
        _write_audit(
            args,
            {
                "dry_run": True,
                "cleaned_rows": total,
                "partitions_to_write": len(plans),
                "partitions_unchanged": unchanged_partitions,
                "pruned_expired": pruned_expired,
                "index_columns": index_cols,
                "description_columns": description_cols,
                "eligible_removals": len(removals),
                "removed_paths": removals,
            },
        )
        return 0

    if len(removals) >= args.large_delete_threshold and args.confirm_large_delete != "DELETE-LARGE":
        print(
            f"[cleanup] BLOCKED: {len(removals)} files affected (>= threshold "
            f"{args.large_delete_threshold}); provide --confirm-large-delete DELETE-LARGE",
            file=sys.stderr,
        )
        _write_audit(
            args,
            {
                "blocked": True,
                "reason": "large deletion requires separate confirmation",
                "eligible_removals": len(removals),
                "removed_paths": removals,
            },
        )
        return 2

    # Backup existing partition files before deletion.
    backup_root = Path(args.backup_dir) / datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    backed_up = []
    if removals:
        from huggingface_hub import hf_hub_download
        for rel in removals:
            try:
                local = hf_hub_download(repo_id=args.repo, filename=rel, repo_type="dataset", token=token)
                dest = backup_root / rel
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(Path(local).read_bytes())
                backed_up.append(rel)
            except Exception as exc:
                print(f"[cleanup] BLOCKED: backup failed for {rel}: {exc}", file=sys.stderr)
                _write_audit(args, {"blocked": True, "reason": "backup failed", "failed_path": rel})
                return 2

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

    if not plans and not removals:
        print("No partition changes and no removals; skipping upload.")
        _write_audit(
            args,
            {
                "dry_run": False,
                "cleaned_rows": total,
                "partitions_written": 0,
                "partitions_unchanged": unchanged_partitions,
                "pruned_expired": pruned_expired,
                "eligible_removals": 0,
                "removed_paths": [],
                "note": "no changes; upload skipped",
            },
        )
        return 0

    for country, category in plans:
        folder = out_root / str(country) / str(category)
        folder.mkdir(parents=True, exist_ok=True)
        con.execute(
            f"COPY (SELECT {index_cols_sql} FROM deduped WHERE country = ? AND category = ?) TO ? (FORMAT PARQUET, COMPRESSION ZSTD)",
            [country, category, str(folder / "index.parquet")],
        )
        con.execute(
            f"""
            COPY (
                SELECT {description_cols_sql} FROM deduped
                WHERE country = ? AND category = ?
            ) TO ? (FORMAT PARQUET, COMPRESSION ZSTD)
            """,
            [country, category, str(folder / "descriptions.parquet")],
        )

    api.create_repo(args.repo, repo_type="dataset", private=False, exist_ok=True)
    api.upload_folder(
        folder_path=str(out_root),
        repo_id=args.repo,
        repo_type="dataset",
        commit_message=f"Cleanup: remap GL, reclassify, dedup (wrote {len(plans)} partitions, removed {len(removals)} files)",
        delete_patterns=removals if removals else None,
    )
    print(f"Uploaded {len(plans)} changed partitions from {out_root}; removed {len(removals)} files; backups in {backup_root}")
    _write_audit(
        args,
        {
            "dry_run": False,
            "cleaned_rows": total,
            "partitions_written": len(plans),
            "partitions_unchanged": unchanged_partitions,
            "written_paths": [
                partition_path(c, cat, f)
                for c, cat in plans
                for f in ("index.parquet", "descriptions.parquet")
            ],
            "pruned_expired": pruned_expired,
            "index_columns": index_cols,
            "description_columns": description_cols,
            "eligible_removals": len(removals),
            "removed_paths": removals,
            "backup_dir": str(backup_root),
            "backed_up_files": len(backed_up),
            "backed_up_paths": backed_up,
        },
    )
    return 0


def _write_audit(args, payload: dict) -> None:
    record = {
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "repo": getattr(args, "repo", EXPECTED_REPO_ID),
        "dry_run": bool(getattr(args, "dry_run", True)),
        **payload,
    }
    try:
        Path(args.audit_log).write_text(json.dumps(record, indent=2), encoding="utf-8")
    except Exception as exc:
        print(f"[cleanup] warning: cannot write audit log: {exc}", file=sys.stderr)


if __name__ == "__main__":
    raise SystemExit(main())
