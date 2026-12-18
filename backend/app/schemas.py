"""Pydantic v2 schemas for the Spec v2.4 core data model.

Pure pydantic (no FastAPI) so this module imports in the minimal test
environment.  The matching DDL, forced row-level security and quota tables live
in :mod:`backend.app.db`.

Dependencies are commercial-safe OSS only: pydantic is MIT.
"""

from __future__ import annotations

import uuid
from datetime import date, datetime, time, timedelta, timezone
from enum import Enum
from typing import Annotated, Any, Literal, Union

from pydantic import (
    BaseModel,
    ConfigDict,
    Field,
    TypeAdapter,
    field_validator,
    model_validator,
)

#: Media type every RFC 7807 rejection is returned with.
PROBLEM_JSON_CONTENT_TYPE = "application/problem+json"
PROBLEM_TYPE_BASE = "https://applyallai.dev/problems/"


# ---------------------------------------------------------------------------
# Plan tiers and daily quotas (Spec v2.4 Annex B5)
# ---------------------------------------------------------------------------


class PlanTier(str, Enum):
    """Subscription tiers recognised by the budget ledger."""

    FREE = "free"
    PRO = "pro"
    FRACTIONAL_PRO = "fractional_pro"


class QuotaAction(str, Enum):
    """Metered actions counted against the daily entitlement."""

    TAILOR = "tailor"
    INSIDE_TRACK = "inside_track"
    CV_UPLOAD = "cv_upload"


#: Daily limits, keyed by tier then action.  Annex B5: free 3/2/3,
#: pro 25/15/10, fractional_pro 50/30/30 (tailor / inside track / CV upload).
PLAN_QUOTAS: dict[str, dict[str, int]] = {
    PlanTier.FREE.value: {
        QuotaAction.TAILOR.value: 3,
        QuotaAction.INSIDE_TRACK.value: 2,
        QuotaAction.CV_UPLOAD.value: 3,
    },
    PlanTier.PRO.value: {
        QuotaAction.TAILOR.value: 25,
        QuotaAction.INSIDE_TRACK.value: 15,
        QuotaAction.CV_UPLOAD.value: 10,
    },
    PlanTier.FRACTIONAL_PRO.value: {
        QuotaAction.TAILOR.value: 50,
        QuotaAction.INSIDE_TRACK.value: 30,
        QuotaAction.CV_UPLOAD.value: 30,
    },
}


def quotas_for_tier(tier: PlanTier | str) -> dict[str, int]:
    """Daily quota limits for a tier.  Unknown tiers raise ``KeyError``."""
    key = tier.value if isinstance(tier, PlanTier) else str(tier)
    return dict(PLAN_QUOTAS[key])


def quota_for(tier: PlanTier | str, action: QuotaAction | str) -> int:
    """Daily allowance for one metered action on a tier."""
    key = action.value if isinstance(action, QuotaAction) else str(action)
    return quotas_for_tier(tier)[key]


def quota_remaining(tier: PlanTier | str, action: QuotaAction | str, used: int) -> int:
    """Remaining daily allowance; never negative."""
    return max(0, quota_for(tier, action) - max(0, int(used)))


def current_utc_date(now: datetime | None = None) -> date:
    """Today's date in UTC (quota periods reset at UTC midnight)."""
    return (now or datetime.now(timezone.utc)).astimezone(timezone.utc).date()


def next_utc_midnight(now: datetime | None = None) -> datetime:
    """The next UTC midnight, used for the ``entitlements.reset_at`` marker."""
    current = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
    return datetime.combine(current.date() + timedelta(days=1), time.min, tzinfo=timezone.utc)


# ---------------------------------------------------------------------------
# RFC 7807 problem documents
# ---------------------------------------------------------------------------


def problem_document(
    status: int,
    title: str,
    detail: str,
    *,
    type_slug: str,
    instance: str | None = None,
    **extra: Any,
) -> dict[str, Any]:
    """Build a ``application/problem+json`` body (RFC 7807)."""
    document: dict[str, Any] = {
        "type": PROBLEM_TYPE_BASE + type_slug,
        "title": title,
        "status": int(status),
        "detail": detail,
    }
    if instance:
        document["instance"] = instance
    document.update(extra)
    return document


