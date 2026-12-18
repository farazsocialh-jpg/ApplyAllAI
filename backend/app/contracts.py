"""Canonical job data contracts (Python half).

The Android client defines the same vocabulary in
``core/src/main/kotlin/com/jobradar/core/contracts/JobContracts.kt``. Wire
values are compared by ``backend/tests/test_core_data_contracts.py`` so the two
sides cannot drift silently.

Rules encoded here:

* An unknown or missing value never becomes a positive answer.
* A stated sponsorship or eligibility decision needs evidence.
* A salary band without a currency is not comparable with another band.

These models are additive. Nothing in the live search path depends on them
being present in every stored row yet.
"""

from __future__ import annotations

from datetime import datetime
from enum import Enum
from typing import Any

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator


class EligibilityState(str, Enum):
    """Whether the user may take the job."""

    ELIGIBLE = "ELIGIBLE"
    UNCLEAR = "UNCLEAR"
    NOT_ELIGIBLE = "NOT_ELIGIBLE"


class SponsorLicence(str, Enum):
    """Whether the employer is on a sponsor register. Not a vacancy fact."""

    LICENSED = "LICENSED"
    NOT_LISTED = "NOT_LISTED"
    UNKNOWN = "UNKNOWN"


class SponsorshipState(str, Enum):
    """Sponsorship stated by the vacancy. Silence is ``UNKNOWN``."""

    PROVIDED = "PROVIDED"
    NOT_PROVIDED = "NOT_PROVIDED"
    UNKNOWN = "UNKNOWN"


class RemoteScope(str, Enum):
    """Reach of a remote role."""

    WORLDWIDE = "WORLDWIDE"
    REGION = "REGION"
    COUNTRY = "COUNTRY"
    UNCLEAR = "UNCLEAR"


class WorkArrangement(str, Enum):
    """Canonical work arrangement; wire values stay lowercase."""

    REMOTE = "remote"
    HYBRID = "hybrid"
    ONSITE = "onsite"
    UNKNOWN = "unknown"


class EmploymentTypeCanonical(str, Enum):
    """Canonical employment type; hyphens match the job index."""

    FULL_TIME = "full-time"
    PART_TIME = "part-time"
    CONTRACT = "contract"
    FRACTIONAL = "fractional"
    INTERNSHIP = "internship"
    UNKNOWN = "unknown"


class ProcessingMode(str, Enum):
    """Where and why one piece of data may be processed."""

    ON_DEVICE = "ON_DEVICE"
    REMOTE_TAILORING = "REMOTE_TAILORING"
    REMOTE_CV_EXPORT = "REMOTE_CV_EXPORT"
    REMOTE_COVER_LETTER = "REMOTE_COVER_LETTER"
    REMOTE_RESEARCH = "REMOTE_RESEARCH"
    REMOTE_PREFERENCES = "REMOTE_PREFERENCES"


class FactSource(str, Enum):
    """Where a fact came from."""

    SOURCE = "SOURCE"
    USER_CONFIRMED = "USER_CONFIRMED"
    DERIVED = "DERIVED"
    UNKNOWN = "UNKNOWN"


class RequirementStrength(str, Enum):
    """Mandatory vs preferred requirement. Unknown is not mandatory."""

    MANDATORY = "MANDATORY"
    PREFERRED = "PREFERRED"
    UNKNOWN = "UNKNOWN"


def processing_mode(value: Any) -> ProcessingMode | None:
    """Map a wire value to a processing mode. Unknown values return ``None``."""
    if value is None:
        return None
    text = str(value).strip().upper()
    try:
        return ProcessingMode(text)
    except ValueError:
        return None


def _neutral(enum_cls: Any, value: Any, fallback: Any, *, lowercase: bool = False) -> Any:
    """Map a wire value to ``enum_cls``, never inventing a positive state."""
    if value is None:
        return fallback
    text = str(value).strip()
    text = text.lower() if lowercase else text.upper()
    try:
        return enum_cls(text)
    except ValueError:
        return fallback


def eligibility_state(value: Any) -> EligibilityState:
    return _neutral(EligibilityState, value, EligibilityState.UNCLEAR)


def sponsorship_state(value: Any) -> SponsorshipState:
    return _neutral(SponsorshipState, value, SponsorshipState.UNKNOWN)


