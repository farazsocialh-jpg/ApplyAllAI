from __future__ import annotations

from backend.app.services.dataset import (
    build_dataset_metadata,
    split_expired,
    validate_dataset,
    validate_job_record,
    validate_no_test_fixtures,
)


def test_validate_job_record_ok():
    rec = {"source": "ats_greenhouse", "title": "Engineer", "company": "Acme", "job_url": "https://example.org/job/1"}
    assert validate_job_record(rec) == []


def test_validate_job_record_missing():
    errs = validate_job_record({"title": "x"})
    assert any("source" in e for e in errs)


def test_validate_dataset_clean():
    recs = [
        {"source": "a", "title": "t", "company": "c", "job_url": "https://x.org/1", "fingerprint": "fp1"},
        {"source": "b", "title": "t2", "company": "c2", "job_url": "https://x.org/2", "fingerprint": "fp2"},
    ]
    s = validate_dataset(recs)
    assert s["ok"] is True
    assert s["duplicate_count"] == 0


def test_validate_dataset_duplicates():
    recs = [
        {"source": "a", "title": "t", "company": "c", "job_url": "https://x.org/1", "fingerprint": "fp"},
        {"source": "b", "title": "t2", "company": "c2", "job_url": "https://x.org/2", "fingerprint": "fp"},
    ]
    s = validate_dataset(recs)
    assert s["duplicate_count"] == 1
    assert s["ok"] is False


def test_split_expired():
    now = __import__("datetime").datetime(2026, 1, 1, tzinfo=__import__("datetime").timezone.utc)
    recs = [
        {"expires_at": "2025-12-01T00:00:00+00:00"},
        {"expires_at": "2026-02-01T00:00:00+00:00"},
    ]
    active, expired = split_expired(recs, now=now)
    assert len(active) == 1
    assert len(expired) == 1


def test_no_test_fixtures_flags():
    recs = [{"title": "test fixture", "company": "example", "job_url": "http://localhost/x"}]
    probs = validate_no_test_fixtures(recs)
    assert len(probs) >= 1


def test_metadata_has_checksum():
    m = build_dataset_metadata(record_count=5, sources={"a": 5})
    assert "checksum" in m
    assert m["record_count"] == 5