# ---------------------------------------------------------------------------
# Application pipeline: 18 states with an explicit transition matrix
# ---------------------------------------------------------------------------


class ApplicationStage(str, Enum):
    """The 18 canonical application stages from the Spec."""

    DISCOVERED = "Discovered"
    SHORTLISTED = "Shortlisted"
    RESEARCHING = "Researching"
    CV_DRAFT = "CV Draft"
    READY_TO_APPLY = "Ready to Apply"
    APPLIED = "Applied"
    ACKNOWLEDGED = "Acknowledged"
    SCREENING = "Screening"
    INTERVIEW = "Interview"
    ASSESSMENT = "Assessment"
    FINAL_INTERVIEW = "Final Interview"
    OFFER = "Offer"
    NEGOTIATION = "Negotiation"
    ACCEPTED = "Accepted"
    DECLINED = "Declined"
    REJECTED = "Rejected"
    WITHDRAWN = "Withdrawn"
    CLOSED = "Closed"


#: Valid transitions per stage.  Forward progress may skip sub-steps (for
#: example Applied -> Interview), every non-terminal stage may be withdrawn or
#: rejected, and only the terminal outcomes collapse into ``Closed``.
STAGE_TRANSITIONS: dict[str, frozenset[str]] = {
    ApplicationStage.DISCOVERED.value: frozenset(
        {"Shortlisted", "Researching", "Withdrawn", "Rejected"}
    ),
    ApplicationStage.SHORTLISTED.value: frozenset(
        {"Researching", "CV Draft", "Withdrawn", "Rejected"}
    ),
    ApplicationStage.RESEARCHING.value: frozenset({"CV Draft", "Withdrawn", "Rejected"}),
    ApplicationStage.CV_DRAFT.value: frozenset({"Ready to Apply", "Withdrawn", "Rejected"}),
    ApplicationStage.READY_TO_APPLY.value: frozenset({"Applied", "Withdrawn"}),
    ApplicationStage.APPLIED.value: frozenset(
        {"Acknowledged", "Screening", "Interview", "Assessment", "Rejected", "Withdrawn"}
    ),
    ApplicationStage.ACKNOWLEDGED.value: frozenset(
        {"Screening", "Interview", "Assessment", "Rejected", "Withdrawn"}
    ),
    ApplicationStage.SCREENING.value: frozenset(
        {"Interview", "Assessment", "Rejected", "Withdrawn"}
    ),
    ApplicationStage.INTERVIEW.value: frozenset(
        {"Assessment", "Final Interview", "Offer", "Rejected", "Withdrawn"}
    ),
    ApplicationStage.ASSESSMENT.value: frozenset(
        {"Interview", "Final Interview", "Offer", "Rejected", "Withdrawn"}
    ),
    ApplicationStage.FINAL_INTERVIEW.value: frozenset({"Offer", "Rejected", "Withdrawn"}),
    ApplicationStage.OFFER.value: frozenset(
        {"Negotiation", "Accepted", "Declined", "Withdrawn"}
    ),
    ApplicationStage.NEGOTIATION.value: frozenset({"Accepted", "Declined", "Withdrawn"}),
    ApplicationStage.ACCEPTED.value: frozenset({"Closed"}),
    ApplicationStage.DECLINED.value: frozenset({"Closed"}),
    ApplicationStage.REJECTED.value: frozenset({"Closed"}),
    ApplicationStage.WITHDRAWN.value: frozenset({"Closed"}),
    ApplicationStage.CLOSED.value: frozenset(),
}


