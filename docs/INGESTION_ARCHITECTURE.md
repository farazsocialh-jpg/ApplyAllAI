# Ingestion Architecture

## Pipeline

1. `scripts/fetch_sources.py` fetches from configured sources.
2. Records are normalized with provenance fields.
3. `scripts/sync_hf_jobs.py` reads JSONL files and writes partitioned parquet to Hugging Face.
4. `scripts/cleanup_hf_jobs.py` cleans the dataset with safety guards. It keeps all index columns, remaps `GL` rows, reclassifies `general` rows, dedupes by `job_id` and `content_hash`, writes only changed partitions, and can prune expired jobs with `--prune-expired-days`. Dry-run is the default.

## Filtering

- `--country` applies upstream SQL/API filters where supported and downstream country filtering in all cases.
- `--career-family` maps to search terms and title patterns from `data/career_family_taxonomy.json`.
- `--source` limits the fetch to one source.

## Sharding

Stapply uses deterministic SQL sharding:

```sql
WITH _filtered AS (...),
_numbered AS (
  SELECT *, ROW_NUMBER() OVER (ORDER BY global_id, apply_url, url, title, company) AS _rn
  FROM _filtered
)
SELECT ... FROM _numbered WHERE _rn % ? = ?
```

This avoids the original `Binder Error`.

## Verified boards

`load_slugs()` reads `data/verified_boards.json`. A board is used only when verification is `VALID_POPULATED` and the verification file is fresh (max age 14 days). `VALID_EMPTY` yields zero boards. Missing, invalid, or stale data fails closed unless `APPLYALLAI_ALLOW_DISCOVERED_FALLBACK=1`.

## Provenance columns

`source_id`, `source_name`, `source_url`, `source_job_id`, `first_seen_at`, `last_seen_at`, `ingested_at`, `country_code`, `career_family`, `content_hash`, `deduplication_key`.