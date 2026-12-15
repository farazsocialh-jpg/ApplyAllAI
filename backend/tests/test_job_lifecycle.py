from __future__ import annotations

from datetime import datetime, timezone

from backend.app.services.job_lifecycle import JobStatus, classify_transition, mark_removed


def test_new_job():
    assert classify_transition(previous=None, current={"title": "x"}) == JobStatus.NEW


def test_updated_description():
    prev = {"title": "x", "description": "old", "posted_at": "2026-01-01T00:00:00+00:00"}
    cur = {"title": "x", "description": "new", "posted_at": "2026-01-01T00:00:00+00:00"}
    assert classify_transition(previous=prev, current=cur) == JobStatus.UPDATED


def test_expired():
    now = datetime(2026, 6, 1, tzinfo=timezone.utc)
    prev = {"title": "x", "description": "d", "posted_at": "2026-01-01T00:00:00+00:00"}
    cur = {"title": "x", "description": "d", "expires_at": "2026-05-01T00:00:00+00:00", "posted_at": "2026-01-01T00:00:00+00:00"}
    assert classify_transition(previous=prev, current=cur, now=now) == JobStatus.EXPIRED


def test_reposted():
    prev = {"title": "x", "description": "d", "posted_at": "2026-01-01T00:00:00+00:00", "fingerprint": "fp"}
    cur = {"title": "x", "description": "d", "posted_at": "2026-03-01T00:00:00+00:00", "fingerprint": "fp"}
    assert classify_transition(previous=prev, current=cur) == JobStatus.REPOSTED


def test_mark_removed():
    assert mark_removed({"a", "b"}, {"a"}) == {"b"}