class InvalidStageTransition(ValueError):
    """An attempted jump between application stages that is not allowed."""

    def __init__(self, from_stage: Any, to_stage: Any) -> None:
        self.from_stage = _stage_value(from_stage)
        self.to_stage = _stage_value(to_stage)
        super().__init__(
            f"invalid application stage transition: {self.from_stage} -> {self.to_stage}"
        )

    @property
    def allowed_transitions(self) -> tuple[str, ...]:
        return allowed_stage_transitions(self.from_stage)

    def as_problem(self, *, instance: str | None = None) -> dict[str, Any]:
        """RFC 7807 body describing the rejected transition."""
        return problem_document(
            409,
            "Invalid application stage transition",
            str(self),
            type_slug="invalid-stage-transition",
            instance=instance,
            from_stage=self.from_stage,
            to_stage=self.to_stage,
            allowed_transitions=list(self.allowed_transitions),
        )


def _stage_value(stage: Any) -> str:
    if isinstance(stage, ApplicationStage):
        return stage.value
    return str(stage)


def allowed_stage_transitions(stage: ApplicationStage | str) -> tuple[str, ...]:
    """Sorted valid target stages for ``stage`` (empty for terminal stages)."""
    return tuple(sorted(STAGE_TRANSITIONS.get(_stage_value(stage), frozenset())))


def validate_stage_transition(
    from_stage: ApplicationStage | str, to_stage: ApplicationStage | str
) -> ApplicationStage:
    """Validate one transition and return the target stage.

    Re-applying the current stage is a no-op and therefore valid; every other
    jump must appear in :data:`STAGE_TRANSITIONS`.  Invalid jumps raise
    :class:`InvalidStageTransition`.
    """
    source = _stage_value(from_stage)
    target = _stage_value(to_stage)
    if source not in STAGE_TRANSITIONS:
        raise InvalidStageTransition(source, target)
    if source == target:
        return ApplicationStage(source)
    if target not in STAGE_TRANSITIONS or target not in STAGE_TRANSITIONS[source]:
        raise InvalidStageTransition(source, target)
    return ApplicationStage(target)


# ---------------------------------------------------------------------------
# Models
# ---------------------------------------------------------------------------


class _StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)


class CareerPersona(_StrictModel):
    """Tenant-scoped job-search persona (``career_personas``)."""

    persona_id: uuid.UUID
    user_id: uuid.UUID
    name: str = Field(min_length=1, max_length=120)
    target_titles: list[str] = Field(default_factory=list)
    seniority: str | None = None
    locations: list[str] = Field(default_factory=list)
    work_mode: Literal["remote", "hybrid", "onsite", "flexible"] | None = None
    employment_types: list[str] = Field(default_factory=list)
    salary_floor: float | None = Field(default=None, ge=0)
    currency: str | None = None
    hard_exclusions: list[str] = Field(default_factory=list)
    preferred_tone: str | None = None
    is_active: bool = True
    soft_deleted_at: datetime | None = None
    created_at: datetime | None = None
    updated_at: datetime | None = None

    @field_validator("currency")
    @classmethod
    def _iso_currency(cls, value: str | None) -> str | None:
        if value is None:
            return None
        code = value.strip().upper()
        if len(code) != 3 or not code.isalpha():
            raise ValueError("currency must be a 3-letter ISO 4217 code")
        return code


class ProfileVersion(_StrictModel):
    """Master-profile snapshot with the two Spec embedding widths."""

    version_id: uuid.UUID
    user_id: uuid.UUID
    version: int = Field(ge=1)
    profile_json: dict[str, Any] = Field(default_factory=dict)
    embedding_384: list[float] | None = Field(default=None, min_length=384, max_length=384)
    embedding_1024: list[float] | None = Field(
        default=None, min_length=1024, max_length=1024
    )
    soft_deleted_at: datetime | None = None
    created_at: datetime | None = None


class Application(_StrictModel):
    """Tenant-scoped application row (``applications``)."""

    application_id: uuid.UUID
    user_id: uuid.UUID
    job_id: str | None = None
    persona_id: uuid.UUID | None = None
    company: str | None = None
    title: str | None = None
    stage: ApplicationStage = ApplicationStage.DISCOVERED
    metadata_json: dict[str, Any] = Field(default_factory=dict)
    soft_deleted_at: datetime | None = None
    created_at: datetime | None = None
    updated_at: datetime | None = None


