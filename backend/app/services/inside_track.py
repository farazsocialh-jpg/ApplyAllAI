"""Inside Track: hiring-contact verification + inbound recruiter signal drafting.

Pure stdlib plus *optional* ``email-validator`` / ``dnspython`` (lazy
imports).  No network is touched unless a caller explicitly asks for a
deliverability probe.  No emails, subjects or bodies are ever logged.
"""

from __future__ import annotations

import enum
import re
from dataclasses import dataclass, field
from typing import Any, Callable, Mapping, Sequence


# ---------------------------------------------------------------------------
# Verification levels
# ---------------------------------------------------------------------------


class ContactVerificationLevel(enum.Enum):
    PUBLIC_VERIFIED = ("public_verified", "Public Verified", False)
    PATTERN_INFERRED = ("pattern_inferred", "Pattern Inferred", True)
    SMTP_DELIVERABLE = ("smtp_deliverable", "SMTP Deliverable", True)
    UNKNOWN = ("unknown", "Unknown", True)

    def __init__(self, value: str, label: str, requires_caution: bool) -> None:
        self._value_ = value
        self.label = label
        self.requires_caution = requires_caution
        # camelCase alias for callers mirroring the Kotlin API
        self.requiresCaution = requires_caution

    @property
    def value(self) -> str:  # type: ignore[override]
        return self._value_


class InboxSignalKind(enum.Enum):
    INTERVIEW_INVITE = ("interview_invite", "Interview Invite")
    ASSESSMENT_TASK = ("assessment_task", "Assessment Task")
    OFFER_NOTE = ("offer_note", "Offer Note")
    REJECTION_OR_CLOSED = ("rejection_or_closed", "Rejection or Closed")
    GENERAL_REPLY = ("general_reply", "General Reply")

    def __init__(self, value: str, label: str) -> None:
        self._value_ = value
        self.label = label

    @property
    def value(self) -> str:  # type: ignore[override]
        return self._value_


# ---------------------------------------------------------------------------
# Data classes
# ---------------------------------------------------------------------------


@dataclass
class HiringContact:
    id: str = ""
    application_id: str = ""
    applicationId: str = ""
    name: str = ""
    role_title: str = ""
    roleTitle: str = ""
    email: str | None = None
    verification: ContactVerificationLevel = ContactVerificationLevel.UNKNOWN
    catch_all_domain: bool = False
    catchAllDomain: bool = False
    source_note: str = ""
    sourceNote: str = ""
    outreach_ready: bool = False
    outreachReady: bool = False

    def __post_init__(self) -> None:
        if self.application_id and not self.applicationId:
            self.applicationId = self.application_id
        elif self.applicationId and not self.application_id:
            self.application_id = self.applicationId
        if self.role_title and not self.roleTitle:
            self.roleTitle = self.role_title
        elif self.roleTitle and not self.role_title:
            self.role_title = self.roleTitle
        if self.catch_all_domain and not self.catchAllDomain:
            self.catchAllDomain = self.catch_all_domain
        elif self.catchAllDomain and not self.catch_all_domain:
            self.catch_all_domain = self.catchAllDomain
        if self.source_note and not self.sourceNote:
            self.sourceNote = self.source_note
        elif self.sourceNote and not self.source_note:
            self.source_note = self.sourceNote
        if self.outreach_ready and not self.outreachReady:
            self.outreachReady = self.outreach_ready
        elif self.outreachReady and not self.outreach_ready:
            self.outreach_ready = self.outreachReady


