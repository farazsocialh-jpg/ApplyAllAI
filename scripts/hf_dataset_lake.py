from __future__ import annotations

from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
from typing import Any


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def write_manifest_atomic(
    dataset_dir: Path,
    dataset_version: str,
    schema_version: str,
    min_android_schema_version: int,
    active_jobs: list[dict[str, Any]],
    expired_count: int,
    last_successful_sources: dict[str, str],
) -> Path:
    dataset_dir.mkdir(parents=True, exist_ok=True)
    shards_dir = dataset_dir / "shards"
    shards_dir.mkdir(parents=True, exist_ok=True)

    by_country: dict[str, int] = {}
    by_region: dict[str, int] = {}
    by_industry: dict[str, int] = {}
    by_source: dict[str, int] = {}
    by_language: dict[str, int] = {}
    by_country_records: dict[str, list[dict[str, Any]]] = {}

    for job in active_jobs:
        cc = (job.get("country_code") or "UNSPECIFIED").upper()
        reg = job.get("region") or "UNSPECIFIED"
        ind = job.get("industry") or "UNSPECIFIED"
        src = job.get("source_id") or "UNSPECIFIED"
        lang = job.get("job_language") or "und"

        by_country[cc] = by_country.get(cc, 0) + 1
        by_region[reg] = by_region.get(reg, 0) + 1
        by_industry[ind] = by_industry.get(ind, 0) + 1
        by_source[src] = by_source.get(src, 0) + 1
        by_language[lang] = by_language.get(lang, 0) + 1
        by_country_records.setdefault(cc, []).append(job)

    shard_entries: list[dict[str, Any]] = []
    for cc, rows in sorted(by_country_records.items()):
        shard_path = shards_dir / f"country_{cc}.jsonl"
        tmp_shard = shards_dir / f".country_{cc}.jsonl.tmp"
        with tmp_shard.open("w", encoding="utf-8") as out:
            for row in rows:
                out.write(json.dumps(row, ensure_ascii=False) + "\n")
        tmp_shard.replace(shard_path)
        shard_entries.append(
            {
                "shard_id": f"country_{cc}",
                "country_code": cc,
                "record_count": len(rows),
                "relative_path": f"shards/{shard_path.name}",
                "sha256": sha256_file(shard_path),
                "size_bytes": shard_path.stat().st_size,
            }
        )

    manifest = {
        "dataset_version": dataset_version,
        "schema_version": schema_version,
        "min_android_schema_version": min_android_schema_version,
        "built_at": datetime.now(timezone.utc).isoformat(),
        "total_active_jobs": len(active_jobs),
        "total_expired_jobs": expired_count,
        "country_counts": by_country,
        "region_counts": by_region,
        "industry_counts": by_industry,
        "source_counts": by_source,
        "language_counts": by_language,
        "last_successful_source_updates": last_successful_sources,
        "shards": shard_entries,
    }

    manifest_path = dataset_dir / "manifest.json"
    tmp_manifest = dataset_dir / ".manifest.json.tmp"
    with tmp_manifest.open("w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    tmp_manifest.replace(manifest_path)
    return manifest_path
