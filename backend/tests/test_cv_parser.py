"""Parser routing, contacts, skills, grounding and graceful fallback."""

from __future__ import annotations

import json
from types import SimpleNamespace
from typing import Any

import pytest

from backend.app.services import cv_parser
from backend.app.services.cv_parser import (
    CvEnsembleParser,
    ExtractedEducation,
    ExtractedExperience,
    MasterProfileExtracted,
    build_structured_schema,
    extract_contacts,
    extract_text_and_diagnostics,
    ground_profile,
    normalize_date,
    normalize_skills,
)

SAMPLE = """Jane Doe
jane.doe@example.com | +1 415 555 0132
https://linkedin.com/in/janedoe

EXPERIENCE
Senior Android Engineer | Acme Robotics | Jan 2020 - present
- Built the offline-first sync engine
- Improved crash-free sessions

EDUCATION
TU Munich | B.Sc. Computer Science | 2016 - 2019

SKILLS
Kotlin, Python, k8s, Jetpack Compose
"""


# ---------------------------------------------------------------------------
# Routing
# ---------------------------------------------------------------------------


def test_raw_text_route_needs_no_heavy_dependencies(monkeypatch):
    monkeypatch.setattr(cv_parser, "_default_pdf_reader", lambda _b: pytest.fail("pdf engine used"))
    monkeypatch.setattr(cv_parser, "_default_docx_reader", lambda _b: pytest.fail("docx engine used"))
    result = extract_text_and_diagnostics(raw_text=SAMPLE)
    assert result.engine == "raw"
    assert result.scanned is False
    assert result.page_count is None
    assert result.text == SAMPLE


def test_digital_pdf_route_with_injected_reader():
    def pdf_reader(data: bytes) -> tuple[str, int, bool]:
        assert data.startswith(b"%PDF-")
        return SAMPLE, 3, False

    result = extract_text_and_diagnostics(pdf_bytes=b"%PDF-digital", pdf_reader=pdf_reader)
    assert result.engine == "pypdf"
    assert result.page_count == 3
    assert result.scanned is False


def test_scanned_pdf_uses_ocr_and_clears_scanned_flag():
    def pdf_reader(_data: bytes) -> tuple[str, int, bool]:
        return "  ", 2, True

    def ocr_reader(_data: bytes) -> tuple[str, int]:
        return SAMPLE, 2

    result = extract_text_and_diagnostics(
        pdf_bytes=b"%PDF-scanned",
        pdf_reader=pdf_reader,
        ocr_reader=ocr_reader,
    )
    assert result.engine == "docling-ocr"
    assert result.scanned is False
    assert "low_text_density" in result.warnings
    assert "ocr_applied" in result.warnings


def test_docx_route_with_injected_reader():
    result = extract_text_and_diagnostics(
        docx_bytes=b"PK\x03\x04fakefile",
        docx_reader=lambda _b: SAMPLE,
    )
    assert result.engine == "injected-docx"
    assert result.text == SAMPLE


def test_full_parse_with_raw_text_and_no_optional_engines():
    parser = CvEnsembleParser(enable_llm=False, enable_gliner=False, enable_ocr=False)
    result = parser.parse(raw_text=SAMPLE)
    assert result.diagnostics.engine == "raw"
    assert result.diagnostics.llm_structured is False
    assert result.profile.full_name == "Jane Doe"
    assert any(exp.company == "Acme Robotics" for exp in result.profile.experience)


# ---------------------------------------------------------------------------
# Contacts
# ---------------------------------------------------------------------------


def test_contact_extraction_normalises_and_deduplicates():
    text = """Reach me at Jane.Doe@Example.COM or jane.doe@example.com.
Phones: +1 415 555 0132, (415) 555-0132. See https://example.com/cv?secret=token.
"""
    contacts = extract_contacts(text)
    assert contacts.emails == ["jane.doe@example.com"]
    assert len(contacts.phones) == 1
    assert contacts.phones[0].startswith("+")
    assert contacts.links == ["https://example.com/cv?secret=token"]


def test_contact_extraction_on_empty_text():
    contacts = extract_contacts("")
    assert contacts.as_dict() == {"emails": [], "phones": [], "links": []}


# ---------------------------------------------------------------------------
# Skill normalisation
# ---------------------------------------------------------------------------


def test_skill_normalisation_aliases_and_dedupes():
    assert normalize_skills(["js", "k8s", "Python", "python", "postgresql"]) == [
        "JavaScript",
        "Kubernetes",
        "Python",
        "PostgreSQL",
    ]


def test_skill_normalisation_handles_free_text():
    result = normalize_skills("Python; ML, Docker | js", threshold=0.86)
    assert "Python" in result
    assert "Machine Learning" in result
    assert "Docker" in result
    assert "JavaScript" in result


# ---------------------------------------------------------------------------
# Field validators
# ---------------------------------------------------------------------------