class ApplicationEvent(_StrictModel):
    """Audited stage transition (``application_events``)."""

    event_id: uuid.UUID
    application_id: uuid.UUID
    user_id: uuid.UUID
    from_stage: ApplicationStage
    to_stage: ApplicationStage
    actor: str = Field(default="user", min_length=1, max_length=64)
    metadata_json: dict[str, Any] = Field(default_factory=dict)
    created_at: datetime | None = None

    @model_validator(mode="after")
    def _transition_is_valid(self) -> "ApplicationEvent":
        validate_stage_transition(self.from_stage, self.to_stage)
        return self


class Entitlement(_StrictModel):
    """Tenant plan and daily quota counters (``entitlements``)."""

    user_id: uuid.UUID
    plan_tier: PlanTier = PlanTier.FREE
    quotas: dict[str, int] = Field(default_factory=dict)
    period_start: datetime = Field(
        default_factory=lambda: next_utc_midnight() - timedelta(days=1)
    )
    reset_at: datetime = Field(default_factory=next_utc_midnight)
    updated_at: datetime | None = None

    @model_validator(mode="after")
    def _fill_tier_quotas(self) -> "Entitlement":
        if not self.quotas:
            self.quotas = quotas_for_tier(self.plan_tier)
        return self


class BudgetLedgerEntry(_StrictModel):
    """One metered action charged against a tier (``budget_ledger``)."""

    entry_id: uuid.UUID
    user_id: uuid.UUID
    action: QuotaAction
    quantity: int = Field(default=1, ge=1)
    period_date: date = Field(default_factory=current_utc_date)
    metadata_json: dict[str, Any] = Field(default_factory=dict)
    created_at: datetime | None = None


class SourceRegistryEntry(_StrictModel):
    """Global shared source catalog row (``source_registry_entries``)."""

    source_id: str = Field(min_length=1, max_length=120)
    domain: str = Field(min_length=1, max_length=255)
    tier: int = Field(ge=1, le=4)
    connector_type: str = Field(min_length=1, max_length=64)
    robots_checked_at: datetime | None = None
    terms_status: str = "unknown"
    health_status: str = "unknown"
    last_success_at: datetime | None = None
    failure_streak: int = Field(default=0, ge=0)
    rate_limit_rps: float | None = Field(default=None, ge=0)


# ---------------------------------------------------------------------------
# Outbox payloads (discriminated on ``type``)
# ---------------------------------------------------------------------------


class OutboxEventBase(_StrictModel):
    """Fields shared by every offline outbox payload."""

    event_id: uuid.UUID
    created_at: datetime | None = None


class SaveJobEvent(OutboxEventBase):
    type: Literal["save_job"]
    job_id: str = Field(min_length=1)


class DismissJobEvent(OutboxEventBase):
    type: Literal["dismiss_job"]
    job_id: str = Field(min_length=1)
    reason: str | None = None


class ApplicationStageEvent(OutboxEventBase):
    type: Literal["application_stage"]
    application_id: uuid.UUID
    from_stage: ApplicationStage
    to_stage: ApplicationStage
    actor: str = Field(default="user", min_length=1, max_length=64)

    @model_validator(mode="after")
    def _transition_is_valid(self) -> "ApplicationStageEvent":
        validate_stage_transition(self.from_stage, self.to_stage)
        return self


class ProfilePatchEvent(OutboxEventBase):
    type: Literal["profile_patch"]
    patch: dict[str, Any]

    @field_validator("patch")
    @classmethod
    def _patch_is_not_empty(cls, value: dict[str, Any]) -> dict[str, Any]:
        if not value:
            raise ValueError("profile_patch requires at least one field")
        return value


OutboxEventPayload = Annotated[
    Union[SaveJobEvent, DismissJobEvent, ApplicationStageEvent, ProfilePatchEvent],
    Field(discriminator="type"),
]

OUTBOX_EVENT_ADAPTER: TypeAdapter[Any] = TypeAdapter(OutboxEventPayload)


def parse_outbox_event(raw: dict[str, Any]) -> Any:
    """Validate an outbox payload against the discriminated union."""
    return OUTBOX_EVENT_ADAPTER.validate_python(raw)
