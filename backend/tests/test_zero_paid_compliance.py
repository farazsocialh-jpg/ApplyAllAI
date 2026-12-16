"""Zero-paid-API commercial compliance checks for job discovery.

Paid third-party job APIs (JSearch/RapidAPI, SerpAPI, Jooble, Adzuna, Reed) are
disabled. Free zero-key feeds, direct ATS boards, public portals and the
Hugging Face catalog remain available, and direct employer links win dedup.
"""
from __future__ import annotations

import asyncio
import importlib.util
from datetime import datetime, timezone
from pathlib import Path

from backend.app.services.engines import pro_api_engine
from backend.app.services.job_index import (
    InMemoryJobIndex,
    NormalizedJob,
    dedupe_jobs,
)

ROOT = Path(__file__).resolve().parents[2]


def _load_fetch_sources():
    path = ROOT / "scripts" / "fetch_sources.py"
    spec = importlib.util.spec_from_file_location("applyallai_fetch_sources", path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def test_paid_job_api_gate_is_permanently_closed(monkeypatch):
    for key in ("JSEARCH_API_KEY", "SERPAPI_KEY"):
        monkeypatch.setenv(key, "legacy-paid-key")
    assert pro_api_engine.PAID_JOB_APIS_ENABLED is False
    assert pro_api_engine.configured_provider() is None

    class _Budget:
        def circuit_status(self):
            return {"metered_actions_allowed": True}

    called: list[str] = []

    def get_json(url, headers):
        called.append(url)
        raise AssertionError("paid network call must never happen")

    assert pro_api_engine.pro_allowed("pro", _Budget()) is False
    jobs, source = pro_api_engine.search_pro(
        "data analyst",
        tier="pro",
        budget=_Budget(),
        get_json=get_json,
    )
    assert jobs == [] and source == ""
    assert called == []


def test_fetch_sources_disables_paid_aggregators(monkeypatch):
    source = _load_fetch_sources()
    for name in ("jooble", "adzuna", "reed"):
        assert name not in source.NATIONAL_SOURCES
    for region_names in source.REGION_NATIONAL_SOURCES.values():
        assert not {"jooble", "adzuna", "reed"} & set(region_names)

    monkeypatch.setenv("JOOBLE_API_KEY", "legacy")
    monkeypatch.setenv("ADZUNA_APP_ID", "legacy")
    monkeypatch.setenv("ADZUNA_APP_KEY", "legacy")
    monkeypatch.setenv("REED_API_KEY", "legacy")
    assert asyncio.run(source.fetch_jooble()) == []
    assert asyncio.run(source.fetch_adzuna()) == []
    assert asyncio.run(source.fetch_reed()) == []


def test_sync_jobs_workflow_has_no_paid_api_secrets():
    workflow = (ROOT / ".github" / "workflows" / "03-sync-jobs.yml").read_text(encoding="utf-8")
    for secret in ("JOOBLE_API_KEY", "ADZUNA_APP_ID", "ADZUNA_APP_KEY", "REED_API_KEY"):
        assert secret not in workflow
    # Free public-source keys only remain for official free APIs.
    assert "USAJOBS_API_KEY" in workflow


def test_direct_employer_application_url_wins_over_aggregator_mirror():
    mirror = NormalizedJob(
        source="public_remotive",
        title="Data Analyst",
        company="Acme GmbH",
        location_text="Berlin, DE",
        country="DE",
        work_mode="hybrid",
        employment_type="full-time",
        job_url="https://boards.example.com/aggregator/redirect/123?utm_source=feed",
        posted_at=datetime(2026, 12, 1, tzinfo=timezone.utc),
    )
    direct = NormalizedJob(
        source="ats_greenhouse",
        title="Data Analyst",
        company="Acme GmbH",
        location_text="Berlin, DE",
        country="DE",
        work_mode="hybrid",
        employment_type="full-time",
        job_url="https://boards.greenhouse.io/acmebh/jobs/123",
        posted_at=datetime(2026, 12, 1, tzinfo=timezone.utc),
    )
    deduped = dedupe_jobs([mirror, direct])
    assert len(deduped) == 1
    assert deduped[0].source == "ats_greenhouse"
    assert deduped[0].job_url == "https://boards.greenhouse.io/acmebh/jobs/123"

    index = InMemoryJobIndex()
    index.upsert([mirror])
    index.upsert([direct])
    stored = index.query(limit=10)[0]
    assert stored.job_url == "https://boards.greenhouse.io/acmebh/jobs/123"


def test_commercial_compliance_document_lists_all_providers():
    doc = (ROOT / "docs" / "ZERO_PAID_COMPLIANCE.md").read_text(encoding="utf-8")
    for name in (
        "JSearch",
        "SerpAPI",
        "Jooble",
        "Adzuna",
        "Reed",
        "Greenhouse",
        "Lever",
        "Remotive",
        "Arbeitnow",
        "Hugging Face",
    ):
        assert name in doc, f"missing provider row: {name}"