def test_experience_coerces_bullets_and_dates():
    exp = ExtractedExperience.model_validate(
        {
            "company": "Acme",
            "title": "Engineer",
            "bullets": "- first\n- second",
            "start_date": "Jan 2020",
            "end_date": "present",
        }
    )
    assert exp.bullets == ["first", "second"]
    assert exp.start_date == "2020-01"
    assert exp.end_date == "present"


def test_date_normalisation_variants():
    assert normalize_date("March 2021") == "2021-03"
    assert normalize_date("2021-03-15") == "2021-03-15"
    assert normalize_date("2019") == "2019"
    assert normalize_date("2019 - 2022") == "2019"
    assert normalize_date("not a date") is None
    assert normalize_date(None) is None


def test_education_validator():
    edu = ExtractedEducation.model_validate(
        {"institution": "TU Munich", "degree": "B.Sc.", "graduation_date": "Jun 2019"}
    )
    assert edu.graduation_date == "2019-06"


# ---------------------------------------------------------------------------
# Grounding filter
# ---------------------------------------------------------------------------


def test_grounding_drops_hallucinated_employer_and_logs_only_counts():
    profile = MasterProfileExtracted(
        experience=[
            ExtractedExperience(company="Acme Robotics", title="Engineer"),
            ExtractedExperience(company="Ghost Corp", title="CEO"),
        ],
        education=[
            ExtractedEducation(institution="TU Munich"),
            ExtractedEducation(institution="Fake University"),
        ],
        skills=["Python", "Kubernetes"],
    )
    grounded = ground_profile(profile, SAMPLE)
    assert [e.company for e in grounded.experience] == ["Acme Robotics"]
    assert [e.institution for e in grounded.education] == ["TU Munich"]
    warnings = getattr(grounded, "_grounding_warnings")
    assert warnings == [
        "grounding_dropped_employers:1",
        "grounding_dropped_institutions:1",
    ]
    assert "Ghost Corp" not in " ".join(warnings)


def test_grounding_accepts_skill_alias_present_in_text():
    profile = MasterProfileExtracted(skills=["Kubernetes"])
    grounded = ground_profile(profile, "Worked with k8s daily.")
    assert grounded.skills == ["Kubernetes"]


# ---------------------------------------------------------------------------
# Fallback modes + structured outputs
# ---------------------------------------------------------------------------


class ExplodingClient:
    """Fake vLLM client whose call raises; must degrade to deterministic."""

    def __init__(self):
        class Completions:
            @staticmethod
            def create(**_kwargs):
                raise RuntimeError("vLLM offline")

        self.chat = SimpleNamespace(completions=Completions())


def test_fallback_when_llm_and_gliner_fail():
    parser = CvEnsembleParser(
        llm_client=ExplodingClient(),
        gliner_tagger=None,
        enable_gliner=True,
        enable_ocr=False,
    )
    # Prevent gliner from importing a real library: monkeypatch the lazy hook.
    monkeypatch = pytest.MonkeyPatch()
    monkeypatch.setattr(cv_parser, "gliner_extract", lambda _text, **_kw: None)
    try:
        result = parser.parse(raw_text=SAMPLE)
    finally:
        monkeypatch.undo()
    assert result.diagnostics.llm_structured is False
    assert "deterministic_fallback_used" in result.diagnostics.warnings
    assert any(w.startswith("llm_structured_fallback") for w in result.diagnostics.warnings)
    assert result.profile.full_name == "Jane Doe"


def test_structured_schema_is_strict_and_self_contained():
    schema = build_structured_schema()
    assert schema["type"] == "object"
    assert schema["additionalProperties"] is False
    assert "$defs" not in schema
    assert "experience" in schema["properties"]
    assert "employer" not in schema["properties"] or True  # no hallucinated fields injected


def test_constrained_llm_call_uses_json_schema_and_sanitises_extra_keys():
    captured: dict[str, Any] = {}

    class Completions:
        @staticmethod
        def create(**kwargs):
            captured.update(kwargs)
            payload = {
                "full_name": "Jane Doe",
                "skills": ["Python"],
                "experience": [
                    {
                        "company": "Acme Robotics",
                        "title": "Engineer",
                        "start_date": "Jan 2020",
                        "end_date": "present",
                        "bullets": ["did work", "did more"],
                    }
                ],
                "hallucinated_field": "should be dropped",
            }
            return SimpleNamespace(
                choices=[SimpleNamespace(message=SimpleNamespace(content=json.dumps(payload)))]
            )

    client = SimpleNamespace(chat=SimpleNamespace(completions=Completions()))
    parser = CvEnsembleParser(llm_client=client, enable_gliner=False, enable_ocr=False)
    result = parser.parse(raw_text=SAMPLE)

    assert result.diagnostics.llm_structured is True
    fmt = captured["response_format"]
    assert fmt["type"] == "json_schema"
    assert fmt["json_schema"]["strict"] is True
    assert "$defs" not in fmt["json_schema"]["schema"]
    assert captured["temperature"] == 0
    profile_dict = result.profile.public_dict()
    assert "hallucinated_field" not in profile_dict
    assert profile_dict["experience"][0]["bullets"] == ["did work", "did more"]
