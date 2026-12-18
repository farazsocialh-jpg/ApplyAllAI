"""Scalable, zero-cost job ingestion for the shared catalog.

Runs the same connectors the API uses, but with pagination and a single
batch upsert, so Neon Postgres can be stocked with thousands of fresh global
jobs every six hours from GitHub Actions instead of waking (and OOMing) the
512 MB SnapDeploy container.

Sources (all free, no API key):
  * Remotive, Arbeitnow (paged), RemoteOK, Himalayas (paged), Jobicy
  * HN "Ask HN: Who is hiring?" (Algolia, paged)
  * configurable public Greenhouse/Lever/Ashby board slugs

Deduplication is by ``(source, external_id)`` and canonical URL; skill, remote
and country tags are cleaned at the edge.
"""

from __future__ import annotations

import json
import logging
import os
import time
from dataclasses import dataclass, field
from typing import Any, Callable, Iterable, Sequence

from .engines import SEED_COMPANIES, sync_ats
from .engines.public_feeds_engine import (
    fetch_arbeitnow,
    fetch_himalayas,
    fetch_hn_whoishiring,
    fetch_jobicy,
    fetch_remoteok,
    fetch_remotive,
    fetch_weworkremotely,
)
from .job_index import (
    NormalizedJob,
    country_code,
    extract_skills,
    get_job_index,
    source_priority,
)

logger = logging.getLogger(__name__)

DEFAULT_PAGES = 3
DEFAULT_PER_FEED = 100
ATS_PROVIDERS = ("greenhouse", "lever", "ashby")


@dataclass
class IngestStats:
    fetched: int = 0
    deduped: int = 0
    added: int = 0
    elapsed_s: float = 0.0
    sources: dict[str, int] = field(default_factory=dict)
    failures: list[str] = field(default_factory=list)

    def as_dict(self) -> dict[str, Any]:
        return {
            "fetched": self.fetched,
            "deduped": self.deduped,
            "added": self.added,
            "upserted": self.added,
            "elapsed_s": self.elapsed_s,
            "sources": dict(sorted(self.sources.items())),
            "failures": self.failures,
        }


def parse_ats_boards(value: str | None = None) -> list[tuple[str, str]]:
    """Parse ``PUBLIC_ATS_BOARDS`` as ``greenhouse:stripe,lever:plaid`` or JSON."""
    raw = (value if value is not None else os.environ.get("PUBLIC_ATS_BOARDS", "")).strip()
    if not raw:
        return [board for board in SEED_COMPANIES if board[0] in ATS_PROVIDERS]
    boards: list[tuple[str, str]] = []
    if raw.startswith("["):
        try:
            parsed = json.loads(raw)
        except ValueError:
            parsed = []
        for item in parsed if isinstance(parsed, list) else []:
            if isinstance(item, (list, tuple)) and len(item) == 2:
                boards.append((str(item[0]).strip().lower(), str(item[1]).strip()))
            elif isinstance(item, str) and ":" in item:
                provider, slug = item.split(":", 1)
                boards.append((provider.strip().lower(), slug.strip()))
    else:
        for token in raw.replace("\n", ",").split(","):
            if ":" in token:
                provider, slug = token.split(":", 1)
                boards.append((provider.strip().lower(), slug.strip()))
    return [
        (provider, slug)
        for provider, slug in boards
        if provider in ATS_PROVIDERS and slug
    ]


def enrich(job: NormalizedJob) -> NormalizedJob:
    """Fill missing skill/geo/role tags from the posting's own text."""
    from .job_index import classify_role_family, country_name_for, split_location

    if not job.country:
        job.country = country_code(job.location_text, job.raw.get("country"))
    if not job.skills:
        tags = job.raw.get("tags") or job.raw.get("skills")
        job.skills = extract_skills(tags, job.title, job.description)
    city, country_name = split_location(job.location_text, job.country)
    job.city_name = job.city_name or city
    job.country_name = job.country_name or country_name or country_name_for(job.country)
    job.role_family = job.role_family or classify_role_family(job.title, job.description)
    if job.closing_at is None:
        job.closing_at = job.expires_at
    return job


