"""Phase 1 privacy regression tests.

These tests guard the CV data boundary: consent is default-deny, logs cannot
carry CV text or PII, and the Android CV import path has no network upload.
"""

from __future__ import annotations

from pathlib import Path

import pytest

from backend.app import contracts
from backend.app.http_helpers import safe_log_fields

APP_MAIN = Path("app/src/main/java/com/jobradar/app")

CV_PIPELINE_FILES = [
    "data/CvPipeline.kt",
    "data/CvFileParser.kt",
    "data/LayoutCvExtractor.kt",
    "data/GoldStandardCvParser.kt",
    "data/CvReconciler.kt",
    "data/ResumeNerParser.kt",
    "data/CvQualityGate.kt",
]


def test_processing_consent_denies_every_remote_mode_by_default():
    consent = contracts.ProcessingConsent()
    assert consent.allows(contracts.ProcessingMode.ON_DEVICE)
    for mode in contracts.ProcessingMode:
        if mode is contracts.ProcessingMode.ON_DEVICE:
            continue
        assert not consent.allows(mode), f"{mode.value} must be denied by default"


def test_processing_consent_is_per_purpose_and_revocable():
    consent = contracts.ProcessingConsent().grant(contracts.ProcessingMode.REMOTE_TAILORING)
    assert consent.allows(contracts.ProcessingMode.REMOTE_TAILORING)
    assert not consent.allows(contracts.ProcessingMode.REMOTE_CV_EXPORT)

    revoked = consent.revoke(contracts.ProcessingMode.REMOTE_TAILORING)
    assert not revoked.allows(contracts.ProcessingMode.REMOTE_TAILORING)
    assert revoked.granted == frozenset()

    assert contracts.ProcessingConsent().grant(contracts.ProcessingMode.ON_DEVICE) == contracts.ProcessingConsent()


def test_processing_consent_wire_parsing_ignores_unknown_and_on_device():
    assert contracts.processing_mode("maybe") is None
    assert contracts.processing_mode(None) is None
    assert contracts.processing_mode(" remote_research ") is contracts.ProcessingMode.REMOTE_RESEARCH

    consent = contracts.ProcessingConsent.from_wire(
        ["ON_DEVICE", "REMOTE_RESEARCH", "bad-value", None]
    )
    assert consent.granted == frozenset({contracts.ProcessingMode.REMOTE_RESEARCH})
    assert consent.allows(contracts.ProcessingMode.ON_DEVICE)
    assert not consent.allows(contracts.ProcessingMode.REMOTE_TAILORING)


def test_processing_consent_rejects_unknown_fields():
    with pytest.raises(ValueError):
        contracts.ProcessingConsent(granted=["REMOTE_TAILORING"], surprise=True)


def test_safe_log_fields_drops_cv_text_names_emails_and_filenames():
    cv_text = "Jane Doe\njane@example.com\nBuilt billing with Kafka"
    fields = safe_log_fields(
        raw_text=cv_text,
        email="jane@example.com",
        phone="+447700900000",
        name="Jane Doe",
        filename="jane-doe-cv.pdf",
        resume=cv_text,
        # Allow-listed keys must still drop free text or unique PII-looking values.
        engine="jane@example.com",
        error_code="line one\nline two",
        status_code=200,
        path="/api/v1/jobs/1",
    )
    assert "raw_text" not in fields
    assert "email" not in fields
    assert "phone" not in fields
    assert "name" not in fields
    assert "filename" not in fields
    assert "resume" not in fields
    assert "engine" not in fields
    assert "error_code" not in fields
    assert fields["status_code"] == 200
    assert fields["path"] == "/api/v1/jobs/1"
    for value in fields.values():
        assert cv_text not in str(value)
        assert "jane@example.com" not in str(value)


def test_cv_pipeline_source_has_no_logging_calls():
    for relative in CV_PIPELINE_FILES:
        text = (APP_MAIN / relative).read_text(encoding="utf-8")
        assert "android.util.Log" not in text, f"{relative} imports Android logging"
        assert "println(" not in text, f"{relative} prints to stdout"
        assert "Timber." not in text, f"{relative} uses a logging library"


def test_android_has_no_cv_upload_path():
    haystack = "\n".join(
        path.read_text(encoding="utf-8")
        for path in APP_MAIN.rglob("*.kt")
    )
    assert "/api/v1/profiles/import" not in haystack
    assert "profiles/import" not in haystack
    assert "CvImportClient.import(" not in haystack


def test_remote_radar_client_gates_every_remote_method_on_consent():
    text = (APP_MAIN / "data/RemoteRadarClient.kt").read_text(encoding="utf-8")
    for mode in (
        "REMOTE_TAILORING",
        "REMOTE_CV_EXPORT",
        "REMOTE_COVER_LETTER",
        "REMOTE_RESEARCH",
        "REMOTE_PREFERENCES",
    ):
        assert f"consent.allows(ProcessingMode.{mode})" in text, (
            f"RemoteRadarClient does not gate {mode} on consent"
        )
