import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))


def test_country_registry_coverage():
    data = json.loads((ROOT / "data" / "country_registry.json").read_text(encoding="utf-8"))
    assert data["count"] == len(data["countries"])
    assert data["count"] >= 240
    regions = {c["region"] for c in data["countries"]}
    assert len(regions) == 22
    assert all(c["coverage_status"] == "NOT_DISCOVERED" for c in data["countries"])


def test_source_registry_present():
    data = json.loads((ROOT / "data" / "source_registry.json").read_text(encoding="utf-8"))
    assert data["count"] == len(data["sources"])
    assert data["count"] >= 30


def test_career_families_count():
    data = json.loads((ROOT / "data" / "career_families.json").read_text(encoding="utf-8"))
    assert data["count"] == 30
    assert len(data["families"]) == 30


def test_language_dictionaries_count():
    data = json.loads((ROOT / "data" / "language_dictionaries.json").read_text(encoding="utf-8"))
    assert data["count"] >= 20
    assert len(data["languages"]) >= 20


def test_verified_boards_separate():
    data = json.loads((ROOT / "data" / "verified_boards.json").read_text(encoding="utf-8"))
    assert "boards" in data
    assert data["count"] == len(data["boards"])


def test_canonical_schema_hashes():
    import canonical_schema
    j = canonical_schema.CanonicalJob(
        job_id="", source_id="s", source_job_id="1", company_name="Acme",
        company_website=None, job_title_original="Engineer", job_title_normalized="engineer",
        job_description="desc", job_language="en", industry=None, career_family=None,
    )
    j.finalize_hashes()
    assert j.content_hash
    assert j.job_id


def test_deduplication_basic():
    import canonical_schema
    import deduplicate_jobs
    j = canonical_schema.CanonicalJob(
        job_id="", source_id="s", source_job_id="1", company_name="Acme",
        company_website=None, job_title_original="Engineer", job_title_normalized="engineer",
        job_description="desc", job_language="en", industry=None, career_family=None,
        application_url="https://example.com/j/1",
    )
    j.finalize_hashes()
    d = j.to_dict()
    unique, occ = deduplicate_jobs.deduplicate_canonical_jobs([d])
    assert len(unique) == 1
    assert len(occ) == 0


def test_taxonomy_validation():
    sys.path.insert(0, str(ROOT / "scripts"))
    import taxonomy_and_i18n
    ok, errs = taxonomy_and_i18n.validate()
    assert ok, errs
