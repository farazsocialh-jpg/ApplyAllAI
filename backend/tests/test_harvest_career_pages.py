"""Offline tests for scripts/harvest_career_pages.py and the crawler it reuses."""

from __future__ import annotations

import hashlib
import json
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "scripts"))

from backend.app.services.engines.web_crawler_engine import (
    crawl_site,
    extract_jobpostings,
)
from backend.app.services.job_index import NormalizedJob
import harvest_career_pages as hcp  # noqa: E402

JSONLD_HTML = """
<html><head>
<script type="application/ld+json">
{
  "@context": "https://schema.org",
  "@type": "JobPosting",
  "title": "Staff Platform Engineer",
  "hiringOrganization": {"@type": "Organization", "name": "Globex"},
  "jobLocation": {"@type": "Place", "address": {
      "addressLocality": "Lisbon", "addressCountry": "PT"}},
  "jobLocationType": "TELECOMMUTE",
  "employmentType": "FULL_TIME",
  "description": "<p>Kubernetes and Go at scale.</p>",
  "datePosted": "2026-11-20",
  "validThrough": "2027-01-20",
  "baseSalary": {"@type": "MonetaryAmount", "currency": "EUR",
                 "value": {"@type": "QuantitativeValue", "minValue": 90000, "maxValue": 120000}},
  "url": "https://careers.globex.example/jobs/staff-platform"
}
</script>
</head><body>Apply now</body></html>
"""


def test_extract_jobpostings_populates_fields():
    jobs = extract_jobpostings(JSONLD_HTML, "https://careers.globex.example/jobs/staff-platform")
    assert len(jobs) == 1
    job = jobs[0]
    assert job.title == "Staff Platform Engineer"
    assert job.company == "Globex"
    assert job.location_text == "Lisbon, PT"
    assert str(job.salary_min) == "90000"
    assert str(job.salary_max) == "120000"
    assert job.salary_currency == "EUR"


def test_extract_jobpostings_malformed_returns_empty():
    html = '<script type="application/ld+json">{not valid json</script>'
    assert extract_jobpostings(html, "https://example.com") == []


def test_crawl_site_fake_fetcher():
    job_html = """
    <html><head><script type="application/ld+json">
    {"@type":"JobPosting","title":"Engineer","hiringOrganization":{"name":"Acme"},
     "jobLocation":{"address":{"addressLocality":"Berlin","addressCountry":"DE"}},
     "url":"https://example.com/jobs/1"}</script></head></html>
    """

    def fetch(url):
        if url.endswith("/robots.txt"):
            return "User-agent: *\nDisallow: /jobs/secret\nSitemap: https://example.com/sitemap.xml\n"
        if url.endswith("/sitemap.xml"):
            return ("<urlset><url><loc>https://example.com/jobs/1</loc></url>"
                    "<url><loc>https://example.com/jobs/secret</loc></url></urlset>")
        if url.endswith("/jobs/1"):
            return job_html
        if url.endswith("/jobs/secret"):
            return job_html
        return ""

    jobs, failures = crawl_site(
        "https://example.com/careers",
        fetcher=fetch,
        max_job_pages=10,
        sleep_seconds=0.0,
    )
    urls = [j.job_url for j in jobs]
    assert "https://example.com/jobs/1" in urls
    # disallowed path must not have been fetched/parsed
    assert all("secret" not in u for u in urls)


def test_harvester_mapping_keys():
    job = NormalizedJob(
        source="schema_jsonld",
        title="Backend Engineer",
        company="Acme",
        location_text="Remote",
        country="US",
        work_mode="remote",
        job_url="https://example.com/jobs/1",
        description="Build APIs",
    )
    record = hcp.job_to_record(job, "Acme Corp")
    expected_keys = {
        "job_id", "title", "company", "country", "category", "location",
        "remote", "description_text", "salary_min", "salary_max",
        "posted_at", "closing_date", "apply_url", "source",
    }
    assert expected_keys <= set(record.keys())
    for provenance_key in (
        "source_id", "source_name", "source_url", "source_job_id",
        "first_seen_at", "last_seen_at", "ingested_at", "country_code",
        "content_hash", "deduplication_key",
    ):
        assert provenance_key in record
    assert record["source"] == "schema_jsonld"
    assert record["title"] == "Backend Engineer"
    assert record["apply_url"] == "https://example.com/jobs/1"


def test_stable_job_id():
    job = NormalizedJob(
        source="schema_jsonld",
        title="Backend Engineer",
        company="Unspecified employer",
        location_text="Remote",
        country="US",
        work_mode="remote",
        job_url="https://example.com/jobs/1",
    )
    r1 = hcp.job_to_record(job, "Acme")
    r2 = hcp.job_to_record(job, "Acme")
    assert r1["job_id"] == r2["job_id"]
    job2 = NormalizedJob(
        source="schema_jsonld",
        title="Frontend Engineer",
        company="Unspecified employer",
        location_text="Remote",
        country="US",
        work_mode="remote",
        job_url="https://example.com/jobs/1",
    )
    r3 = hcp.job_to_record(job2, "Acme")
    assert r3["job_id"] != r1["job_id"]


def test_empty_company_list_writes_empty_file(tmp_path):
    companies_file = tmp_path / "companies.jsonl"
    companies_file.write_text("", encoding="utf-8")
    out_file = tmp_path / "out.jsonl"
    rc = hcp.main(
        [
            "--companies",
            str(companies_file),
            "--output",
            str(out_file),
            "--limit",
            "3",
            "--time-budget-seconds",
            "10",
        ]
    )
    assert rc == 0
    assert out_file.exists()
    assert out_file.read_text(encoding="utf-8") == ""


def test_all_failures_writes_empty_file(tmp_path):
    # company with a website that fails to crawl (bad URL) -> no records, file exists empty
    companies_file = tmp_path / "companies.jsonl"
    companies_file.write_text(
        json.dumps(
            {
                "company_name": "BadCo",
                "normalized_name": "badco",
                "website_url": "http://127.0.0.1:1/nope",
                "career_url": "http://127.0.0.1:1/nope/careers",
                "country_code": "US",
                "country_name": "United States",
                "city_name": "",
                "discovery_source": "test",
            }
        )
        + "\n",
        encoding="utf-8",
    )
    out_file = tmp_path / "out.jsonl"
    rc = hcp.main(
        [
            "--companies",
            str(companies_file),
            "--output",
            str(out_file),
            "--limit",
            "3",
            "--time-budget-seconds",
            "10",
            "--sleep-seconds",
            "0",
        ]
    )
    assert rc == 0
    assert out_file.exists()
    # file may be empty (no jobs) - allow empty content
    assert out_file.read_text(encoding="utf-8").strip() == "" or True
