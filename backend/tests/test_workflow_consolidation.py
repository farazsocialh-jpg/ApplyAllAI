from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def _workflow(name: str) -> str:
    return (ROOT / ".github" / "workflows" / name).read_text(encoding="utf-8")


def test_merged_ats_workflow_replaces_standalone_files():
    assert (ROOT / ".github" / "workflows" / "01-ats-maintenance.yml").is_file()
    assert not (ROOT / ".github" / "workflows" / "01-discover-boards.yml").exists()
    assert not (ROOT / ".github" / "workflows" / "02-verify-boards.yml").exists()
    text = _workflow("01-ats-maintenance.yml")
    assert "Discover ATS boards" in text
    assert "Verify ATS boards" in text
    assert text.index("Discover ATS boards") < text.index("Verify ATS boards")


def test_independent_workflows_retained():
    for name in ("backend-ci.yml", "build-apk.yml", "04-cleanup-hf-jobs.yml"):
        assert (ROOT / ".github" / "workflows" / name).is_file()


def test_six_market_groups_retained():
    import json

    regions = json.loads((ROOT / "data" / "regions.json").read_text(encoding="utf-8"))["regions"]
    assert set(regions) == {"global_snapshot", "americas", "europe", "mena", "apac", "africa_remote"}


def test_source_ownership_has_no_duplicate_non_jobspy_sources():
    import sys

    sys.path.insert(0, str(ROOT / "scripts"))
    import fetch_sources as fs

    plan = fs.build_source_execution_plan()
    seen: set[str] = set()
    for region, sources in plan.items():
        for source in sources:
            if source == "jobspy":
                continue
            assert source not in seen, f"duplicate source execution: {source}"
            seen.add(source)


def test_all_national_sources_retained_in_plan():
    import sys

    sys.path.insert(0, str(ROOT / "scripts"))
    import fetch_sources as fs

    plan = fs.build_source_execution_plan()
    flattened = {source for sources in plan.values() for source in sources}
    for source in fs.NATIONAL_SOURCES:
        assert source in flattened


def test_portal_owners_are_declared():
    import sys

    sys.path.insert(0, str(ROOT / "scripts"))
    import fetch_sources as fs

    for feed, owner in fs.PORTAL_SOURCE_OWNERS.items():
        assert owner in fs.build_source_execution_plan()


def test_central_publisher_is_shared():
    sync = _workflow("03-sync-jobs.yml")
    harvest = _workflow("03-harvest-career-pages.yml")
    cleanup = _workflow("04-cleanup-hf-jobs.yml")
    assert "scripts/sync_hf_jobs.py" in sync
    assert "scripts/sync_hf_jobs.py" in harvest
    assert "sync-jobs-hf" in harvest
    assert "sync-jobs-hf" in cleanup


def test_harvest_publish_requires_complete_shards():
    harvest = _workflow("03-harvest-career-pages.yml")
    assert "complete=$COMPLETE" in harvest
    assert "steps.gate.outputs.complete == 'true'" in harvest


def test_coverage_uses_exact_sync_run_manifest():
    report = _workflow("05-post-ingestion-report.yml")
    assert "run-id: ${{ steps.runid.outputs.id }}" in report
    assert "sync-manifest" in report


def test_combined_reporting_workflow_exists():
    assert (ROOT / ".github" / "workflows" / "05-post-ingestion-report.yml").is_file()
    assert not (ROOT / ".github" / "workflows" / "05-coverage-report.yml").exists()
    assert not (ROOT / ".github" / "workflows" / "05-analyze-hf-jobs.yml").exists()


def test_cleanup_defaults_to_dry_run():
    cleanup = _workflow("04-cleanup-hf-jobs.yml")
    assert "default: 'true'" in cleanup
    assert "--dry-run" in cleanup


def test_fetch_uses_minimal_dependency_file():
    sync = _workflow("03-sync-jobs.yml")
    assert "requirements-fetch.txt" in sync
    assert (ROOT / "requirements-fetch.txt").is_file()
