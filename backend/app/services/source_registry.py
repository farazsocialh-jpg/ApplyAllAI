"""Global source registry (Phase 1).

A pure, dependency-free registry of job sources with explicit verification
states.  This module owns the schema and the rules for validating records and
moving them through the verification lifecycle.  It does not touch the network
or the database; callers (ingestion, DB, workflows) map these records to their
own storage.

Verification states (in order of increasing confidence)::

    IDENTIFIED -> ACCESS_CHECKED -> COLLECTION_METHOD_CONFIRMED ->
    CONNECTOR_IMPLEMENTED -> CONNECTOR_TESTED -> LIVE_INGESTION_VERIFIED ->
    DATA_QUALITY_VERIFIED -> PERIODICALLY_HEALTHY

A source appearing in the registry does not mean it is integrated: the
verification status says so explicitly.  Unknown / unsupported sources must
never be presented as active integrations.
"""

from __future__ import annotations

from datetime import datetime, timezone
from enum import Enum
from typing import Any, Iterable

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator


class VerificationStatus(str, Enum):
    IDENTIFIED = "IDENTIFIED"
    ACCESS_CHECKED = "ACCESS_CHECKED"
    COLLECTION_METHOD_CONFIRMED = "COLLECTION_METHOD_CONFIRMED"
    CONNECTOR_IMPLEMENTED = "CONNECTOR_IMPLEMENTED"
    CONNECTOR_TESTED = "CONNECTOR_TESTED"
    LIVE_INGESTION_VERIFIED = "LIVE_INGESTION_VERIFIED"
    DATA_QUALITY_VERIFIED = "DATA_QUALITY_VERIFIED"
    PERIODICALLY_HEALTHY = "PERIODICALLY_HEALTHY"

    @classmethod
    def ordered(cls) -> list["VerificationStatus"]:
        return list(cls)

    def rank(self) -> int:
        return list(VerificationStatus).index(self)

    def can_advance_to(self, target: "VerificationStatus") -> bool:
        # Statuses may only move forward, one or more steps, never backward.
        return target.rank() >= self.rank()


# Allowed forward transitions (a source may skip intermediate states only when
# the implementation genuinely supports it, but never go backwards).
VERIFICATION_TRANSITIONS: dict[VerificationStatus, frozenset[VerificationStatus]] = {
    VerificationStatus.IDENTIFIED: frozenset(
        {VerificationStatus.ACCESS_CHECKED, VerificationStatus.COLLECTION_METHOD_CONFIRMED}
    ),
    VerificationStatus.ACCESS_CHECKED: frozenset(
        {
            VerificationStatus.COLLECTION_METHOD_CONFIRMED,
            VerificationStatus.CONNECTOR_IMPLEMENTED,
        }
    ),
    VerificationStatus.COLLECTION_METHOD_CONFIRMED: frozenset(
        {VerificationStatus.CONNECTOR_IMPLEMENTED, VerificationStatus.CONNECTOR_TESTED}
    ),
    VerificationStatus.CONNECTOR_IMPLEMENTED: frozenset(
        {VerificationStatus.CONNECTOR_TESTED, VerificationStatus.LIVE_INGESTION_VERIFIED}
    ),
    VerificationStatus.CONNECTOR_TESTED: frozenset(
        {VerificationStatus.LIVE_INGESTION_VERIFIED, VerificationStatus.DATA_QUALITY_VERIFIED}
    ),
    VerificationStatus.LIVE_INGESTION_VERIFIED: frozenset(
        {VerificationStatus.DATA_QUALITY_VERIFIED, VerificationStatus.PERIODICALLY_HEALTHY}
    ),
    VerificationStatus.DATA_QUALITY_VERIFIED: frozenset({VerificationStatus.PERIODICALLY_HEALTHY}),
    VerificationStatus.PERIODICALLY_HEALTHY: frozenset({VerificationStatus.PERIODICALLY_HEALTHY}),
}


class SourceHealth(str, Enum):
    UNKNOWN = "unknown"
    HEALTHY = "healthy"
    DEGRADED = "degraded"
    BROKEN = "broken"
    DISABLED = "disabled"


class SourceCategory(str, Enum):
    EMPLOYER_CAREER_SITE = "employer_career_site"
    PUBLIC_ATS = "public_ats"
    GOVERNMENT_PORTAL = "government_portal"
    UNIVERSITY = "university"
    RESEARCH_INSTITUTION = "research_institution"
    PUBLIC_SECTOR = "public_sector"
    INTERNATIONAL_ORG = "international_org"
    PUBLIC_FEED = "public_feed"
    OTHER_PERMITTED = "other_permitted"


class CollectionMethod(str, Enum):
    PUBLIC_API = "public_api"
    PUBLIC_FEED = "public_feed"
    ATS_ENDPOINT = "ats_endpoint"
    SCHEMA_ORG_JSONLD = "schema_org_jsonld"
    HTML_SCRAPE_PERMITTED = "html_scrape_permitted"
    MANUAL = "manual"
    UNKNOWN = "unknown"


