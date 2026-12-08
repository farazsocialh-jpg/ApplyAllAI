"""Paginated zero-cost ingestion, tagging and deduplication."""

from __future__ import annotations

from backend.app.services import ingestion
from backend.app.services.engines.public_feeds_engine import (
    fetch_hn_whoishiring,
    fetch_remoteok,
)
from backend.app.services.ingestion import dedupe_ingested, ingest_all, parse_ats_boards
from backend.app.services.job_index import InMemoryJobIndex, NormalizedJob


def _job(*, source: str, external_id: str, url: str, location: str = "Berlin, Germany", description: str = "Python and Kubernetes", posted_at: str | None = None) -> NormalizedJob:
    from datetime import datetime, timezone
    parsed = None
    if posted_at:
        parsed = datetime.fromisoformat(posted_at.replace("Z", "+00:00"))
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
    return NormalizedJob(
        source=source,
        source_job_id=external_id,
        title="Backend Engineer",
        company="Acme",
        location_text=location,
        description=description,
        job_url=url,
        posted_at=parsed,
    )


def test_parse_ats_boards() -> None:
    boards = parse_ats_boards("greenhouse:stripe,lever:plaid,ashby:linear,bogus:nope")
    assert boards == [("greenhouse", "stripe"), ("lever", "plaid"), ("ashby", "linear")]
    assert parse_ats_boards('[["greenhouse", "figma"]]') == [("greenhouse", "figma")]


def test_dedupe_by_source_external_id_and_canonical_url_with_tags() -> None:
    direct = _job(
        source="public_remotive",
        external_id="42",
        url="https://acme.test/jobs/42?utm_source=feed",
    )
    mirror = _job(
        source="jobspy_linkedin",
        external_id="999",
        url="https://acme.test/jobs/42/",
    )
    same_external = _job(
        source="public_remotive",
        external_id="42",
        url="https://mirror.test/acme/42",
    )
    deduped = dedupe_ingested([direct, mirror, same_external])
    assert len(deduped) == 1
    winner = deduped[0]
    assert winner.source == "public_remotive"
    assert "python" in winner.skills
    assert "kubernetes" in winner.skills
    assert winner.country == "DE"


def test_ingest_all_paginates_and_upserts(monkeypatch) -> None:
    calls: dict[str, list[int]] = {"arbeitnow": [], "himalayas": []}

    def arbeitnow(**kwargs):
        calls["arbeitnow"].append(int(kwargs.get("page", 1)))
        return [_job(source="public_arbeitnow", external_id=f"a{kwargs['page']}", url=f"https://acme.test/a{kwargs['page']}", posted_at=f"2026-12-0{kwargs['page']}T00:00:00Z")]

    def himalayas(*_args, **kwargs):
        calls["himalayas"].append(int(kwargs.get("offset", 0)))
        return [_job(source="public_himalayas", external_id=f"h{kwargs['offset']}", url=f"https://acme.test/h{kwargs['offset']}", posted_at=f"2026-12-0{kwargs['offset']//10 + 4}T00:00:00Z")]

    monkeypatch.setattr(ingestion, "fetch_arbeitnow", arbeitnow)
    monkeypatch.setattr(ingestion, "fetch_himalayas", himalayas)
    monkeypatch.setattr(ingestion, "fetch_remotive", lambda *_a, **_k: [])
    monkeypatch.setattr(ingestion, "fetch_remoteok", lambda **_k: [])
    monkeypatch.setattr(ingestion, "fetch_jobicy", lambda **_k: [])
    monkeypatch.setattr(ingestion, "fetch_weworkremotely", lambda **_k: [])
    monkeypatch.setattr(ingestion, "fetch_hn_whoishiring", lambda **_k: [])

    index = InMemoryJobIndex()
    stats = ingest_all(index=index, pages=3, per_feed=10, include_ats=False)
    assert calls["arbeitnow"] == [1, 2, 3]
    assert calls["himalayas"] == [0, 10, 20]
    assert stats.fetched == 6
    assert stats.added == 6
    assert index.count() == 6


def test_remoteok_skips_legal_notice_and_normalizes() -> None:
    payload = [
        {"legal": "API terms"},
        {
            "id": "r1",
            "position": "Senior Platform Engineer",
            "company": "Acme",
            "location": "Worldwide",
            "description": "<p>We use <b>Python</b> &amp; Kubernetes.</p><ul><li>Remote</li></ul>",
            "date": "2026-12-01T00:00:00Z",
            "url": "https://remoteok.com/remote-jobs/r1",
            "tags": ["python", "aws"],
            "salary_min": 120000,
            "salary_max": 160000,
        },
    ]
    jobs = fetch_remoteok(get_json=lambda _url: payload)
    assert len(jobs) == 1
    job = jobs[0]
    assert job.source == "public_remoteok"
    assert job.work_mode == "remote"
    assert "python" in job.skills and "aws" in job.skills
    assert "• Remote" in (job.description or "")
    assert job.salary_min is not None


def test_hn_whoishiring_parses_comment_headers() -> None:
    def fake(url: str):
        if "tags=story" in url:
            return {"hits": [{"objectID": "777", "title": "Ask HN: Who is hiring? (December 2026)"}]}
        return {
            "hits": [
                {
                    "objectID": "888",
                    "comment_text": "<p>Acme | Backend Engineer | Remote (EU)</p><p>Python, Postgres.</p>",
                    "created_at": "2026-12-02T10:00:00Z",
                }
            ]
        }

    jobs = fetch_hn_whoishiring(get_json=fake, limit=10, pages=1)
    assert len(jobs) == 1
    job = jobs[0]
    assert job.source == "public_hn_whoishiring"
    assert job.company == "Acme"
    assert job.title == "Backend Engineer"
    assert job.job_url == "https://news.ycombinator.com/item?id=888"
    assert job.country == "EU" or job.country is None
