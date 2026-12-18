"""Tests for the Inside Track service."""

from __future__ import annotations

import pytest

from backend.app.services.inside_track import (
    ContactVerificationLevel,
    HiringContact,
    InboxSignalDraft,
    InboxSignalKind,
    InsideTrackClassifier,
    classify_contact,
    classify_contact_verification,
    classify_inbox_signal,
    infer_email_pattern,
)


def test_contact_verification_levels_labels_and_caution():
    assert ContactVerificationLevel.PUBLIC_VERIFIED.label == "Public Verified"
    assert ContactVerificationLevel.PUBLIC_VERIFIED.requires_caution is False
    assert ContactVerificationLevel.PATTERN_INFERRED.requiresCaution is True
    assert ContactVerificationLevel.SMTP_DELIVERABLE.requires_caution is True
    assert ContactVerificationLevel.UNKNOWN.requiresCaution is True


def test_public_verified_contact_is_outreach_ready():
    contact = classify_contact(
        id="c1",
        application_id="app1",
        name="Jane Doe",
        role_title="Recruiter",
        email="jane@acme.com",
        public_verified=True,
        source_note="Company careers page",
    )
    assert contact.verification == ContactVerificationLevel.PUBLIC_VERIFIED
    assert contact.outreach_ready is True
    assert contact.catch_all_domain is False


def test_pattern_inferred_requires_caution_not_ready():
    level = classify_contact_verification(email="jane.doe@acme.com", pattern_inferred=True)
    assert level == ContactVerificationLevel.PATTERN_INFERRED
    assert level.requires_caution is True

    contact = classify_contact(
        id="c2",
        application_id="app1",
        name="Jane Doe",
        role_title="Recruiter",
        email="jane.doe@acme.com",
        pattern_inferred=True,
        source_note="Inferred from domain",
    )
    assert contact.outreach_ready is False


def test_smtp_catch_all_keeps_caution():
    contact = classify_contact(
        id="c3",
        application_id="app1",
        name="Jane Doe",
        role_title="Recruiter",
        email="jane@acme.com",
        smtp_deliverable=True,
        catch_all_domain=True,
        source_note="SMTP probe",
    )
    assert contact.verification == ContactVerificationLevel.SMTP_DELIVERABLE
    assert contact.catch_all_domain is True
    assert contact.verification.requires_caution is True
    assert contact.outreach_ready is False


def test_missing_email_is_unknown():
    assert classify_contact_verification(email=None) == ContactVerificationLevel.UNKNOWN


def test_inbox_signal_never_auto_advances():
    draft = classify_inbox_signal(
        signal_id="s1",
        application_id="app1",
        sender_domain="acme.com",
        subject="Interview invitation for Senior Android Engineer",
    )
    assert draft.kind == InboxSignalKind.INTERVIEW_INVITE
    assert draft.suggested_stage == "INTERVIEW"
    assert draft.requires_user_confirmation is True
    assert draft.requiresUserConfirmation is True
    assert draft.confidence_label == "Heuristic rule · confirm before updating stage"


def test_assessment_signal():
    draft = classify_inbox_signal(
        signal_id="s2",
        sender_domain="acme.com",
        subject="Take-home assessment task",
    )
    assert draft.kind == InboxSignalKind.ASSESSMENT_TASK
    assert draft.suggested_stage == "ASSESSMENT"
    assert draft.requires_user_confirmation is True


def test_offer_and_rejection_signals():
    offer = classify_inbox_signal(
        signal_id="s3",
        sender_domain="acme.com",
        subject="Offer package and compensation details",
    )
    assert offer.kind == InboxSignalKind.OFFER_NOTE
    assert offer.suggested_stage == "OFFER"

    rejection = classify_inbox_signal(
        signal_id="s4",
        sender_domain="acme.com",
        subject="Unfortunately we are not moving forward",
    )
    assert rejection.kind == InboxSignalKind.REJECTION_OR_CLOSED
    assert rejection.suggested_stage == "REJECTED"
    assert rejection.requires_user_confirmation is True


def test_general_reply_no_stage():
    draft = classify_inbox_signal(
        signal_id="s5",
        sender_domain="acme.com",
        subject="Thanks for your application",
    )
    assert draft.kind == InboxSignalKind.GENERAL_REPLY
    assert draft.suggested_stage is None
    assert draft.requires_user_confirmation is True


def test_infer_email_pattern():
    assert infer_email_pattern("Jane Doe", "acme.com") == "jane.doe@acme.com"
    assert infer_email_pattern("Single", "acme.com") is None


def test_facade_and_alias_access():
    assert InsideTrackClassifier.classify_contact_verification(email="x@y.com", public_verified=True) == ContactVerificationLevel.PUBLIC_VERIFIED
    draft = InsideTrackClassifier.classify_inbox_signal(signal_id="x", subject="interview")
    assert draft.requires_user_confirmation is True


def test_catch_all_flag_on_contact():
    contact = HiringContact(
        id="c4",
        application_id="app1",
        name="Pat",
        role_title="HM",
        email="pat@acme.com",
        verification=ContactVerificationLevel.PUBLIC_VERIFIED,
        catch_all_domain=True,
        source_note="Public page",
        outreach_ready=False,
    )
    assert contact.catch_all_domain is True
    assert contact.catchAllDomain is True