def dedupe_ingested(jobs: Iterable[NormalizedJob]) -> list[NormalizedJob]:
    """Collapse duplicates by (source, external id), canonical URL and fingerprint."""
    chosen: list[NormalizedJob] = []
    by_external: dict[str, int] = {}
    by_url: dict[str, int] = {}
    by_fingerprint: dict[str, int] = {}

    for job in jobs:
        enrich(job)
        external = f"{job.source}|{job.source_job_id}" if job.source_job_id else ""
        candidates = [index for index in (
            by_external.get(external) if external else None,
            by_url.get(job.canonical_url),
            by_fingerprint.get(job.fingerprint),
        ) if index is not None]
        if not candidates:
            index = len(chosen)
            chosen.append(job)
            if external:
                by_external[external] = index
            by_url[job.canonical_url] = index
            by_fingerprint[job.fingerprint] = index
            continue
        index = candidates[0]
        existing = chosen[index]
        if source_priority(job.source) > source_priority(existing.source):
            chosen[index] = job
            existing = job
            by_url[job.canonical_url] = index
            by_fingerprint[job.fingerprint] = index
            if external:
                by_external[external] = index
        elif not existing.description and job.description:
            existing.description = job.description
        if not existing.skills and job.skills:
            existing.skills = job.skills
    return chosen


def _add(
    jobs: list[NormalizedJob],
    stats: IngestStats,
    label: str,
    connector: Callable[[], Sequence[NormalizedJob]],
) -> None:
    try:
        found = list(connector())
    except Exception as exc:  # noqa: BLE001 - one feed down must not stop the run
        stats.failures.append(label)
        logger.debug("ingest_source_failed source=%s error=%s", label, type(exc).__name__)
        return
    jobs.extend(found)
    if found:
        stats.sources[label] = stats.sources.get(label, 0) + len(found)


def ingest_all(
    *,
    query: str = "",
    pages: int = DEFAULT_PAGES,
    per_feed: int = DEFAULT_PER_FEED,
    include_feeds: bool = True,
    include_hn: bool = True,
    include_ats: bool = True,
    ats_boards: Iterable[tuple[str, str]] | None = None,
    ats_max_boards: int = 120,
    get_json: Any | None = None,
    ats_engine: Callable[..., tuple[list[NormalizedJob], list[str]]] = sync_ats,
    index: Any | None = None,
) -> IngestStats:
    """Fetch every source, apply pagination, dedupe and upsert in one batch."""
    started = time.monotonic()
    stats = IngestStats()
    jobs: list[NormalizedJob] = []
    pages = max(1, int(pages))
    per_feed = max(1, min(int(per_feed), 100))

    if include_feeds:
        for page in range(1, pages + 1):
            _add(
                jobs,
                stats,
                f"public_arbeitnow:p{page}",
                lambda page=page: fetch_arbeitnow(get_json=get_json, limit=per_feed, page=page),
            )
        _add(
            jobs,
            stats,
            "public_remotive",
            lambda: fetch_remotive(query, get_json=get_json, limit=per_feed),
        )
        for offset in range(0, pages * per_feed, per_feed):
            _add(
                jobs,
                stats,
                f"public_himalayas:o{offset}",
                lambda offset=offset: fetch_himalayas(
                    query, get_json=get_json, limit=per_feed, offset=offset
                ),
            )
        _add(jobs, stats, "public_remoteok", lambda: fetch_remoteok(get_json=get_json, limit=per_feed))
        _add(jobs, stats, "public_jobicy", lambda: fetch_jobicy(get_json=get_json, limit=per_feed))
        _add(jobs, stats, "public_weworkremotely", lambda: fetch_weworkremotely(limit=per_feed))

    if include_hn:
        _add(
            jobs,
            stats,
            "public_hn_whoishiring",
            lambda: fetch_hn_whoishiring(get_json=get_json, limit=per_feed, pages=pages),
        )

    if include_ats:
        boards = list(ats_boards if ats_boards is not None else parse_ats_boards())
        boards = boards[: max(1, int(ats_max_boards))]
        if boards:
            try:
                ats_jobs, failures = ats_engine(boards, get_json=get_json)
            except TypeError:
                ats_jobs, failures = ats_engine(boards)
            except Exception as exc:  # noqa: BLE001
                stats.failures.append("ats")
                logger.debug("ingest_ats_failed error=%s", type(exc).__name__)
                ats_jobs, failures = [], []
            jobs.extend(ats_jobs)
            if ats_jobs:
                stats.sources["ats"] = len(ats_jobs)
            stats.failures.extend(failures[:20])

    stats.fetched = len(jobs)
    deduped = dedupe_ingested(jobs)
    stats.deduped = len(deduped)
    if deduped:
        target = index if index is not None else get_job_index()
        try:
            stats.added = int(target.upsert(deduped))
        except Exception as exc:  # noqa: BLE001 - report storage failure, never crash the job
            logger.error("ingest_upsert_failed error=%s", type(exc).__name__)
            stats.failures.append("upsert")
    # Invalidate shared search caches after a catalog refresh.
    try:
        from .engines.common import get_search_cache

        get_search_cache().clear()
    except Exception:  # noqa: BLE001 - cache invalidation is best-effort
        pass
    stats.elapsed_s = round(time.monotonic() - started, 3)
    return stats