@dataclass
class InboxSignalDraft:
    signal_id: str = ""
    signalId: str = ""
    application_id: str | None = None
    applicationId: str | None = None
    sender_domain: str = ""
    senderDomain: str = ""
    subject_summary: str = ""
    subjectSummary: str = ""
    kind: InboxSignalKind = InboxSignalKind.GENERAL_REPLY
    suggested_stage: str | None = None
    suggestedStage: str | None = None
    confidence_label: str = "Heuristic rule · confirm before updating stage"
    confidenceLabel: str = "Heuristic rule · confirm before updating stage"
    requires_user_confirmation: bool = True
    requiresUserConfirmation: bool = True

    def __post_init__(self) -> None:
        if self.signal_id and not self.signalId:
            self.signalId = self.signal_id
        elif self.signalId and not self.signal_id:
            self.signal_id = self.signalId
        if self.application_id is not None and self.applicationId is None:
            self.applicationId = self.application_id
        elif self.applicationId is not None and self.application_id is None:
            self.application_id = self.applicationId
        if self.sender_domain and not self.senderDomain:
            self.senderDomain = self.sender_domain
        elif self.senderDomain and not self.sender_domain:
            self.sender_domain = self.senderDomain
        if self.subject_summary and not self.subjectSummary:
            self.subjectSummary = self.subject_summary
        elif self.subjectSummary and not self.subject_summary:
            self.subject_summary = self.subjectSummary
        if self.suggested_stage is not None and self.suggestedStage is None:
            self.suggestedStage = self.suggested_stage
        elif self.suggestedStage is not None and self.suggested_stage is None:
            self.suggested_stage = self.suggestedStage
        if self.confidence_label and self.confidenceLabel == "Heuristic rule · confirm before updating stage" and self.confidence_label != self.confidenceLabel:
            self.confidenceLabel = self.confidence_label
        elif self.confidenceLabel and self.confidence_label == "Heuristic rule · confirm before updating stage" and self.confidenceLabel != self.confidence_label:
            self.confidence_label = self.confidenceLabel
        # Always require confirmation for inbox-derived suggestions.
        self.requires_user_confirmation = True
        self.requiresUserConfirmation = True


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------


_CONFIDENCE_LABEL = "Heuristic rule · confirm before updating stage"

_INTERVIEW_WORDS = ("interview", "schedule", "invitation", "invite", "availability", "screen")
_ASSESSMENT_WORDS = ("assessment", "task", "coding", "challenge", "take-home", "take home", "assignment")
_OFFER_WORDS = ("offer", "compensation", "proposal", "package")
_REJECTION_WORDS = ("reject", "unsuccessful", "not moving", "closed", "declined", "unfortunately")

_STAGE_MAP = {
    InboxSignalKind.INTERVIEW_INVITE: "INTERVIEW",
    InboxSignalKind.ASSESSMENT_TASK: "ASSESSMENT",
    InboxSignalKind.OFFER_NOTE: "OFFER",
    InboxSignalKind.REJECTION_OR_CLOSED: "REJECTED",
    InboxSignalKind.GENERAL_REPLY: None,
}


def _classify_kind(text: str) -> InboxSignalKind:
    s = (text or "").lower()
    if any(w in s for w in _INTERVIEW_WORDS):
        return InboxSignalKind.INTERVIEW_INVITE
    if any(w in s for w in _ASSESSMENT_WORDS):
        return InboxSignalKind.ASSESSMENT_TASK
    if any(w in s for w in _OFFER_WORDS):
        return InboxSignalKind.OFFER_NOTE
    if any(w in s for w in _REJECTION_WORDS):
        return InboxSignalKind.REJECTION_OR_CLOSED
    return InboxSignalKind.GENERAL_REPLY


def _normalize_flags(kwargs: Mapping[str, Any]) -> dict[str, bool]:
    public = False
    pattern = False
    smtp = False
    catch_all = False
    for key, value in (kwargs or {}).items():
        if not isinstance(value, bool):
            continue
        low = key.lower().replace("_", "").replace("-", "")
        if "public" in low or "domainverified" in low or low in ("verified", "ispublicsource"):
            public = public or value
        elif "pattern" in low or "inferred" in low:
            pattern = pattern or value
        elif "smtp" in low or "deliverable" in low:
            smtp = smtp or value
        elif "catchall" in low:
            catch_all = catch_all or value
    return {
        "public": public,
        "pattern": pattern,
        "smtp": smtp,
        "catch_all": catch_all,
    }


