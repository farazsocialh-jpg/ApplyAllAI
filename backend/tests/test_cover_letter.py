from __future__ import annotations

from backend.app.services.cover_letter import filter_supported_claims, generate_cover_letter


def test_generates_with_skills():
    text = generate_cover_letter(
        candidate_name="Ada",
        job_title="Backend Engineer",
        company="Acme",
        verified_skills=["Python", "SQL"],
    )
    assert "Acme" in text
    assert "Python" in text
    assert "SQL" in text


def test_no_fabricated_skills():
    text = generate_cover_letter(
        candidate_name="Ada",
        job_title="Backend Engineer",
        company="Acme",
        verified_skills=[],
    )
    assert "Python" not in text


def test_filter_supported_claims():
    claims = ["Built APIs with Python", "Led team of 50"]
    evidence = {"python"}
    out = filter_supported_claims(claims, evidence)
    assert "Built APIs with Python" in out
    assert "Led team of 50" not in out
