from __future__ import annotations

from dataclasses import asdict, dataclass, field
from enum import Enum
import hashlib
import re
from typing import Any


class CoverageStatus(str, Enum):
    NOT_DISCOVERED = "NOT_DISCOVERED"
    DISCOVERY_PENDING = "DISCOVERY_PENDING"
    SOURCES_IDENTIFIED = "SOURCES_IDENTIFIED"
    CONNECTORS_CONFIGURED = "CONNECTORS_CONFIGURED"
    INGESTION_VERIFIED = "INGESTION_VERIFIED"
    LOW_COVERAGE = "LOW_COVERAGE"
    HEALTHY = "HEALTHY"
    TEMPORARILY_UNAVAILABLE = "TEMPORARILY_UNAVAILABLE"


class RemoteEligibility(str, Enum):
    ONSITE = "ONSITE"
    HYBRID = "HYBRID"
    REMOTE_COUNTRY_RESTRICTED = "REMOTE_COUNTRY_RESTRICTED"
    REMOTE_REGION_RESTRICTED = "REMOTE_REGION_RESTRICTED"
    REMOTE_WORLDWIDE = "REMOTE_WORLDWIDE"
    REMOTE_UNSPECIFIED = "REMOTE_UNSPECIFIED"
    UNKNOWN = "UNKNOWN"


class WorkAuthorizationStatus(str, Enum):
    SPONSORSHIP_EXPLICITLY_AVAILABLE = "SPONSORSHIP_EXPLICITLY_AVAILABLE"
    SPONSORSHIP_NOT_AVAILABLE = "SPONSORSHIP_NOT_AVAILABLE"
    WORK_AUTHORIZATION_REQUIRED = "WORK_AUTHORIZATION_REQUIRED"
    COUNTRY_RESTRICTED = "COUNTRY_RESTRICTED"
    UNKNOWN = "UNKNOWN"


@dataclass
class CanonicalJob:
    job_id: str
    source_id: str
    source_job_id: str
    company_name: str
    company_website: str | None
    job_title_original: str
    job_title_normalized: str | None
    job_description: str
    job_language: str
    industry: str | None
    career_family: str | None
    skills: list[str] = field(default_factory=list)
    seniority: str | None = None
    employment_type: str | None = None
    salary_min: float | None = None
    salary_max: float | None = None
    salary_currency: str | None = None
    salary_period: str | None = None
    city: str | None = None
    administrative_area: str | None = None
    country_code: str | None = None
    location_type: str | None = None
    remote_eligibility: str = RemoteEligibility.UNKNOWN.value
    allowed_countries: list[str] = field(default_factory=list)
    work_authorization: str = WorkAuthorizationStatus.UNKNOWN.value
    sponsorship_status: str = WorkAuthorizationStatus.UNKNOWN.value
    eligibility_evidence: str | None = None
    application_url: str = ""
    original_job_url: str = ""
    published_at: str | None = None
    first_seen_at: str = ""
    last_seen_at: str = ""
    expires_at: str | None = None
    source_updated_at: str | None = None
    source_provenance: dict[str, Any] = field(default_factory=dict)
    extraction_confidence: float = 0.0
    verification_status: str = "UNVERIFIED"
    content_hash: str = ""
    record_version: int = 1

    def finalize_hashes(self) -> "CanonicalJob":
        norm_title = re.sub(r"\s+", " ", (self.job_title_normalized or self.job_title_original).strip().lower())
        norm_company = re.sub(r"\s+", " ", self.company_name.strip().lower())
        norm_desc = re.sub(r"\s+", " ", self.job_description.strip().lower())
        payload = f"{norm_company}|{norm_title}|{(self.country_code or '').upper()}|{(self.city or '').lower()}|{norm_desc[:2000]}"
        self.content_hash = hashlib.sha256(payload.encode("utf-8")).hexdigest()
        if not self.job_id:
            seed = f"{self.source_id}:{self.source_job_id}:{self.content_hash[:16]}"
            self.job_id = hashlib.sha256(seed.encode("utf-8")).hexdigest()[:24]
        return self

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)