class SourceRecord(BaseModel):
    """Validated source-registry record (Phase 1)."""

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    source_id: str = Field(min_length=1, max_length=120)
    employer_or_provider: str = Field(min_length=1, max_length=255)
    category: SourceCategory
    official_website: str = Field(min_length=1, max_length=2048)
    career_page: str | None = None
    ats_provider: str | None = None
    country_coverage: list[str] = Field(default_factory=list)
    industry_coverage: list[str] = Field(default_factory=list)
    collection_method: CollectionMethod = CollectionMethod.UNKNOWN
    auth_requirements: str = "none"
    rate_limit_rps: float | None = Field(default=None, ge=0)
    terms_of_use: str = "unknown"
    last_checked_at: datetime | None = None
    last_successful_collection_at: datetime | None = None
    health: SourceHealth = SourceHealth.UNKNOWN
    verification_status: VerificationStatus = VerificationStatus.IDENTIFIED
    record_count_last_run: int | None = Field(default=None, ge=0)
    notes: str | None = None

    @field_validator("country_coverage")
    @classmethod
    def _normalize_countries(cls, value: list[str]) -> list[str]:
        out: list[str] = []
        seen: set[str] = set()
        for item in value or []:
            code = str(item).strip().upper()
            if not code or code in seen:
                continue
            seen.add(code)
            out.append(code)
        return out

    @model_validator(mode="after")
    def _validate_urls_and_status(self) -> "SourceRecord":
        if self.ats_provider is not None:
            self.ats_provider = self.ats_provider.strip().lower() or None
        if self.career_page and not self.career_page.lower().startswith(("http://", "https://")):
            raise ValueError("career_page must be an http(s) URL")
        if not self.official_website.lower().startswith(("http://", "https://")):
            raise ValueError("official_website must be an http(s) URL")
        # A source cannot be marked periodically healthy without a successful run.
        if self.verification_status in (
            VerificationStatus.LIVE_INGESTION_VERIFIED,
            VerificationStatus.DATA_QUALITY_VERIFIED,
            VerificationStatus.PERIODICALLY_HEALTHY,
        ):
            if self.last_successful_collection_at is None:
                raise ValueError(
                    "verification_status above CONNECTOR_TESTED requires last_successful_collection_at"
                )
        return self

    def is_active_integration(self) -> bool:
        """True only when the source has verified live ingestion."""
        return self.verification_status in (
            VerificationStatus.LIVE_INGESTION_VERIFIED,
            VerificationStatus.DATA_QUALITY_VERIFIED,
            VerificationStatus.PERIODICALLY_HEALTHY,
        )

    def advance(self, target: VerificationStatus) -> "SourceRecord":
        if not self.verification_status.can_advance_to(target):
            raise ValueError(
                f"cannot advance source {self.source_id!r} from "
                f"{self.verification_status.value} to {target.value}"
            )
        if target not in VERIFICATION_TRANSITIONS[self.verification_status]:
            raise ValueError(
                f"transition {self.verification_status.value} -> {target.value} is not allowed"
            )
        updated = self.model_copy(update={"verification_status": target})
        return updated


class CountryRecord(BaseModel):
    """Country / territory catalogue entry (Phase 1)."""

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    country_code: str = Field(min_length=2, max_length=3)
    country_name: str = Field(min_length=1, max_length=120)
    regions: list[str] = Field(default_factory=list)
    default_currency: str | None = None
    common_languages: list[str] = Field(default_factory=list)
    job_market_identifiers: list[str] = Field(default_factory=list)
    work_authorization_notes: str | None = None

    @field_validator("country_code")
    @classmethod
    def _upper_code(cls, value: str) -> str:
        return value.strip().upper()

    @field_validator("default_currency")
    @classmethod
    def _currency(cls, value: str | None) -> str | None:
        if value is None:
            return None
        code = value.strip().upper()
        if len(code) != 3 or not code.isalpha():
            raise ValueError("default_currency must be a 3-letter ISO 4217 code")
        return code


def validate_source_records(records: Iterable[SourceRecord]) -> list[str]:
    """Return a list of human-readable validation errors (empty if valid)."""
    errors: list[str] = []
    seen: set[str] = set()
    for record in records:
        if record.source_id in seen:
            errors.append(f"duplicate source_id: {record.source_id}")
        seen.add(record.source_id)
    return errors


def find_duplicates(records: Iterable[SourceRecord]) -> list[tuple[str, str]]:
    """Identify duplicate sources by (employer, country coverage) signature."""
    by_sig: dict[str, list[str]] = {}
    for record in records:
        key = (record.employer_or_provider.strip().lower(), ",".join(sorted(record.country_coverage)))
        by_sig.setdefault(key, []).append(record.source_id)
    out: list[tuple[str, str]] = []
    for ids in by_sig.values():
        if len(ids) > 1:
            for i in range(len(ids)):
                for j in range(i + 1, len(ids)):
                    out.append((ids[i], ids[j]))
    return out


def now_utc() -> datetime:
    return datetime.now(timezone.utc)


__all__ = [
    "CollectionMethod",
    "CountryRecord",
    "SourceCategory",
    "SourceHealth",
    "SourceRecord",
    "VerificationStatus",
    "VERIFICATION_TRANSITIONS",
    "find_duplicates",
    "validate_source_records",
]
