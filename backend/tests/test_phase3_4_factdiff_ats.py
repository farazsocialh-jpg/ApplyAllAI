"""Phase 3 Fact-Diff and Phase 4 ATS preflight backend checks."""

from __future__ import annotations

from backend.app.services.ats_parse_check import (
    AtsFinding,
    _content_fidelity_finding,
    _fact_integrity_finding,
    check_docx,
    check_pdf,
)
from backend.app.services.factdiff import (
    ClaimCategory,
    FactDiffV2,
    claim_category,
    semantic_violations,
)


def test_factdiff_has_eighteen_categories():
    assert len(ClaimCategory) == 18
    assert claim_category("Reduced latency by 40%") == ClaimCategory.PERCENTAGE.value
    assert claim_category("Approved a $2M budget") == ClaimCategory.FINANCIAL_VALUE.value
    assert claim_category("Led a team of 6 engineers") == ClaimCategory.LEADERSHIP.value
    assert claim_category("Senior Engineer") == ClaimCategory.JOB_TITLE.value
    assert claim_category("Worked at Globex Corp") == ClaimCategory.EMPLOYER_NAME.value
    assert claim_category("Deployed on Kubernetes") == ClaimCategory.TECHNICAL_SKILL.value
    assert claim_category("Cut latency, thereby faster checkout") == ClaimCategory.CAUSAL.value


def test_factdiff_results_carry_status_and_category():
    report = FactDiffV2().assess(
        ["Reduced checkout latency by 55% for 2M sessions"],
        ["Reduced checkout latency by 40% for 2M sessions"],
    )
    payload = report.results[0].as_dict()
    assert payload["supported"] is False
    assert payload["status"] == "CONTRADICTED"
    assert payload["category"] == "percentage"

    supported = FactDiffV2().assess(
        ["Reduced checkout latency by 40% for 2M sessions"],
        ["Reduced checkout latency by 40% for 2M sessions"],
    )
    assert supported.results[0].status == "SUPPORTED"
    assert supported.results[0].category == "percentage"


def test_semantic_checks_detect_seniority_inflation_and_unsupported_leadership():
    assert semantic_violations("Senior Engineer", ["Junior Engineer"]) == "seniority_inflation"
    assert semantic_violations("Senior Engineer", ["Senior Engineer"]) is None
    assert semantic_violations("Led the platform team", ["Assisted the platform team"]) == (
        "responsibility_inflation"
    )
    assert semantic_violations("Led the platform team", ["Ran the platform migration"]) == (
        "unsupported_leadership"
    )
    report = FactDiffV2().assess(
        ["Senior billing developer"],
        ["Junior billing developer"],
        check_semantics=True,
    )
    assert report.results[0].supported is False
    assert report.results[0].status == "CONTRADICTED"
    assert report.results[0].reason == "seniority_inflation"


def test_default_assessment_keeps_golden_behaviour_without_semantic_flag():
    report = FactDiffV2().assess(["Senior billing developer"], ["Senior billing developer"])
    assert report.results[0].supported is True


def test_ats_preflight_severity_and_export_gate():
    short = check_pdf(b"%PDF-1.4\n%%EOF", text_extractor=lambda _: "tiny")
    text_finding = next(f for f in short.findings if f.check == "extracted_text_present")
    assert text_finding.level() == "critical"
    assert short.export_allowed is False

    clean_text = (
        "Jane Doe\njane@example.com\nExperience\n"
        "Led the billing migration and reduced checkout latency by 40% for 2M sessions\n"
        "Education\nBSc Computer Science\nSkills\nKotlin, PostgreSQL"
    )
    clean = check_pdf(
        b"%PDF-1.4\nbody\n%%EOF",
        text_extractor=lambda _: clean_text,
        expected_text=clean_text,
        evidence=[clean_text],
    )
    fidelity = next(f for f in clean.findings if f.check == "content_fidelity")
    assert fidelity.passed is True
    assert fidelity.level() == "info"
    integrity = next(f for f in clean.findings if f.check == "fact_integrity")
    assert integrity.passed is True
    assert clean.as_dict()["export_allowed"] is True


def test_ats_content_fidelity_and_fact_integrity_findings_block_when_bad():
    intended = "Led the billing migration and reduced checkout latency by 40% for 2M sessions"
    lost = _content_fidelity_finding(intended, "Led the billing migration")
    assert lost.passed is False
    assert lost.level() == "critical"
    assert lost.detail.startswith("retention=")

    invented = _fact_integrity_finding(
        "Reduced checkout latency by 55% for 2M sessions",
        ["Reduced checkout latency by 40% for 2M sessions"],
    )
    assert invented.passed is False
    assert invented.level() == "critical"
    assert "unsupported_claims=" in invented.detail


def test_ats_docx_preflight_accepts_expected_text_and_evidence():
    result = check_docx(
        b"not-a-zip",
        expected_text="Jane Doe Experience Skills",
        evidence=[],
    )
    # A broken container is still reported, and the extra layer reports its own finding.
    assert next(f for f in result.findings if f.check == "docx_magic_bytes").level() == "critical"
    assert any(f.check == "content_fidelity" for f in result.findings)
    assert isinstance(result.findings[0], AtsFinding)