def classify_contact_verification(
    email: str | None = None,
    *,
    public_verified: bool = False,
    publicVerified: bool = False,
    is_public_source: bool = False,
    isPublicSource: bool = False,
    publicly_listed: bool = False,
    publiclyListed: bool = False,
    domain_verified: bool = False,
    domainVerified: bool = False,
    pattern_inferred: bool = False,
    patternInferred: bool = False,
    pattern: bool = False,
    inferred: bool = False,
    smtp_deliverable: bool = False,
    smtpDeliverable: bool = False,
    smtp: bool = False,
    deliverable: bool = False,
    catch_all_domain: bool = False,
    catchAllDomain: bool = False,
    catch_all: bool = False,
    catchAll: bool = False,
    **kwargs: Any,
) -> ContactVerificationLevel:
    flags = _normalize_flags(kwargs)
    is_public = any(
        (
            public_verified,
            publicVerified,
            is_public_source,
            isPublicSource,
            publicly_listed,
            publiclyListed,
            domain_verified,
            domainVerified,
            flags["public"],
        )
    )
    is_smtp = any((smtp_deliverable, smtpDeliverable, smtp, deliverable, flags["smtp"]))
    is_pattern = any((pattern_inferred, patternInferred, pattern, inferred, flags["pattern"]))
    catch_all = any((catch_all_domain, catchAllDomain, catch_all, catchAll, flags["catch_all"]))

    if not email or not str(email).strip():
        return ContactVerificationLevel.UNKNOWN
    if is_public:
        return ContactVerificationLevel.PUBLIC_VERIFIED
    if is_smtp:
        return ContactVerificationLevel.SMTP_DELIVERABLE
    if is_pattern:
        return ContactVerificationLevel.PATTERN_INFERRED
    return ContactVerificationLevel.UNKNOWN


def classify_contact(
    id: str = "",
    application_id: str | None = None,
    applicationId: str | None = None,
    name: str = "",
    role_title: str | None = None,
    roleTitle: str | None = None,
    email: str | None = None,
    source_note: str | None = None,
    sourceNote: str | None = None,
    outreach_ready: bool | None = None,
    outreachReady: bool | None = None,
    catch_all_domain: bool = False,
    catchAllDomain: bool = False,
    catch_all: bool = False,
    catchAll: bool = False,
    **kwargs: Any,
) -> HiringContact:
    app_id = application_id if application_id is not None else applicationId
    app_id = "" if app_id is None else app_id
    role = role_title if role_title is not None else roleTitle
    role = "" if role is None else role
    note = source_note if source_note is not None else sourceNote
    note = "" if note is None else note
    ca = any((catch_all_domain, catchAllDomain, catch_all, catchAll, _normalize_flags(kwargs)["catch_all"]))
    # pull flags from kwargs
    merged_kwargs = dict(kwargs)
    level = classify_contact_verification(email=email, catch_all_domain=ca, **merged_kwargs)
    ready = outreach_ready if outreach_ready is not None else outreachReady
    if ready is None:
        ready = level == ContactVerificationLevel.PUBLIC_VERIFIED and not ca
    return HiringContact(
        id=id,
        application_id=app_id,
        applicationId=app_id,
        name=name,
        role_title=role,
        roleTitle=role,
        email=email,
        verification=level,
        catch_all_domain=ca,
        catchAllDomain=ca,
        source_note=note,
        sourceNote=note,
        outreach_ready=bool(ready),
        outreachReady=bool(ready),
    )


def classify_inbox_signal(
    signal_id: str = "",
    signalId: str = "",
    application_id: str | None = None,
    applicationId: str | None = None,
    sender_domain: str | None = None,
    senderDomain: str | None = None,
    subject: str = "",
    subject_summary: str | None = None,
    subjectSummary: str | None = None,
    headers: Mapping[str, Any] | None = None,
    confidence_label: str | None = None,
    confidenceLabel: str | None = None,
    requires_user_confirmation: bool = True,
    requiresUserConfirmation: bool = True,
    **kwargs: Any,
) -> InboxSignalDraft:
    sid = signal_id or signalId
    app_id = application_id if application_id is not None else applicationId
    domain = sender_domain if sender_domain is not None else senderDomain
    if domain is None:
        domain = ""
    summary = subject_summary if subject_summary is not None else subjectSummary
    if summary is None:
        summary = subject
    headers = dict(headers or {})
    if not domain:
        frm = headers.get("from") or headers.get("From") or ""
        if isinstance(frm, str) and "@" in frm:
            domain = frm.split("@")[-1].strip().strip(">").strip()
    combined = " ".join([str(subject), str(summary)] + [str(v) for v in headers.values()])
    kind = _classify_kind(combined)
    suggested = _STAGE_MAP[kind]
    conf = confidence_label or confidenceLabel or _CONFIDENCE_LABEL
    return InboxSignalDraft(
        signal_id=sid,
        signalId=sid,
        application_id=app_id,
        applicationId=app_id,
        sender_domain=domain,
        senderDomain=domain,
        subject_summary=summary,
        subjectSummary=summary,
        kind=kind,
        suggested_stage=suggested,
        suggestedStage=suggested,
        confidence_label=conf,
        confidenceLabel=conf,
        requires_user_confirmation=True,
        requiresUserConfirmation=True,
    )