def sponsor_licence(value: Any) -> SponsorLicence:
    """Employer licence state; absent data is ``UNKNOWN``, never ``LICENSED``."""
    return _neutral(SponsorLicence, value, SponsorLicence.UNKNOWN)


def remote_scope(value: Any) -> RemoteScope:
    return _neutral(RemoteScope, value, RemoteScope.UNCLEAR)


def work_arrangement(value: Any) -> WorkArrangement:
    return _neutral(WorkArrangement, value, WorkArrangement.UNKNOWN, lowercase=True)


def employment_type_canonical(value: Any) -> EmploymentTypeCanonical:
    return _neutral(
        EmploymentTypeCanonical, value, EmploymentTypeCanonical.UNKNOWN, lowercase=True
    )


def requirement_strength(value: Any) -> RequirementStrength:
    return _neutral(RequirementStrength, value, RequirementStrength.UNKNOWN)


def currency_code(value: Any) -> str | None:
    """Return an ISO 4217 code, or ``None`` when the value is not one."""
    if value is None:
        return None
    text = str(value).strip().upper()
    if len(text) != 3 or not text.isalpha():
        return None
    return text


def country_codes(value: Any) -> list[str]:
    """Keep only valid ISO 3166-1 alpha-2 codes; drop anything else."""
    codes = []
    for item in value or []:
        code = str(item).strip().upper()
        if len(code) == 2 and code.isalpha():
            codes.append(code)
    return sorted(set(codes))


def _iso_country_codes(value: Any) -> list[str]:
    """Validate and normalise ISO 3166-1 alpha-2 country codes."""
    codes = []
    for item in value or []:
        code = str(item).strip().upper()
        if len(code) != 2 or not code.isalpha():
            raise ValueError("remote countries must be ISO 3166-1 alpha-2 codes")
        codes.append(code)
    return sorted(set(codes))


class FieldEvidence(BaseModel):
    """One piece of evidence behind a classification."""

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    source: str = Field(min_length=1, max_length=120)
    source_url: str | None = None
    observed_at: datetime | None = None
    confidence: float | None = Field(default=None, ge=0.0, le=1.0)
    method: FactSource = FactSource.UNKNOWN
    #: The exact words that decided the fact (Phase 2). Optional and additive.
    quote: str | None = Field(default=None, max_length=400)
    #: Where the words were found, for example ``description`` or ``title``.
    location: str | None = Field(default=None, max_length=40)

    @field_validator("source_url")
    @classmethod
    def _public_http_url(cls, value: str | None) -> str | None:
        if value is None:
            return None
        if not value.startswith(("https://", "http://")):
            raise ValueError("source_url must be an http(s) URL")
        return value


class SalaryRange(BaseModel):
    """Salary band with its currency."""

    model_config = ConfigDict(extra="forbid")

    min: int | None = Field(default=None, ge=0)
    max: int | None = Field(default=None, ge=0)
    currency: str | None = None

    @field_validator("currency")
    @classmethod
    def _iso_currency(cls, value: str | None) -> str | None:
        if value is None:
            return None
        code = currency_code(value)
        if code is None:
            raise ValueError("currency must be a 3-letter ISO 4217 code")
        return code

    @model_validator(mode="after")
    def _ordered(self) -> "SalaryRange":
        if self.min is not None and self.max is not None and self.min > self.max:
            raise ValueError("salary min must not exceed max")
        return self

    def comparable_with(self, other: "SalaryRange") -> bool:
        return bool(self.currency and other.currency and self.currency == other.currency)


class ProcessingConsent(BaseModel):
    """Per-purpose remote-processing consent. Absent means deny every remote mode."""

    model_config = ConfigDict(extra="forbid")

    granted: frozenset[ProcessingMode] = Field(default_factory=frozenset)

    def allows(self, mode: ProcessingMode) -> bool:
        return mode is ProcessingMode.ON_DEVICE or mode in self.granted

    def grant(self, mode: ProcessingMode) -> "ProcessingConsent":
        if mode is ProcessingMode.ON_DEVICE:
            return self
        return ProcessingConsent(granted=self.granted | {mode})

    def revoke(self, mode: ProcessingMode) -> "ProcessingConsent":
        if mode is ProcessingMode.ON_DEVICE:
            return self
        return ProcessingConsent(granted=self.granted - {mode})

    def revoke_all(self) -> "ProcessingConsent":
        return ProcessingConsent()

    @classmethod
    def from_wire(cls, values: Any) -> "ProcessingConsent":
        modes = {processing_mode(value) for value in (values or [])}
        return cls(
            granted=frozenset(
                mode
                for mode in modes
                if mode is not None and mode is not ProcessingMode.ON_DEVICE
            )
        )