# Aliases
def classify_signal(*a, **kw):
    return classify_inbox_signal(*a, **kw)


def classify_email_signal(*a, **kw):
    return classify_inbox_signal(*a, **kw)


def draft_inbox_signal(*a, **kw):
    return classify_inbox_signal(*a, **kw)


# Pattern inference
def infer_email_pattern(name: str, domain: str) -> str | None:
    if not name or not domain:
        return None
    parts = [p for p in re.split(r"\s+", name.strip()) if p]
    if len(parts) < 2:
        return None
    first = parts[0].lower()
    last = parts[-1].lower()
    domain = domain.strip().lstrip("@")
    return f"{first}.{last}@{domain}"


def infer_contact_pattern(name: str, domain: str) -> str | None:
    return infer_email_pattern(name, domain)


def pattern_infer(name: str, domain: str) -> str | None:
    return infer_email_pattern(name, domain)


# Deliverability (lazy dnspython / email-validator)
def validate_email_address(email: str) -> bool:
    try:
        import email_validator  # type: ignore[import-not-found]
    except Exception:
        # Fall back to a tiny structural check.
        return bool(re.match(r"^[^@\s]+@[^@\s]+\.[^@\s]+$", email or ""))
    try:
        email_validator.validate_email(email, check_deliverability=False)
        return True
    except Exception:
        return False


def check_deliverability(email: str) -> dict[str, Any]:
    """Best-effort, network-dependent. Returns a status dict; never raises."""
    result: dict[str, Any] = {
        "email": email,
        "valid_syntax": validate_email_address(email),
        "has_mx": False,
        "catch_all": False,
        "level": ContactVerificationLevel.UNKNOWN,
    }
    if not result["valid_syntax"]:
        return result
    domain = (email or "").split("@")[-1]
    try:
        import dns.resolver  # type: ignore[import-not-found]
    except Exception:
        return result
    try:
        answers = dns.resolver.resolve(domain, "MX")
        result["has_mx"] = len(answers) > 0
    except Exception:
        result["has_mx"] = False
    if result["has_mx"]:
        result["level"] = ContactVerificationLevel.SMTP_DELIVERABLE
    return result


class InsideTrackClassifier:
    """Static facade mirroring the Kotlin ``InsideTrackClassifier`` object."""

    classify_contact_verification = staticmethod(classify_contact_verification)
    classify_contact = staticmethod(classify_contact)
    classify_inbox_signal = staticmethod(classify_inbox_signal)
    classify_signal = staticmethod(classify_signal)
    classify_email_signal = staticmethod(classify_email_signal)
    draft_inbox_signal = staticmethod(draft_inbox_signal)
    infer_email_pattern = staticmethod(infer_email_pattern)
    infer_contact_pattern = staticmethod(infer_contact_pattern)
    pattern_infer = staticmethod(pattern_infer)
    validate_email_address = staticmethod(validate_email_address)
    check_deliverability = staticmethod(check_deliverability)


# Module-level aliases for alternate naming.
classify_contact_verification_level = classify_contact_verification
verify_contact = classify_contact_verification
classify = classify_inbox_signal
classify_email = classify_inbox_signal
draft_signal = classify_inbox_signal
infer_contact = infer_contact_pattern
infer_email = infer_email_pattern
deliverability_status = check_deliverability
ContactVerification = ContactVerificationLevel
SignalKind = InboxSignalKind
SignalDraft = InboxSignalDraft
Contact = HiringContact