class Sponsorship(BaseModel):
    """Sponsorship decision plus evidence."""

    model_config = ConfigDict(extra="forbid")

    state: SponsorshipState = SponsorshipState.UNKNOWN
    evidence: list[FieldEvidence] = Field(default_factory=list)

    @model_validator(mode="after")
    def _decision_needs_evidence(self) -> "Sponsorship":
        if self.state is not SponsorshipState.UNKNOWN and not self.evidence:
            raise ValueError("a stated sponsorship decision needs evidence")
        return self


class RemoteEligibility(BaseModel):
    """Remote reach: worldwide, a region, or named countries."""

    model_config = ConfigDict(extra="forbid")

    scope: RemoteScope = RemoteScope.UNCLEAR
    countries: list[str] = Field(default_factory=list)
    region: str | None = None
    evidence: list[FieldEvidence] = Field(default_factory=list)

    @field_validator("countries")
    @classmethod
    def _iso_countries(cls, value: list[str]) -> list[str]:
        return _iso_country_codes(value)

    @model_validator(mode="after")
    def _country_scope_names_a_country(self) -> "RemoteEligibility":
        if self.scope is RemoteScope.COUNTRY and not self.countries:
            raise ValueError("COUNTRY scope needs at least one country")
        return self


class Eligibility(BaseModel):
    """Eligibility decision, blockers and evidence."""

    model_config = ConfigDict(extra="forbid")

    state: EligibilityState = EligibilityState.UNCLEAR
    blockers: list[str] = Field(default_factory=list)
    evidence: list[FieldEvidence] = Field(default_factory=list)

    @model_validator(mode="after")
    def _rejection_has_a_reason(self) -> "Eligibility":
        if self.state is EligibilityState.NOT_ELIGIBLE and not self.blockers:
            raise ValueError("NOT_ELIGIBLE requires at least one blocker")
        return self


class JobContractFacts(BaseModel):
    """The canonical fields every job listing payload must carry.

    Extra keys are allowed because the search payload also carries legacy and
    source-specific fields; only the contract fields are validated.
    """

    model_config = ConfigDict(extra="ignore", str_strip_whitespace=True)

    sponsorship: SponsorshipState = SponsorshipState.UNKNOWN
    sponsorship_evidence: list[FieldEvidence] = Field(default_factory=list)
    #: Employer-level register hit; separate from the vacancy's own statement.
    sponsor_licence: SponsorLicence = SponsorLicence.UNKNOWN
    sponsor_licence_evidence: list[FieldEvidence] = Field(default_factory=list)
    remote_scope: RemoteScope = RemoteScope.UNCLEAR
    remote_countries: list[str] = Field(default_factory=list)
    eligibility: EligibilityState = EligibilityState.UNCLEAR
    eligibility_evidence: list[FieldEvidence] = Field(default_factory=list)
    salary_currency: str | None = None
    first_seen_at: datetime | None = None
    last_verified_at: datetime | None = None
    #: The backend score is advisory only: the client owns display order.
    match_score_advisory: bool = True

    @field_validator("remote_countries")
    @classmethod
    def _iso_countries(cls, value: list[str]) -> list[str]:
        return _iso_country_codes(value)

    @field_validator("sponsorship_evidence", "eligibility_evidence", "sponsor_licence_evidence")
    @classmethod
    def _evidence_list(cls, value: list[Any]) -> list[Any]:
        return [FieldEvidence.model_validate(item) if isinstance(item, dict) else item for item in value]

    @model_validator(mode="after")
    def _decision_needs_evidence(self) -> "JobContractFacts":
        if self.sponsorship is not SponsorshipState.UNKNOWN and not self.sponsorship_evidence:
            raise ValueError("a stated sponsorship decision needs evidence")
        return self


def contract_view(listing: dict[str, Any]) -> dict[str, Any]:
    """Return the canonical fields of one listing, neutral where the data is absent.

    This never upgrades a missing value: unknown sponsorship stays ``UNKNOWN``
    and unknown eligibility stays ``UNCLEAR``.
    """
    if not isinstance(listing, dict):
        raise TypeError("listing must be a mapping")
    facts = JobContractFacts.model_validate(listing)
    return facts.model_dump(mode="json")
