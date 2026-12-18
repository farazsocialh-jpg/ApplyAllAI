from __future__ import annotations

import json
import threading
import time
import uuid
from datetime import date, datetime, timezone
from typing import Any

from . import schemas

#: Tenant predicate shared by every row-level-security policy.  ``NULLIF`` keeps
#: policies permissive-but-empty when the GUC is unset, so a connection without
#: ``app.current_user_id`` sees no tenant rows instead of erroring on the cast.
_RLS_PREDICATE = (
    "user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid"
)

RLS_SCHEMA_SQL = f"""
-- Extensions -------------------------------------------------------------
CREATE EXTENSION IF NOT EXISTS vector;

-- ParadeDB pg_search is optional: plain Postgres (and CI) has no bm25 access
-- method, so a missing extension must not abort the rest of the schema.
DO $$
BEGIN
    CREATE EXTENSION IF NOT EXISTS pg_search;
EXCEPTION WHEN OTHERS THEN
    RAISE NOTICE 'pg_search unavailable: %', SQLERRM;
END
$$;

-- Roles ------------------------------------------------------------------
-- app_user reads the shared catalog only; the workers and saga admin own it.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_user') THEN
        CREATE ROLE app_user NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'worker_role') THEN
        CREATE ROLE worker_role NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'saga_admin_role') THEN
        CREATE ROLE saga_admin_role NOLOGIN;
    END IF;
END
$$;

-- Identity ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS users (
    user_id UUID PRIMARY KEY,
    email_hash CHAR(64) UNIQUE NOT NULL,
    password_hash TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS master_profiles (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    profile_json JSONB NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE master_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE master_profiles FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS profile_tenant_isolation ON master_profiles;
CREATE POLICY profile_tenant_isolation ON master_profiles
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Profile versions (Spec: dual embeddings for coarse + fine retrieval) ---
CREATE TABLE IF NOT EXISTS profile_versions (
    version_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    version INTEGER NOT NULL CHECK (version > 0),
    profile_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    embedding_384 vector(384),
    embedding_1024 vector(1024),
    soft_deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, version)
);
ALTER TABLE profile_versions ADD COLUMN IF NOT EXISTS embedding_384 vector(384);
ALTER TABLE profile_versions ADD COLUMN IF NOT EXISTS embedding_1024 vector(1024);
ALTER TABLE profile_versions ADD COLUMN IF NOT EXISTS soft_deleted_at TIMESTAMPTZ;
CREATE UNIQUE INDEX IF NOT EXISTS profile_versions_user_version_idx
    ON profile_versions (user_id, version);
CREATE INDEX IF NOT EXISTS profile_versions_embedding_384_idx
    ON profile_versions USING hnsw (embedding_384 vector_cosine_ops)
    WHERE embedding_384 IS NOT NULL AND soft_deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS profile_versions_embedding_1024_idx
    ON profile_versions USING hnsw (embedding_1024 vector_cosine_ops)
    WHERE embedding_1024 IS NOT NULL AND soft_deleted_at IS NULL;
ALTER TABLE profile_versions ENABLE ROW LEVEL SECURITY;
ALTER TABLE profile_versions FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS profile_versions_tenant_isolation ON profile_versions;
CREATE POLICY profile_versions_tenant_isolation ON profile_versions
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Career personas --------------------------------------------------------
CREATE TABLE IF NOT EXISTS career_personas (
    persona_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    target_titles JSONB NOT NULL DEFAULT '[]'::jsonb,
    seniority TEXT,
    locations JSONB NOT NULL DEFAULT '[]'::jsonb,
    work_mode TEXT,
    employment_types JSONB NOT NULL DEFAULT '[]'::jsonb,
    salary_floor NUMERIC(12,2),
    currency CHAR(3),
    hard_exclusions JSONB NOT NULL DEFAULT '[]'::jsonb,
    preferred_tone TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    soft_deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS career_personas_user_active_idx
    ON career_personas (user_id, is_active) WHERE soft_deleted_at IS NULL;
ALTER TABLE career_personas ENABLE ROW LEVEL SECURITY;
ALTER TABLE career_personas FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS persona_tenant_isolation ON career_personas;
CREATE POLICY persona_tenant_isolation ON career_personas
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Applications and their audited stage transitions ----------------------
CREATE TABLE IF NOT EXISTS applications (
    application_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    job_id TEXT,
    persona_id UUID REFERENCES career_personas(persona_id) ON DELETE SET NULL,
    company TEXT,
    title TEXT,
    stage TEXT NOT NULL DEFAULT 'Discovered' CHECK (stage IN (
        'Discovered', 'Shortlisted', 'Researching', 'CV Draft', 'Ready to Apply',
        'Applied', 'Acknowledged', 'Screening', 'Interview', 'Assessment',
        'Final Interview', 'Offer', 'Negotiation', 'Accepted', 'Declined',
        'Rejected', 'Withdrawn', 'Closed'
    )),
    metadata_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    soft_deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS applications_user_stage_idx
    ON applications (user_id, stage) WHERE soft_deleted_at IS NULL;
ALTER TABLE applications ENABLE ROW LEVEL SECURITY;
ALTER TABLE applications FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS applications_tenant_isolation ON applications;
CREATE POLICY applications_tenant_isolation ON applications
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS application_events (
    event_id UUID PRIMARY KEY,
    application_id UUID NOT NULL REFERENCES applications(application_id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    from_stage TEXT NOT NULL,
    to_stage TEXT NOT NULL,
    actor TEXT NOT NULL DEFAULT 'user',
    metadata_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS application_events_application_idx
    ON application_events (application_id, created_at);
ALTER TABLE application_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE application_events FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS application_events_tenant_isolation ON application_events;
CREATE POLICY application_events_tenant_isolation ON application_events
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Outbox: idempotent per tenant ------------------------------------------
CREATE TABLE IF NOT EXISTS outbox_events (
    event_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    type TEXT NOT NULL,
    job_id TEXT NOT NULL,
    reason TEXT,
    created_at BIGINT NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS outbox_events_user_event_idx
    ON outbox_events (user_id, event_id);
ALTER TABLE outbox_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE outbox_events FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS outbox_tenant_isolation ON outbox_events;
CREATE POLICY outbox_tenant_isolation ON outbox_events
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Jobs, feed cache and settings -----------------------------------------
CREATE TABLE IF NOT EXISTS jobs (
    job_id TEXT PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    payload_json JSONB NOT NULL,
    title TEXT GENERATED ALWAYS AS (payload_json->>'title') STORED,
    company TEXT GENERATED ALWAYS AS (payload_json->>'company') STORED,
    description TEXT GENERATED ALWAYS AS (payload_json->>'description') STORED,
    embedding_384 vector(384),
    embedding_1024 vector(1024),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS title TEXT
    GENERATED ALWAYS AS (payload_json->>'title') STORED;
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS company TEXT
    GENERATED ALWAYS AS (payload_json->>'company') STORED;
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS description TEXT
    GENERATED ALWAYS AS (payload_json->>'description') STORED;
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS embedding_384 vector(384);
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS embedding_1024 vector(1024);
CREATE INDEX IF NOT EXISTS jobs_embedding_384_idx
    ON jobs USING hnsw (embedding_384 vector_cosine_ops)
    WHERE embedding_384 IS NOT NULL;
CREATE INDEX IF NOT EXISTS jobs_embedding_1024_idx
    ON jobs USING hnsw (embedding_1024 vector_cosine_ops)
    WHERE embedding_1024 IS NOT NULL;
ALTER TABLE jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE jobs FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS jobs_tenant_isolation ON jobs;
CREATE POLICY jobs_tenant_isolation ON jobs
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- ParadeDB BM25 index on jobs.  pg_search is optional, so the DDL is guarded:
-- plain Postgres and CI boot normally while production ParadeDB gets native
-- BM25 ranking instead of the tsvector fallback.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_search') THEN
        CREATE INDEX IF NOT EXISTS jobs_bm25_idx ON jobs
            USING bm25 (job_id, title, company, description)
            WITH (key_field = 'job_id');
    END IF;
EXCEPTION WHEN OTHERS THEN
    RAISE NOTICE 'pg_search bm25 index unavailable: %', SQLERRM;
END
$$;

CREATE TABLE IF NOT EXISTS tenant_feeds (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    listings_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE tenant_feeds ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_feeds FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS feed_tenant_isolation ON tenant_feeds;
CREATE POLICY feed_tenant_isolation ON tenant_feeds
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS user_preferences (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    preferences_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE user_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_preferences FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS preferences_tenant_isolation ON user_preferences;
CREATE POLICY preferences_tenant_isolation ON user_preferences
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Plans, entitlements and the daily budget ledger ------------------------
CREATE TABLE IF NOT EXISTS entitlements (
    user_id UUID PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    plan_tier TEXT NOT NULL DEFAULT 'free'
        CHECK (plan_tier IN ('free', 'pro', 'fractional_pro')),
    quotas_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    period_start TIMESTAMPTZ NOT NULL,
    reset_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE entitlements ENABLE ROW LEVEL SECURITY;
ALTER TABLE entitlements FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS entitlements_tenant_isolation ON entitlements;
CREATE POLICY entitlements_tenant_isolation ON entitlements
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS budget_ledger (
    entry_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    action TEXT NOT NULL CHECK (action IN ('tailor', 'inside_track', 'cv_upload')),
    quantity INTEGER NOT NULL DEFAULT 1 CHECK (quantity > 0),
    period_date DATE NOT NULL DEFAULT (now() AT TIME ZONE 'utc')::date,
    metadata_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS budget_ledger_usage_idx
    ON budget_ledger (user_id, action, period_date);
CREATE UNIQUE INDEX IF NOT EXISTS budget_ledger_tenant_entry_idx
    ON budget_ledger (user_id, entry_id);
ALTER TABLE budget_ledger ENABLE ROW LEVEL SECURITY;
ALTER TABLE budget_ledger FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS budget_ledger_tenant_isolation ON budget_ledger;
CREATE POLICY budget_ledger_tenant_isolation ON budget_ledger
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Consent ledger (GDPR/CCPA audit trail) -------------------------------
CREATE TABLE IF NOT EXISTS consent_records (
    consent_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    purpose TEXT NOT NULL,
    granted BOOLEAN NOT NULL,
    policy_version TEXT NOT NULL,
    evidence_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    granted_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS consent_records_user_purpose_idx
    ON consent_records (user_id, purpose, created_at DESC);
ALTER TABLE consent_records ENABLE ROW LEVEL SECURITY;
ALTER TABLE consent_records FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS consent_tenant_isolation ON consent_records;
CREATE POLICY consent_tenant_isolation ON consent_records
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Phase 5: fractional engagements with a coarse summary embedding --------
CREATE TABLE IF NOT EXISTS fractional_engagements (
    engagement_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    client_name TEXT NOT NULL,
    role_title TEXT,
    industry TEXT,
    product TEXT,
    exclusivity TEXT NOT NULL DEFAULT 'unknown'
        CHECK (exclusivity IN ('explicit', 'non_exclusive', 'unknown')),
    weekly_hours NUMERIC(6,2) NOT NULL DEFAULT 0 CHECK (weekly_hours >= 0),
    rate_amount NUMERIC(12,2) CHECK (rate_amount >= 0),
    rate_currency CHAR(3),
    status TEXT NOT NULL DEFAULT 'active'
        CHECK (status IN ('proposed', 'active', 'paused', 'ended')),
    summary TEXT,
    summary_embedding vector(384),
    soft_deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS fractional_engagements_user_status_idx
    ON fractional_engagements (user_id, status) WHERE soft_deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS fractional_engagements_embedding_idx
    ON fractional_engagements USING hnsw (summary_embedding vector_cosine_ops)
    WHERE summary_embedding IS NOT NULL AND soft_deleted_at IS NULL;
ALTER TABLE fractional_engagements ENABLE ROW LEVEL SECURITY;
ALTER TABLE fractional_engagements FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS engagement_tenant_isolation ON fractional_engagements;
CREATE POLICY engagement_tenant_isolation ON fractional_engagements
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Capacity allocations (Spec 5.2: 15% admin/context-switch buffer) ------
CREATE TABLE IF NOT EXISTS capacity_allocations (
    allocation_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    engagement_id UUID REFERENCES fractional_engagements(engagement_id) ON DELETE CASCADE,
    week_start DATE NOT NULL,
    allocated_hours NUMERIC(6,2) NOT NULL CHECK (allocated_hours >= 0 AND allocated_hours <= 168),
    buffer_ratio NUMERIC(4,3) NOT NULL DEFAULT 0.15
        CHECK (buffer_ratio >= 0 AND buffer_ratio <= 1),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, engagement_id, week_start)
);
CREATE INDEX IF NOT EXISTS capacity_allocations_user_week_idx
    ON capacity_allocations (user_id, week_start);
ALTER TABLE capacity_allocations ENABLE ROW LEVEL SECURITY;
ALTER TABLE capacity_allocations FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS capacity_tenant_isolation ON capacity_allocations;
CREATE POLICY capacity_tenant_isolation ON capacity_allocations
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Phase 4: person identity clusters (L1-L7 Fellegi-Sunter) --------------
CREATE TABLE IF NOT EXISTS person_identity_clusters (
    cluster_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    member_hash CHAR(64) NOT NULL,
    level SMALLINT NOT NULL CHECK (level BETWEEN 1 AND 7),
    hm_score NUMERIC(5,4) NOT NULL DEFAULT 0 CHECK (hm_score >= 0 AND hm_score <= 1),
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, member_hash)
);
CREATE INDEX IF NOT EXISTS identity_clusters_user_cluster_idx
    ON person_identity_clusters (user_id, cluster_id);
ALTER TABLE person_identity_clusters ENABLE ROW LEVEL SECURITY;
ALTER TABLE person_identity_clusters FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS identity_clusters_tenant_isolation ON person_identity_clusters;
CREATE POLICY identity_clusters_tenant_isolation ON person_identity_clusters
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Generic tenant documents: e-mail intel, tailoring sessions, exports,
-- wrapped DEKs.  One forced-RLS table keeps the schema closed to new
-- collections without a migration per feature.
CREATE TABLE IF NOT EXISTS tenant_documents (
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    collection TEXT NOT NULL CHECK (length(collection) BETWEEN 1 AND 64),
    doc_id TEXT NOT NULL CHECK (length(doc_id) BETWEEN 1 AND 128),
    doc_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, collection, doc_id)
);
CREATE INDEX IF NOT EXISTS tenant_documents_user_collection_idx
    ON tenant_documents (user_id, collection);
ALTER TABLE tenant_documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_documents FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_documents_isolation ON tenant_documents;
CREATE POLICY tenant_documents_isolation ON tenant_documents
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

-- Annex A2 / B1 Normalized Tables -----------------------------------------
CREATE TABLE IF NOT EXISTS job_versions (
    job_version_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    job_id TEXT NOT NULL,
    version INTEGER NOT NULL DEFAULT 1,
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE job_versions ENABLE ROW LEVEL SECURITY;
ALTER TABLE job_versions FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS job_versions_tenant_isolation ON job_versions;
CREATE POLICY job_versions_tenant_isolation ON job_versions
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS job_trust_assessments (
    assessment_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    job_id TEXT NOT NULL,
    trust_score NUMERIC(5,4) NOT NULL DEFAULT 0,
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE job_trust_assessments ENABLE ROW LEVEL SECURITY;
ALTER TABLE job_trust_assessments FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS job_trust_assessments_tenant_isolation ON job_trust_assessments;
CREATE POLICY job_trust_assessments_tenant_isolation ON job_trust_assessments
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS job_duplicate_clusters (
    cluster_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    canonical_job_id TEXT NOT NULL,
    members_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE job_duplicate_clusters ENABLE ROW LEVEL SECURITY;
ALTER TABLE job_duplicate_clusters FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS job_duplicate_clusters_tenant_isolation ON job_duplicate_clusters;
CREATE POLICY job_duplicate_clusters_tenant_isolation ON job_duplicate_clusters
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS outreach_drafts (
    draft_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    application_id UUID REFERENCES applications(application_id) ON DELETE CASCADE,
    content TEXT NOT NULL,
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE outreach_drafts ENABLE ROW LEVEL SECURITY;
ALTER TABLE outreach_drafts FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS outreach_drafts_tenant_isolation ON outreach_drafts;
CREATE POLICY outreach_drafts_tenant_isolation ON outreach_drafts
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS outreach_events (
    event_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    draft_id UUID REFERENCES outreach_drafts(draft_id) ON DELETE CASCADE,
    event_type TEXT NOT NULL,
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE outreach_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE outreach_events FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS outreach_events_tenant_isolation ON outreach_events;
CREATE POLICY outreach_events_tenant_isolation ON outreach_events
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS interviews (
    interview_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    application_id UUID REFERENCES applications(application_id) ON DELETE CASCADE,
    round_name TEXT NOT NULL,
    scheduled_at TIMESTAMPTZ,
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE interviews ENABLE ROW LEVEL SECURITY;
ALTER TABLE interviews FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS interviews_tenant_isolation ON interviews;
CREATE POLICY interviews_tenant_isolation ON interviews
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS offers (
    offer_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    application_id UUID REFERENCES applications(application_id) ON DELETE CASCADE,
    compensation_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE offers ENABLE ROW LEVEL SECURITY;
ALTER TABLE offers FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS offers_tenant_isolation ON offers;
CREATE POLICY offers_tenant_isolation ON offers
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS conflict_assessments (
    assessment_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    engagement_id UUID REFERENCES fractional_engagements(engagement_id) ON DELETE CASCADE,
    verdict TEXT NOT NULL,
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE conflict_assessments ENABLE ROW LEVEL SECURITY;
ALTER TABLE conflict_assessments FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS conflict_assessments_tenant_isolation ON conflict_assessments;
CREATE POLICY conflict_assessments_tenant_isolation ON conflict_assessments
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS audit_events (
    audit_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    action TEXT NOT NULL,
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE audit_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit_events FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS audit_events_tenant_isolation ON audit_events;
CREATE POLICY audit_events_tenant_isolation ON audit_events
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

CREATE TABLE IF NOT EXISTS deletion_requests (
    request_id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    status TEXT NOT NULL DEFAULT 'requested',
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    requested_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ
);
ALTER TABLE deletion_requests ENABLE ROW LEVEL SECURITY;
ALTER TABLE deletion_requests FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS deletion_requests_tenant_isolation ON deletion_requests;
CREATE POLICY deletion_requests_tenant_isolation ON deletion_requests
    USING ({_RLS_PREDICATE})
    WITH CHECK ({_RLS_PREDICATE});

GRANT SELECT, INSERT, UPDATE, DELETE ON
    master_profiles, profile_versions, career_personas, applications,
    application_events, outbox_events, jobs, tenant_feeds, user_preferences,
    entitlements, budget_ledger, consent_records, fractional_engagements,
    capacity_allocations, person_identity_clusters, tenant_documents,
    job_versions, job_trust_assessments, job_duplicate_clusters,
    outreach_drafts, outreach_events, interviews, offers,
    conflict_assessments, audit_events, deletion_requests
TO app_user;

-- Platform operator tables: no RLS, least-privilege grants instead ------
CREATE TABLE IF NOT EXISTS admin_costs (
    cost_id UUID PRIMARY KEY,
    user_id UUID REFERENCES users(user_id) ON DELETE SET NULL,
    action TEXT NOT NULL,
    usd NUMERIC(12,6) NOT NULL CHECK (usd >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS admin_costs_created_idx ON admin_costs (created_at DESC);

CREATE TABLE IF NOT EXISTS model_registry_entries (
    model_id TEXT PRIMARY KEY,
    version TEXT NOT NULL,
    ndcg10 NUMERIC(8,6) NOT NULL DEFAULT 0 CHECK (ndcg10 >= 0 AND ndcg10 <= 1),
    active BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS model_registry_single_active_idx
    ON model_registry_entries ((active)) WHERE active;

CREATE TABLE IF NOT EXISTS source_quarantine (
    quarantine_id UUID PRIMARY KEY,
    source_id TEXT NOT NULL,
    reason TEXT NOT NULL,
    payload_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    status TEXT NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'accepted', 'rejected')),
    resolved_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS employer_overrides (
    employer_id TEXT PRIMARY KEY,
    override_json JSONB NOT NULL DEFAULT '{{}}'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT, UPDATE, DELETE ON
    admin_costs, model_registry_entries, source_quarantine, employer_overrides
TO worker_role, saga_admin_role;

-- Global shared source catalog: readable by app_user, written by workers --
CREATE TABLE IF NOT EXISTS source_registry_entries (
    source_id TEXT PRIMARY KEY,
    domain TEXT NOT NULL UNIQUE,
    tier SMALLINT NOT NULL CHECK (tier BETWEEN 1 AND 4),
    connector_type TEXT NOT NULL,
    robots_checked_at TIMESTAMPTZ,
    terms_status TEXT NOT NULL DEFAULT 'unknown',
    health_status TEXT NOT NULL DEFAULT 'unknown',
    last_success_at TIMESTAMPTZ,
    failure_streak INTEGER NOT NULL DEFAULT 0 CHECK (failure_streak >= 0),
    rate_limit_rps NUMERIC(6,3) CHECK (rate_limit_rps >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- No RLS: the catalog is shared, not tenant-scoped.  Least privilege instead.
GRANT SELECT ON source_registry_entries TO app_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON source_registry_entries TO worker_role, saga_admin_role;
"""

#: Shared, non-tenant job catalog used by the multi-engine search.  It is
#: deliberately outside RLS: every tenant searches the same public postings.
#: ``jobs`` above remains the per-user feed cache; this table is ``job_index``
#: so the two can never be confused by an existing deployment.
JOB_INDEX_SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS companies (
  id BIGSERIAL PRIMARY KEY,
  name TEXT NOT NULL,
  domain TEXT,
  ats_provider TEXT NOT NULL,
  ats_slug TEXT NOT NULL,
  careers_url TEXT,
  last_crawled_at TIMESTAMPTZ,
  is_active BOOLEAN DEFAULT true,
  UNIQUE (ats_provider, ats_slug)
);
CREATE INDEX IF NOT EXISTS companies_provider_active_idx
    ON companies (ats_provider) WHERE is_active;

CREATE TABLE IF NOT EXISTS job_index (
  id BIGSERIAL PRIMARY KEY,
  canonical_url TEXT UNIQUE NOT NULL,
  fingerprint TEXT NOT NULL,
  source TEXT NOT NULL,
  source_job_id TEXT,
  title TEXT NOT NULL,
  company TEXT NOT NULL,
  location_text TEXT,
  country CHAR(2),
  work_mode TEXT DEFAULT 'unknown',
  employment_type TEXT DEFAULT 'unknown',
  eligible_countries TEXT[] DEFAULT '{}',
  salary_min NUMERIC,
  salary_max NUMERIC,
  salary_currency CHAR(3),
  description TEXT,
  posted_at TIMESTAMPTZ,
  expires_at TIMESTAMPTZ,
  dead_at TIMESTAMPTZ,
  job_url TEXT NOT NULL,
  raw JSONB DEFAULT '{}'::jsonb,
  search_tsv tsvector GENERATED ALWAYS AS (
    to_tsvector(
      'simple'::regconfig,
      coalesce(title, '') || ' ' || coalesce(company, '') || ' ' || coalesce(description, '')
    )
  ) STORED,
  first_seen_at TIMESTAMPTZ DEFAULT now(),
  last_seen_at TIMESTAMPTZ DEFAULT now()
);
ALTER TABLE job_index ADD COLUMN IF NOT EXISTS source_job_id TEXT;
ALTER TABLE job_index ADD COLUMN IF NOT EXISTS country_name TEXT;
ALTER TABLE job_index ADD COLUMN IF NOT EXISTS city_name TEXT;
ALTER TABLE job_index ADD COLUMN IF NOT EXISTS role_family TEXT;
ALTER TABLE job_index ADD COLUMN IF NOT EXISTS closing_at TIMESTAMPTZ;
CREATE INDEX IF NOT EXISTS job_index_fingerprint_idx ON job_index (fingerprint);
CREATE INDEX IF NOT EXISTS job_index_fts_idx ON job_index USING gin (search_tsv);
CREATE INDEX IF NOT EXISTS job_index_active_idx
    ON job_index (country, work_mode, employment_type) WHERE dead_at IS NULL;
CREATE INDEX IF NOT EXISTS job_index_country_city_idx
    ON job_index (country, city_name) WHERE dead_at IS NULL;
CREATE INDEX IF NOT EXISTS job_index_role_family_idx
    ON job_index (role_family) WHERE dead_at IS NULL;

-- Shared company registry filled by Wikidata + GLEIF + ATS/careers discovery.
-- No static company list lives in code; every row is discovered at runtime.
CREATE TABLE IF NOT EXISTS company_registry (
  id BIGSERIAL PRIMARY KEY,
  company_name TEXT NOT NULL,
  normalized_name TEXT NOT NULL,
  country_code TEXT,
  country_name TEXT,
  city_name TEXT,
  website_url TEXT,
  career_url TEXT,
  ats_provider TEXT,
  ats_slug TEXT,
  discovery_source TEXT,
  last_crawled_at TIMESTAMPTZ,
  last_job_count INTEGER DEFAULT 0,
  created_at TIMESTAMPTZ DEFAULT now(),
  updated_at TIMESTAMPTZ DEFAULT now(),
  UNIQUE (normalized_name, country_code, city_name)
);
CREATE INDEX IF NOT EXISTS company_registry_location_idx
    ON company_registry (country_code, city_name);
CREATE INDEX IF NOT EXISTS company_registry_crawled_idx
    ON company_registry (last_crawled_at DESC NULLS LAST);

GRANT SELECT ON companies, job_index, company_registry TO app_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON companies, job_index, company_registry TO worker_role, saga_admin_role;
GRANT USAGE, SELECT ON SEQUENCE job_index_id_seq, companies_id_seq, company_registry_id_seq TO worker_role, saga_admin_role;
"""

RLS_SCHEMA_SQL = RLS_SCHEMA_SQL + "\n" + JOB_INDEX_SCHEMA_SQL


def _normalize_tenant_uuid(user_id: str) -> str:
    uid = str(user_id).strip()
    if uid.startswith("user:"):
        uid = uid[len("user:"):].strip()
    try:
        uuid.UUID(uid)
        return uid
    except (ValueError, AttributeError, TypeError):
        return str(uuid.uuid5(uuid.NAMESPACE_DNS, uid))


def _json_value(value: Any, default: Any) -> Any:
    if value is None:
        return default
    if isinstance(value, (dict, list)):
        return value
    try:
        return json.loads(value)
    except (TypeError, ValueError):
        return default


def _persona_fields(fields: dict[str, Any], *, partial: bool = False) -> dict[str, Any]:
    """Normalize Annex A1 career-persona fields shared by both stores."""
    clean: dict[str, Any] = {}
    string_fields = (
        "name",
        "seniority",
        "work_mode",
        "currency",
        "preferred_tone",
    )
    for key in string_fields:
        if key in fields:
            value = fields.get(key)
            clean[key] = str(value).strip()[:120] if value is not None else None
    for key in ("target_titles", "locations", "employment_types", "hard_exclusions"):
        if key in fields:
            value = fields.get(key)
            if not isinstance(value, list):
                raise ValueError(f"{key} must be a list")
            clean[key] = [str(item).strip()[:200] for item in value if str(item).strip()]
    if "salary_floor" in fields:
        value = fields.get("salary_floor")
        if value is None:
            clean["salary_floor"] = None
        else:
            try:
                clean["salary_floor"] = float(value)
            except (TypeError, ValueError) as exc:
                raise ValueError("salary_floor must be a number") from exc
            if clean["salary_floor"] < 0:
                raise ValueError("salary_floor must be >= 0")
    if "is_active" in fields and not partial:
        clean["is_active"] = bool(fields.get("is_active", True))
    return clean


class TenantStore:
    def __init__(self) -> None:
        self._outbox_seen: dict[str, set[str]] = {}
        self._feeds: dict[str, list[dict[str, Any]]] = {}
        self._preferences: dict[str, dict[str, Any]] = {}
        self._documents: dict[str, dict[str, dict[str, dict[str, Any]]]] = {}
        self._budget: dict[tuple[str, str, str], int] = {}
        self._ledger: list[dict[str, Any]] = []
        self._entitlements: dict[str, dict[str, Any]] = {}
        self._applications: dict[str, dict[str, dict[str, Any]]] = {}
        self._application_events: dict[str, list[dict[str, Any]]] = {}
        self._personas: dict[str, dict[str, dict[str, Any]]] = {}
        self._active_persona: dict[str, str] = {}
        self._interviews: dict[str, dict[str, dict[str, Any]]] = {}
        self._offers: dict[str, dict[str, dict[str, Any]]] = {}
        self._outreach_drafts: dict[str, dict[str, dict[str, Any]]] = {}
        self._outreach_events: dict[str, dict[str, dict[str, Any]]] = {}
        self._costs: list[dict[str, Any]] = []
        self._source_registry: dict[str, dict[str, Any]] = {}
        self._quarantine: dict[str, dict[str, Any]] = {}
        self._employer_overrides: dict[str, dict[str, Any]] = {}
        self._model_registry: dict[str, dict[str, Any]] = {}
        self._lock = threading.Lock()

    def replay_outbox(self, user_id: str, events: list[dict[str, Any]]) -> list[str]:
        acked: list[str] = []
        with self._lock:
            seen = self._outbox_seen.setdefault(user_id, set())
            for ev in events:
                eid = str(ev.get("event_id", "")).strip()
                if eid:
                    seen.add(eid)
                    if eid not in acked:
                        acked.append(eid)
        return acked

    def save_feed(self, user_id: str, listings: list[dict[str, Any]]) -> None:
        with self._lock:
            self._feeds[user_id] = list(listings)

    def get_feed(self, user_id: str) -> list[dict[str, Any]]:
        with self._lock:
            return list(self._feeds.get(user_id, []))

    def get_preferences(self, user_id: str) -> dict[str, Any]:
        with self._lock:
            return dict(self._preferences.get(user_id, {}))

    def save_preferences(self, user_id: str, preferences: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._preferences[user_id] = dict(preferences)
            return dict(self._preferences[user_id])

    def get_outbox_ids(self, user_id: str) -> list[str]:
        with self._lock:
            return sorted(self._outbox_seen.get(user_id, set()))

    def delete_user_data(self, user_id: str) -> dict[str, int]:
        """Purge every in-memory record owned by the caller."""
        with self._lock:
            feed = len(self._feeds.pop(user_id, []))
            outbox = len(self._outbox_seen.pop(user_id, set()))
            preferences = 1 if self._preferences.pop(user_id, None) is not None else 0
            documents = sum(
                len(bucket) for bucket in self._documents.pop(user_id, {}).values()
            )
            applications = len(self._applications.pop(user_id, {}))
            events = len(self._application_events.pop(user_id, []))
            personas = len(self._personas.pop(user_id, {}))
            self._active_persona.pop(user_id, None)
            interviews = len(self._interviews.pop(user_id, {}))
            offers = len(self._offers.pop(user_id, {}))
            outreach_drafts = len(self._outreach_drafts.pop(user_id, {}))
            outreach_events = len(self._outreach_events.pop(user_id, {}))
            entitlements = 1 if self._entitlements.pop(user_id, None) is not None else 0
            ledger_keys = [k for k in self._budget if k[0] == user_id]
            ledger = 0
            for key in ledger_keys:
                ledger += self._budget.pop(key)
            self._ledger = [row for row in self._ledger if row.get("user_id") != user_id]
        return {
            "feed_listings": feed,
            "outbox_events": outbox,
            "preferences": preferences,
            "documents": documents,
            "applications": applications,
            "application_events": events,
            "personas": personas,
            "interviews": interviews,
            "offers": offers,
            "outreach_drafts": outreach_drafts,
            "outreach_events": outreach_events,
            "entitlements": entitlements,
            "budget_entries": ledger,
        }


    # ------------------------------------------------------------------
    # v2.4 tenant surface (in-memory fallback: no DATABASE_URL)
    # ------------------------------------------------------------------
    def record_budget_entry(
        self,
        user_id: str,
        action: str,
        *,
        quantity: int = 1,
        period_date: date | None = None,
        metadata: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        day = period_date or schemas.current_utc_date()
        entry = {
            "entry_id": str(uuid.uuid4()),
            "user_id": user_id,
            "action": action,
            "quantity": int(quantity),
            "period_date": day.isoformat(),
            "metadata_json": dict(metadata or {}),
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        with self._lock:
            key = (user_id, action, day.isoformat())
            self._budget[key] = self._budget.get(key, 0) + int(quantity)
            self._ledger.append(entry)
        return dict(entry)

    def usage_for_day(self, user_id: str, action: str, period_date: date) -> int:
        with self._lock:
            return int(self._budget.get((user_id, action, period_date.isoformat()), 0))

    def usage_by_action(self, user_id: str, period_date: date) -> dict[str, int]:
        day = period_date.isoformat()
        with self._lock:
            return {
                action: int(count)
                for (uid, action, when), count in self._budget.items()
                if uid == user_id and when == day
            }

    def charge_quota(
        self,
        user_id: str,
        action: str,
        limit: int,
        *,
        quantity: int = 1,
        period_date: date | None = None,
        metadata: dict[str, Any] | None = None,
    ) -> tuple[int, bool]:
        """Atomic in-process check-and-charge used by the budget guard."""
        day = period_date or schemas.current_utc_date()
        with self._lock:
            key = (user_id, action, day.isoformat())
            used = int(self._budget.get(key, 0))
            if used + int(quantity) > int(limit):
                return used, False
            self._budget[key] = used + int(quantity)
            self._ledger.append(
                {
                    "entry_id": str(uuid.uuid4()),
                    "user_id": user_id,
                    "action": action,
                    "quantity": int(quantity),
                    "period_date": day.isoformat(),
                    "metadata_json": dict(metadata or {}),
                    "created_at": datetime.now(timezone.utc).isoformat(),
                }
            )
            return used + int(quantity), True

    def get_entitlement(self, user_id: str) -> dict[str, Any] | None:
        with self._lock:
            record = self._entitlements.get(user_id)
            return dict(record) if record is not None else None

    def set_entitlement(
        self,
        user_id: str,
        plan_tier: str,
        *,
        quotas: dict[str, int] | None = None,
        reset_at: str | None = None,
    ) -> dict[str, Any]:
        tier = schemas.PlanTier(plan_tier)
        now = datetime.now(timezone.utc)
        record = {
            "user_id": user_id,
            "plan_tier": tier.value,
            "quotas": dict(quotas or schemas.quotas_for_tier(tier)),
            "period_start": now.replace(hour=0, minute=0, second=0, microsecond=0).isoformat(),
            "reset_at": reset_at or schemas.next_utc_midnight(now).isoformat(),
            "updated_at": now.isoformat(),
        }
        with self._lock:
            self._entitlements[user_id] = record
        return dict(record)

    def upsert_document(
        self, user_id: str, collection: str, doc_id: str, document: dict[str, Any]
    ) -> dict[str, Any]:
        with self._lock:
            bucket = self._documents.setdefault(user_id, {}).setdefault(collection, {})
            bucket[str(doc_id)] = dict(document)
        return dict(document)

    def get_document(
        self, user_id: str, collection: str, doc_id: str
    ) -> dict[str, Any] | None:
        with self._lock:
            record = self._documents.get(user_id, {}).get(collection, {}).get(str(doc_id))
            return dict(record) if record is not None else None

    def list_documents(self, user_id: str, collection: str) -> list[dict[str, Any]]:
        with self._lock:
            bucket = self._documents.get(user_id, {}).get(collection, {})
            return [dict(record) for record in bucket.values()]

    def delete_document(self, user_id: str, collection: str, doc_id: str) -> bool:
        with self._lock:
            bucket = self._documents.get(user_id, {}).get(collection, {})
            return bucket.pop(str(doc_id), None) is not None

    def create_application(
        self,
        user_id: str,
        *,
        job_id: str | None = None,
        company: str | None = None,
        title: str | None = None,
        persona_id: str | None = None,
        stage: str = "Discovered",
        metadata: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        schemas.ApplicationStage(stage)
        now = datetime.now(timezone.utc).isoformat()
        record = {
            "application_id": str(uuid.uuid4()),
            "user_id": user_id,
            "job_id": job_id,
            "persona_id": persona_id,
            "company": company,
            "title": title,
            "stage": stage,
            "metadata_json": dict(metadata or {}),
            "created_at": now,
            "updated_at": now,
        }
        with self._lock:
            self._applications.setdefault(user_id, {})[record["application_id"]] = record
            self._application_events.setdefault(user_id, [])
        return dict(record)

    def get_application(self, user_id: str, application_id: str) -> dict[str, Any] | None:
        with self._lock:
            record = self._applications.get(user_id, {}).get(str(application_id))
            return dict(record) if record is not None else None

    def list_applications(self, user_id: str) -> list[dict[str, Any]]:
        with self._lock:
            return [dict(r) for r in self._applications.get(user_id, {}).values()]

    def update_application_stage(
        self,
        user_id: str,
        application_id: str,
        to_stage: str,
        *,
        actor: str = "user",
        metadata: dict[str, Any] | None = None,
    ) -> dict[str, Any] | None:
        with self._lock:
            record = self._applications.get(user_id, {}).get(str(application_id))
            if record is None:
                return None
            target = schemas.validate_stage_transition(record["stage"], to_stage)
            now = datetime.now(timezone.utc).isoformat()
            event = {
                "event_id": str(uuid.uuid4()),
                "application_id": record["application_id"],
                "user_id": user_id,
                "from_stage": record["stage"],
                "to_stage": target.value,
                "actor": actor,
                "metadata_json": dict(metadata or {}),
                "created_at": now,
            }
            record["stage"] = target.value
            record["updated_at"] = now
            self._application_events.setdefault(user_id, []).append(event)
            return dict(record)

    def list_application_events(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        with self._lock:
            return [
                dict(event)
                for event in self._application_events.get(user_id, [])
                if event.get("application_id") == str(application_id)
            ]

    # -- career personas ---------------------------------------------------
    def list_personas(self, user_id: str) -> list[dict[str, Any]]:
        active = self._active_persona.get(user_id)
        with self._lock:
            return [
                {**dict(record), "is_active": record["persona_id"] == active}
                for record in self._personas.get(user_id, {}).values()
            ]

    def get_persona(self, user_id: str, persona_id: str) -> dict[str, Any] | None:
        with self._lock:
            record = self._personas.get(user_id, {}).get(str(persona_id))
            if record is None:
                return None
            return {**dict(record), "is_active": self._active_persona.get(user_id) == str(persona_id)}

    def create_persona(self, user_id: str, fields: dict[str, Any]) -> dict[str, Any]:
        clean = _persona_fields(fields)
        if not clean.get("name"):
            raise ValueError("name is required")
        now = datetime.now(timezone.utc).isoformat()
        record = {
            "persona_id": str(uuid.uuid4()),
            "user_id": user_id,
            **clean,
            "created_at": now,
            "updated_at": now,
        }
        with self._lock:
            bucket = self._personas.setdefault(user_id, {})
            record["is_active"] = not bucket
            if not bucket:
                self._active_persona[user_id] = record["persona_id"]
            bucket[record["persona_id"]] = record
            return dict(record)

    def update_persona(
        self, user_id: str, persona_id: str, patch: dict[str, Any]
    ) -> dict[str, Any] | None:
        clean = _persona_fields(patch, partial=True)
        with self._lock:
            bucket = self._personas.get(user_id, {})
            record = bucket.get(str(persona_id))
            if record is None:
                return None
            record.update(clean)
            record["updated_at"] = datetime.now(timezone.utc).isoformat()
            return {**dict(record), "is_active": self._active_persona.get(user_id) == str(persona_id)}

    def activate_persona(self, user_id: str, persona_id: str) -> dict[str, Any] | None:
        with self._lock:
            bucket = self._personas.get(user_id, {})
            record = bucket.get(str(persona_id))
            if record is None:
                return None
            self._active_persona[user_id] = str(persona_id)
            record["updated_at"] = datetime.now(timezone.utc).isoformat()
            return {**dict(record), "is_active": True}

    def delete_persona(self, user_id: str, persona_id: str) -> bool:
        with self._lock:
            bucket = self._personas.get(user_id, {})
            record = bucket.pop(str(persona_id), None)
            if record is None:
                return False
            if self._active_persona.get(user_id) == str(persona_id):
                self._active_persona[user_id] = next(iter(bucket), None)
            return True

    # -- War Room interviews, offers and outreach --------------------------
    def create_interview(
        self, user_id: str, application_id: str, fields: dict[str, Any]
    ) -> dict[str, Any]:
        now = datetime.now(timezone.utc).isoformat()
        record = {
            "interview_id": str(uuid.uuid4()),
            "user_id": user_id,
            "application_id": str(application_id),
            "round_name": str(fields.get("round_name") or "").strip()[:200],
            "scheduled_at": fields.get("scheduled_at"),
            "payload_json": dict(fields.get("payload") or {}),
            "created_at": now,
            "updated_at": now,
        }
        if not record["round_name"]:
            raise ValueError("round_name is required")
        with self._lock:
            self._interviews.setdefault(user_id, {})[record["interview_id"]] = record
        return dict(record)

    def update_interview(
        self, user_id: str, application_id: str, interview_id: str, patch: dict[str, Any]
    ) -> dict[str, Any] | None:
        with self._lock:
            record = self._interviews.get(user_id, {}).get(str(interview_id))
            if record is None or record.get("application_id") != str(application_id):
                return None
            if "round_name" in patch:
                name = str(patch.get("round_name") or "").strip()[:200]
                if not name:
                    raise ValueError("round_name must not be empty")
                record["round_name"] = name
            if "scheduled_at" in patch:
                record["scheduled_at"] = patch.get("scheduled_at")
            if isinstance(patch.get("payload"), dict):
                record["payload_json"].update(patch["payload"])
            record["updated_at"] = datetime.now(timezone.utc).isoformat()
            return dict(record)

    def list_interviews(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        with self._lock:
            return [
                dict(record)
                for record in self._interviews.get(user_id, {}).values()
                if record.get("application_id") == str(application_id)
            ]

    def get_interview(
        self, user_id: str, application_id: str, interview_id: str
    ) -> dict[str, Any] | None:
        with self._lock:
            record = self._interviews.get(user_id, {}).get(str(interview_id))
            if record is None or record.get("application_id") != str(application_id):
                return None
            return dict(record)

    def delete_interview(
        self, user_id: str, application_id: str, interview_id: str
    ) -> bool:
        with self._lock:
            record = self._interviews.get(user_id, {}).get(str(interview_id))
            if record is None or record.get("application_id") != str(application_id):
                return False
            del self._interviews[user_id][str(interview_id)]
            return True

    def create_offer(
        self, user_id: str, application_id: str, fields: dict[str, Any]
    ) -> dict[str, Any]:
        record = {
            "offer_id": str(uuid.uuid4()),
            "user_id": user_id,
            "application_id": str(application_id),
            "compensation_json": dict(fields.get("compensation") or {}),
            "payload_json": dict(fields.get("payload") or {}),
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        with self._lock:
            self._offers.setdefault(user_id, {})[record["offer_id"]] = record
        return dict(record)

    def list_offers(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        with self._lock:
            return [
                dict(record)
                for record in self._offers.get(user_id, {}).values()
                if record.get("application_id") == str(application_id)
            ]

    def get_offer(
        self, user_id: str, application_id: str, offer_id: str
    ) -> dict[str, Any] | None:
        with self._lock:
            record = self._offers.get(user_id, {}).get(str(offer_id))
            if record is None or record.get("application_id") != str(application_id):
                return None
            return dict(record)

    def update_offer(
        self, user_id: str, application_id: str, offer_id: str, patch: dict[str, Any]
    ) -> dict[str, Any] | None:
        with self._lock:
            record = self._offers.get(user_id, {}).get(str(offer_id))
            if record is None or record.get("application_id") != str(application_id):
                return None
            if isinstance(patch.get("compensation"), dict):
                record["compensation_json"] = dict(patch["compensation"])
            if isinstance(patch.get("payload"), dict):
                record["payload_json"] = {**dict(record.get("payload_json") or {}), **patch["payload"]}
            return dict(record)

    def delete_offer(
        self, user_id: str, application_id: str, offer_id: str
    ) -> bool:
        with self._lock:
            record = self._offers.get(user_id, {}).get(str(offer_id))
            if record is None or record.get("application_id") != str(application_id):
                return False
            del self._offers[user_id][str(offer_id)]
            return True

    def create_outreach_draft(
        self, user_id: str, application_id: str, fields: dict[str, Any]
    ) -> dict[str, Any]:
        content = str(fields.get("content") or "").strip()
        if not content:
            raise ValueError("content is required")
        record = {
            "draft_id": str(uuid.uuid4()),
            "user_id": user_id,
            "application_id": str(application_id),
            "content": content[:20000],
            "payload_json": dict(fields.get("payload") or {}),
            "status": str(fields.get("status") or "draft")[:32],
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        with self._lock:
            self._outreach_drafts.setdefault(user_id, {})[record["draft_id"]] = record
        return dict(record)

    def update_outreach_draft(
        self, user_id: str, application_id: str, draft_id: str, patch: dict[str, Any]
    ) -> dict[str, Any] | None:
        with self._lock:
            record = self._outreach_drafts.get(user_id, {}).get(str(draft_id))
            if record is None or record.get("application_id") != str(application_id):
                return None
            if "content" in patch:
                content = str(patch.get("content") or "").strip()
                if not content:
                    raise ValueError("content must not be empty")
                record["content"] = content[:20000]
            if "status" in patch:
                record["status"] = str(patch.get("status") or "draft")[:32]
            if isinstance(patch.get("payload"), dict):
                record["payload_json"].update(patch["payload"])
            return dict(record)

    def list_outreach_drafts(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        with self._lock:
            return [
                dict(record)
                for record in self._outreach_drafts.get(user_id, {}).values()
                if record.get("application_id") == str(application_id)
            ]

    def get_outreach_draft(
        self, user_id: str, application_id: str, draft_id: str
    ) -> dict[str, Any] | None:
        with self._lock:
            record = self._outreach_drafts.get(user_id, {}).get(str(draft_id))
            if record is None or record.get("application_id") != str(application_id):
                return None
            return dict(record)

    def delete_outreach_draft(
        self, user_id: str, application_id: str, draft_id: str
    ) -> bool:
        with self._lock:
            record = self._outreach_drafts.get(user_id, {}).get(str(draft_id))
            if record is None or record.get("application_id") != str(application_id):
                return False
            del self._outreach_drafts[user_id][str(draft_id)]
            return True

    def record_outreach_event(
        self, user_id: str, application_id: str, fields: dict[str, Any]
    ) -> dict[str, Any]:
        draft_id = str(fields.get("draft_id") or "").strip()
        with self._lock:
            draft = self._outreach_drafts.get(user_id, {}).get(draft_id)
            if draft is None or draft.get("application_id") != str(application_id):
                raise ValueError("draft_id does not belong to this application")
            event_type = str(fields.get("event_type") or "").strip()[:64]
            if not event_type:
                raise ValueError("event_type is required")
            record = {
                "event_id": str(uuid.uuid4()),
                "user_id": user_id,
                "application_id": str(application_id),
                "draft_id": draft_id,
                "event_type": event_type,
                "payload_json": dict(fields.get("payload") or {}),
                "created_at": datetime.now(timezone.utc).isoformat(),
            }
            self._outreach_events.setdefault(user_id, {})[record["event_id"]] = record
            return dict(record)

    def list_outreach_events(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        with self._lock:
            return [
                dict(record)
                for record in self._outreach_events.get(user_id, {}).values()
                if record.get("application_id") == str(application_id)
            ]

    def put_source_entry(self, entry: dict[str, Any]) -> dict[str, Any]:
        source_id = str(entry.get("source_id") or "").strip()
        if not source_id:
            raise ValueError("source_id is required")
        with self._lock:
            existing = dict(self._source_registry.get(source_id, {}))
            existing.update(entry)
            self._source_registry[source_id] = existing
            return dict(existing)

    def list_source_entries(self) -> list[dict[str, Any]]:
        with self._lock:
            return [dict(v) for v in self._source_registry.values()]

    def update_source_entry(self, source_id: str, patch: dict[str, Any]) -> dict[str, Any] | None:
        with self._lock:
            existing = self._source_registry.get(str(source_id))
            if existing is None:
                return None
            existing.update(patch)
            return dict(existing)

    def add_quarantine(self, entry: dict[str, Any]) -> dict[str, Any]:
        record = {
            "quarantine_id": str(entry.get("quarantine_id") or uuid.uuid4()),
            "source_id": str(entry.get("source_id") or ""),
            "reason": str(entry.get("reason") or "unspecified"),
            "payload_json": dict(entry.get("payload_json") or {}),
            "status": "open",
            "resolved_at": None,
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        with self._lock:
            self._quarantine[record["quarantine_id"]] = record
        return dict(record)

    def list_quarantine(self, *, status: str = "open") -> list[dict[str, Any]]:
        with self._lock:
            return [
                dict(record)
                for record in self._quarantine.values()
                if status in {"all", record["status"]}
            ]

    def resolve_quarantine(
        self, quarantine_id: str, resolution: str, *, note: str = ""
    ) -> dict[str, Any] | None:
        if resolution not in {"accepted", "rejected"}:
            raise ValueError("resolution must be accepted or rejected")
        with self._lock:
            record = self._quarantine.get(str(quarantine_id))
            if record is None:
                return None
            record["status"] = resolution
            record["resolved_at"] = datetime.now(timezone.utc).isoformat()
            if note:
                record["payload_json"] = {**record["payload_json"], "resolution_note": note}
            return dict(record)

    def record_employer_override(self, employer_id: str, override: dict[str, Any]) -> dict[str, Any]:
        record = {
            "employer_id": str(employer_id),
            "override_json": dict(override),
            "updated_at": datetime.now(timezone.utc).isoformat(),
        }
        with self._lock:
            self._employer_overrides[str(employer_id)] = record
        return dict(record)

    def list_employer_overrides(self) -> list[dict[str, Any]]:
        with self._lock:
            return [dict(v) for v in self._employer_overrides.values()]

    def add_model_registry_entry(self, entry: dict[str, Any]) -> dict[str, Any]:
        record = {
            "model_id": str(entry.get("model_id") or ""),
            "version": str(entry.get("version") or ""),
            "ndcg10": float(entry.get("ndcg10") or 0.0),
            "active": bool(entry.get("active") or False),
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        if not record["model_id"]:
            raise ValueError("model_id is required")
        with self._lock:
            self._model_registry[record["model_id"]] = record
            if record["active"]:
                for other in self._model_registry.values():
                    if other["model_id"] != record["model_id"]:
                        other["active"] = False
        return dict(record)

    def list_model_registry_entries(self) -> list[dict[str, Any]]:
        with self._lock:
            return [dict(v) for v in self._model_registry.values()]

    def activate_model(self, model_id: str) -> dict[str, Any] | None:
        with self._lock:
            record = self._model_registry.get(str(model_id))
            if record is None:
                return None
            for other in self._model_registry.values():
                other["active"] = other["model_id"] == str(model_id)
            return dict(record)

    def record_cost(
        self, usd: float, *, action: str = "llm", user_id: str | None = None
    ) -> dict[str, Any]:
        record = {
            "cost_id": str(uuid.uuid4()),
            "user_id": user_id,
            "action": str(action),
            "usd": round(float(usd), 6),
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        with self._lock:
            self._costs.append(record)
        return dict(record)

    def monthly_cost_total(self) -> float:
        now = datetime.now(timezone.utc)
        prefix = now.strftime("%Y-%m")
        with self._lock:
            total = sum(
                float(record["usd"])
                for record in self._costs
                if str(record["created_at"]).startswith(prefix)
            )
        return round(total, 6)

    def cost_summary(self) -> dict[str, Any]:
        now = datetime.now(timezone.utc)
        prefix = now.strftime("%Y-%m")
        with self._lock:
            records = [dict(r) for r in self._costs if str(r["created_at"]).startswith(prefix)]
        by_action: dict[str, float] = {}
        for record in records:
            by_action[record["action"]] = round(
                by_action.get(record["action"], 0.0) + float(record["usd"]), 6
            )
        return {
            "period": prefix,
            "total_usd": round(sum(float(r["usd"]) for r in records), 6),
            "by_action": by_action,
            "entries": len(records),
        }


class PostgresTenantStore:
    def __init__(self, dsn: str) -> None:
        self.dsn = dsn.strip()

    def init_schema(self) -> None:
        import psycopg

        with psycopg.connect(self.dsn) as conn:
            with conn.transaction():
                conn.execute(RLS_SCHEMA_SQL)

    def _scoped_conn(self, user_id: str):
        import psycopg

        conn = psycopg.connect(self.dsn)
        normalized = _normalize_tenant_uuid(user_id)
        # Set the session-scoped tenant GUC outside any transaction so the
        # caller's `with conn.transaction()` commits real work, not just a
        # savepoint in an implicit transaction that rolls back on close.
        conn.autocommit = True
        conn.execute("SELECT set_config('app.current_user_id', %s, false)", (normalized,))
        conn.autocommit = False
        return conn

    def replay_outbox(self, user_id: str, events: list[dict[str, Any]]) -> list[str]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        acked: list[str] = []
        try:
            with conn.transaction():
                for ev in events:
                    eid = str(ev.get("event_id", "")).strip()
                    if not eid:
                        continue
                    conn.execute(
                        "INSERT INTO outbox_events (event_id, user_id, type, job_id, reason, created_at) "
                        "VALUES (%s, %s, %s, %s, %s, %s) ON CONFLICT (event_id) DO NOTHING",
                        (
                            eid,
                            normalized,
                            str(ev.get("type", "")),
                            str(ev.get("job_id", "")),
                            ev.get("reason"),
                            int(ev.get("created_at", time.time())),
                        ),
                    )
                    if eid not in acked:
                        acked.append(eid)
            return acked
        finally:
            conn.close()

    def save_feed(self, user_id: str, listings: list[dict[str, Any]]) -> None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO tenant_feeds (user_id, listings_json, updated_at) "
                    "VALUES (%s, %s, now()) "
                    "ON CONFLICT (user_id) DO UPDATE SET listings_json = EXCLUDED.listings_json, "
                    "updated_at = now()",
                    (normalized, json.dumps(listings)),
                )
        finally:
            conn.close()

    def get_feed(self, user_id: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT listings_json FROM tenant_feeds WHERE user_id = %s",
                    (normalized,),
                ).fetchone()
            if row is None or row[0] is None:
                return []
            value = row[0]
            if isinstance(value, str):
                import json as _json

                value = _json.loads(value)
            return list(value)
        finally:
            conn.close()

    def get_preferences(self, user_id: str) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT preferences_json FROM user_preferences WHERE user_id = %s",
                    (normalized,),
                ).fetchone()
            if row is None or row[0] is None:
                return {}
            value = row[0]
            if isinstance(value, str):
                value = json.loads(value)
            return dict(value)
        finally:
            conn.close()

    def save_preferences(self, user_id: str, preferences: dict[str, Any]) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO user_preferences (user_id, preferences_json, updated_at) "
                    "VALUES (%s, %s, now()) "
                    "ON CONFLICT (user_id) DO UPDATE SET preferences_json = EXCLUDED.preferences_json, "
                    "updated_at = now()",
                    (normalized, json.dumps(preferences)),
                )
            return dict(preferences)
        finally:
            conn.close()

    def get_outbox_ids(self, user_id: str) -> list[str]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT event_id FROM outbox_events WHERE user_id = %s ORDER BY created_at",
                    (normalized,),
                ).fetchall()
            return [str(row[0]) for row in rows]
        finally:
            conn.close()

    def delete_user_data(self, user_id: str) -> dict[str, int]:
        """Delete every tenant-scoped row for the caller inside one transaction."""
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        counts: dict[str, int] = {}
        try:
            with conn.transaction():
                for table in (
                    "application_events",
                    "applications",
                    "career_personas",
                    "budget_ledger",
                    "consent_records",
                    "fractional_engagements",
                    "capacity_allocations",
                    "person_identity_clusters",
                    "tenant_documents",
                    "job_versions",
                    "job_trust_assessments",
                    "job_duplicate_clusters",
                    "outreach_events",
                    "outreach_drafts",
                    "interviews",
                    "offers",
                    "conflict_assessments",
                    "audit_events",
                    "deletion_requests",
                    "entitlements",
                    "profile_versions",
                    "outbox_events",
                    "jobs",
                    "master_profiles",
                    "tenant_feeds",
                    "user_preferences",
                ):
                    result = conn.execute(
                        f"DELETE FROM {table} WHERE user_id = %s", (normalized,)
                    )
                    counts[table] = max(0, result.rowcount or 0)
            return counts
        finally:
            conn.close()


    # ------------------------------------------------------------------
    # v2.4 tenant surface (Postgres, forced RLS)
    # ------------------------------------------------------------------
    def _admin_conn(self):
        import psycopg

        return psycopg.connect(self.dsn)

    def charge_quota(
        self,
        user_id: str,
        action: str,
        limit: int,
        *,
        quantity: int = 1,
        period_date: date | None = None,
        metadata: dict[str, Any] | None = None,
    ) -> tuple[int, bool]:
        """Atomic check-and-charge with a tenant advisory lock (no overspend)."""
        normalized = _normalize_tenant_uuid(user_id)
        day = period_date or schemas.current_utc_date()
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "SELECT pg_advisory_xact_lock(hashtextextended(%s, 0))",
                    (f"budget:{normalized}:{action}:{day.isoformat()}",),
                )
                used = int(
                    conn.execute(
                        "SELECT COALESCE(SUM(quantity), 0) FROM budget_ledger "
                        "WHERE user_id = %s AND action = %s AND period_date = %s",
                        (normalized, action, day),
                    ).fetchone()[0]
                )
                if used + quantity > int(limit):
                    return used, False
                conn.execute(
                    "INSERT INTO budget_ledger "
                    "(entry_id, user_id, action, quantity, period_date, metadata_json) "
                    "VALUES (%s, %s, %s, %s, %s, %s)",
                    (
                        str(uuid.uuid4()),
                        normalized,
                        action,
                        int(quantity),
                        day,
                        json.dumps(metadata or {}),
                    ),
                )
                return used + quantity, True
        finally:
            conn.close()

    def record_budget_entry(
        self,
        user_id: str,
        action: str,
        *,
        quantity: int = 1,
        period_date: date | None = None,
        metadata: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        day = period_date or schemas.current_utc_date()
        entry_id = str(uuid.uuid4())
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO budget_ledger "
                    "(entry_id, user_id, action, quantity, period_date, metadata_json) "
                    "VALUES (%s, %s, %s, %s, %s, %s)",
                    (entry_id, normalized, action, int(quantity), day, json.dumps(metadata or {})),
                )
            return {
                "entry_id": entry_id,
                "user_id": user_id,
                "action": action,
                "quantity": int(quantity),
                "period_date": day.isoformat(),
            }
        finally:
            conn.close()

    def usage_for_day(self, user_id: str, action: str, period_date: date) -> int:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT COALESCE(SUM(quantity), 0) FROM budget_ledger "
                    "WHERE user_id = %s AND action = %s AND period_date = %s",
                    (normalized, action, period_date),
                ).fetchone()
            return int(row[0]) if row else 0
        finally:
            conn.close()

    def usage_by_action(self, user_id: str, period_date: date) -> dict[str, int]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT action, COALESCE(SUM(quantity), 0) FROM budget_ledger "
                    "WHERE user_id = %s AND period_date = %s GROUP BY action",
                    (normalized, period_date),
                ).fetchall()
            return {str(row[0]): int(row[1]) for row in rows}
        finally:
            conn.close()

    def get_entitlement(self, user_id: str) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT plan_tier, quotas_json, period_start, reset_at, updated_at "
                    "FROM entitlements WHERE user_id = %s",
                    (normalized,),
                ).fetchone()
            if row is None:
                return None
            return {
                "user_id": normalized,
                "plan_tier": row[0],
                "quotas": row[1] if isinstance(row[1], dict) else json.loads(row[1] or "{}"),
                "period_start": row[2].isoformat() if row[2] else None,
                "reset_at": row[3].isoformat() if row[3] else None,
                "updated_at": row[4].isoformat() if row[4] else None,
            }
        finally:
            conn.close()

    def set_entitlement(
        self,
        user_id: str,
        plan_tier: str,
        *,
        quotas: dict[str, int] | None = None,
        reset_at: str | None = None,
    ) -> dict[str, Any]:
        tier = schemas.PlanTier(plan_tier)
        normalized = _normalize_tenant_uuid(user_id)
        quota_map = dict(quotas or schemas.quotas_for_tier(tier))
        now = datetime.now(timezone.utc)
        reset = reset_at or schemas.next_utc_midnight(now).isoformat()
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO entitlements "
                    "(user_id, plan_tier, quotas_json, period_start, reset_at, updated_at) "
                    "VALUES (%s, %s, %s, %s, %s, now()) "
                    "ON CONFLICT (user_id) DO UPDATE SET plan_tier = EXCLUDED.plan_tier, "
                    "quotas_json = EXCLUDED.quotas_json, reset_at = EXCLUDED.reset_at, "
                    "updated_at = now()",
                    (
                        normalized,
                        tier.value,
                        json.dumps(quota_map),
                        now.replace(hour=0, minute=0, second=0, microsecond=0),
                        reset,
                    ),
                )
        finally:
            conn.close()
        return {
            "user_id": normalized,
            "plan_tier": tier.value,
            "quotas": quota_map,
            "reset_at": reset,
        }

    def upsert_document(
        self, user_id: str, collection: str, doc_id: str, document: dict[str, Any]
    ) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO tenant_documents (user_id, collection, doc_id, doc_json) "
                    "VALUES (%s, %s, %s, %s) "
                    "ON CONFLICT (user_id, collection, doc_id) DO UPDATE "
                    "SET doc_json = EXCLUDED.doc_json, updated_at = now()",
                    (normalized, str(collection), str(doc_id), json.dumps(document)),
                )
            return dict(document)
        finally:
            conn.close()

    def get_document(
        self, user_id: str, collection: str, doc_id: str
    ) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT doc_json FROM tenant_documents "
                    "WHERE user_id = %s AND collection = %s AND doc_id = %s",
                    (normalized, str(collection), str(doc_id)),
                ).fetchone()
            if row is None:
                return None
            value = row[0]
            return dict(value) if isinstance(value, dict) else json.loads(value or "{}")
        finally:
            conn.close()

    def list_documents(self, user_id: str, collection: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT doc_json FROM tenant_documents "
                    "WHERE user_id = %s AND collection = %s ORDER BY created_at",
                    (normalized, str(collection)),
                ).fetchall()
            result = []
            for row in rows:
                value = row[0]
                result.append(dict(value) if isinstance(value, dict) else json.loads(value or "{}"))
            return result
        finally:
            conn.close()

    def delete_document(self, user_id: str, collection: str, doc_id: str) -> bool:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                result = conn.execute(
                    "DELETE FROM tenant_documents "
                    "WHERE user_id = %s AND collection = %s AND doc_id = %s",
                    (normalized, str(collection), str(doc_id)),
                )
            return bool(result.rowcount)
        finally:
            conn.close()

    def create_application(
        self,
        user_id: str,
        *,
        job_id: str | None = None,
        company: str | None = None,
        title: str | None = None,
        persona_id: str | None = None,
        stage: str = "Discovered",
        metadata: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        schemas.ApplicationStage(stage)
        normalized = _normalize_tenant_uuid(user_id)
        application_id = str(uuid.uuid4())
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO applications "
                    "(application_id, user_id, job_id, persona_id, company, title, stage, metadata_json) "
                    "VALUES (%s, %s, %s, %s, %s, %s, %s, %s)",
                    (
                        application_id,
                        normalized,
                        job_id,
                        persona_id,
                        company,
                        title,
                        stage,
                        json.dumps(metadata or {}),
                    ),
                )
        finally:
            conn.close()
        return {
            "application_id": application_id,
            "user_id": normalized,
            "job_id": job_id,
            "persona_id": persona_id,
            "company": company,
            "title": title,
            "stage": stage,
            "metadata_json": dict(metadata or {}),
        }

    def get_application(self, user_id: str, application_id: str) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT application_id, job_id, persona_id, company, title, stage, "
                    "metadata_json FROM applications WHERE user_id = %s AND application_id = %s",
                    (normalized, str(application_id)),
                ).fetchone()
            if row is None:
                return None
            return {
                "application_id": str(row[0]),
                "job_id": row[1],
                "persona_id": str(row[2]) if row[2] else None,
                "company": row[3],
                "title": row[4],
                "stage": row[5],
                "metadata_json": row[6] if isinstance(row[6], dict) else json.loads(row[6] or "{}"),
            }
        finally:
            conn.close()

    def list_applications(self, user_id: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT application_id, job_id, persona_id, company, title, stage "
                    "FROM applications WHERE user_id = %s ORDER BY created_at",
                    (normalized,),
                ).fetchall()
            return [
                {
                    "application_id": str(row[0]),
                    "job_id": row[1],
                    "persona_id": str(row[2]) if row[2] else None,
                    "company": row[3],
                    "title": row[4],
                    "stage": row[5],
                }
                for row in rows
            ]
        finally:
            conn.close()

    def update_application_stage(
        self,
        user_id: str,
        application_id: str,
        to_stage: str,
        *,
        actor: str = "user",
        metadata: dict[str, Any] | None = None,
    ) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT stage FROM applications "
                    "WHERE user_id = %s AND application_id = %s FOR UPDATE",
                    (normalized, str(application_id)),
                ).fetchone()
                if row is None:
                    return None
                target = schemas.validate_stage_transition(row[0], to_stage)
                conn.execute(
                    "INSERT INTO application_events "
                    "(event_id, application_id, user_id, from_stage, to_stage, actor, metadata_json) "
                    "VALUES (%s, %s, %s, %s, %s, %s, %s)",
                    (
                        str(uuid.uuid4()),
                        str(application_id),
                        normalized,
                        row[0],
                        target.value,
                        actor,
                        json.dumps(metadata or {}),
                    ),
                )
                conn.execute(
                    "UPDATE applications SET stage = %s, updated_at = now() "
                    "WHERE user_id = %s AND application_id = %s",
                    (target.value, normalized, str(application_id)),
                )
            return {"application_id": str(application_id), "stage": target.value}
        finally:
            conn.close()

    def list_application_events(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT event_id, from_stage, to_stage, actor, created_at "
                    "FROM application_events WHERE user_id = %s AND application_id = %s "
                    "ORDER BY created_at",
                    (normalized, str(application_id)),
                ).fetchall()
            return [
                {
                    "event_id": str(row[0]),
                    "from_stage": row[1],
                    "to_stage": row[2],
                    "actor": row[3],
                    "created_at": row[4].isoformat() if row[4] else None,
                }
                for row in rows
            ]
        finally:
            conn.close()

    # -- career personas ---------------------------------------------------
    _PERSONA_COLUMNS = (
        "persona_id, name, target_titles, seniority, locations, work_mode, "
        "employment_types, salary_floor, currency, hard_exclusions, "
        "preferred_tone, is_active, created_at, updated_at"
    )

    @staticmethod
    def _persona_row(row: Any) -> dict[str, Any]:
        return {
            "persona_id": str(row[0]),
            "name": row[1],
            "target_titles": _json_value(row[2], []),
            "seniority": row[3],
            "locations": _json_value(row[4], []),
            "work_mode": row[5],
            "employment_types": _json_value(row[6], []),
            "salary_floor": float(row[7]) if row[7] is not None else None,
            "currency": row[8],
            "hard_exclusions": _json_value(row[9], []),
            "preferred_tone": row[10],
            "is_active": bool(row[11]),
            "created_at": row[12].isoformat() if row[12] else None,
            "updated_at": row[13].isoformat() if row[13] else None,
        }

    def list_personas(self, user_id: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    f"SELECT {self._PERSONA_COLUMNS} FROM career_personas "
                    "WHERE user_id = %s AND soft_deleted_at IS NULL ORDER BY created_at",
                    (normalized,),
                ).fetchall()
            return [self._persona_row(row) for row in rows]
        finally:
            conn.close()

    def get_persona(self, user_id: str, persona_id: str) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    f"SELECT {self._PERSONA_COLUMNS} FROM career_personas "
                    "WHERE user_id = %s AND persona_id = %s AND soft_deleted_at IS NULL",
                    (normalized, str(persona_id)),
                ).fetchone()
            return self._persona_row(row) if row is not None else None
        finally:
            conn.close()

    def create_persona(self, user_id: str, fields: dict[str, Any]) -> dict[str, Any]:
        clean = _persona_fields(fields)
        if not clean.get("name"):
            raise ValueError("name is required")
        normalized = _normalize_tenant_uuid(user_id)
        persona_id = str(uuid.uuid4())
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                active = conn.execute(
                    "SELECT 1 FROM career_personas WHERE user_id = %s AND is_active "
                    "AND soft_deleted_at IS NULL LIMIT 1",
                    (normalized,),
                ).fetchone()
                conn.execute(
                    "INSERT INTO career_personas "
                    "(persona_id, user_id, name, target_titles, seniority, locations, "
                    "work_mode, employment_types, salary_floor, currency, hard_exclusions, "
                    "preferred_tone, is_active) "
                    "VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)",
                    (
                        persona_id,
                        normalized,
                        clean["name"],
                        json.dumps(clean.get("target_titles", [])),
                        clean.get("seniority"),
                        json.dumps(clean.get("locations", [])),
                        clean.get("work_mode"),
                        json.dumps(clean.get("employment_types", [])),
                        clean.get("salary_floor"),
                        clean.get("currency"),
                        json.dumps(clean.get("hard_exclusions", [])),
                        clean.get("preferred_tone"),
                        active is None,
                    ),
                )
        finally:
            conn.close()
        record = self.get_persona(user_id, persona_id)
        assert record is not None
        return record

    def update_persona(
        self, user_id: str, persona_id: str, patch: dict[str, Any]
    ) -> dict[str, Any] | None:
        clean = _persona_fields(patch, partial=True)
        if "name" in clean and not clean["name"]:
            raise ValueError("name must not be empty")
        if not clean:
            return self.get_persona(user_id, persona_id)
        normalized = _normalize_tenant_uuid(user_id)
        assignments = []
        values: list[Any] = []
        json_columns = {"target_titles", "locations", "employment_types", "hard_exclusions"}
        for key, value in clean.items():
            assignments.append(f"{key} = %s")
            values.append(json.dumps(value) if key in json_columns else value)
        assignments.append("updated_at = now()")
        values.extend([normalized, str(persona_id)])
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                result = conn.execute(
                    f"UPDATE career_personas SET {', '.join(assignments)} "
                    "WHERE user_id = %s AND persona_id = %s AND soft_deleted_at IS NULL",
                    tuple(values),
                )
                updated = bool(result.rowcount)
            return self.get_persona(user_id, persona_id) if updated else None
        finally:
            conn.close()

    def activate_persona(self, user_id: str, persona_id: str) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT 1 FROM career_personas WHERE user_id = %s AND persona_id = %s "
                    "AND soft_deleted_at IS NULL",
                    (normalized, str(persona_id)),
                ).fetchone()
                if row is None:
                    return None
                conn.execute(
                    "UPDATE career_personas SET is_active = FALSE, updated_at = now() "
                    "WHERE user_id = %s AND is_active",
                    (normalized,),
                )
                conn.execute(
                    "UPDATE career_personas SET is_active = TRUE, updated_at = now() "
                    "WHERE user_id = %s AND persona_id = %s",
                    (normalized, str(persona_id)),
                )
            return self.get_persona(user_id, persona_id)
        finally:
            conn.close()

    def delete_persona(self, user_id: str, persona_id: str) -> bool:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                result = conn.execute(
                    "UPDATE career_personas SET soft_deleted_at = now(), is_active = FALSE, "
                    "updated_at = now() WHERE user_id = %s AND persona_id = %s "
                    "AND soft_deleted_at IS NULL",
                    (normalized, str(persona_id)),
                )
            return bool(result.rowcount)
        finally:
            conn.close()

    # -- War Room interviews, offers and outreach --------------------------
    def create_interview(
        self, user_id: str, application_id: str, fields: dict[str, Any]
    ) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        interview_id = str(uuid.uuid4())
        round_name = str(fields.get("round_name") or "").strip()[:200]
        if not round_name:
            raise ValueError("round_name is required")
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO interviews "
                    "(interview_id, user_id, application_id, round_name, scheduled_at, payload_json) "
                    "VALUES (%s, %s, %s, %s, %s, %s)",
                    (
                        interview_id,
                        normalized,
                        str(application_id),
                        round_name,
                        fields.get("scheduled_at"),
                        json.dumps(fields.get("payload") or {}),
                    ),
                )
        finally:
            conn.close()
        return {
            "interview_id": interview_id,
            "application_id": str(application_id),
            "round_name": round_name,
            "scheduled_at": fields.get("scheduled_at"),
            "payload_json": dict(fields.get("payload") or {}),
        }

    def update_interview(
        self, user_id: str, application_id: str, interview_id: str, patch: dict[str, Any]
    ) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        assignments = []
        values: list[Any] = []
        if "round_name" in patch:
            round_name = str(patch.get("round_name") or "").strip()[:200]
            if not round_name:
                raise ValueError("round_name must not be empty")
            assignments.append("round_name = %s")
            values.append(round_name)
        if "scheduled_at" in patch:
            assignments.append("scheduled_at = %s")
            values.append(patch.get("scheduled_at"))
        if isinstance(patch.get("payload"), dict):
            assignments.append("payload_json = payload_json || %s::jsonb")
            values.append(json.dumps(patch["payload"]))
        if not assignments:
            return None
        values.extend([normalized, str(application_id), str(interview_id)])
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    f"UPDATE interviews SET {', '.join(assignments)} "
                    "WHERE user_id = %s AND application_id = %s AND interview_id = %s "
                    "RETURNING interview_id, round_name, scheduled_at, payload_json",
                    tuple(values),
                ).fetchone()
            if row is None:
                return None
            return {
                "interview_id": str(row[0]),
                "application_id": str(application_id),
                "round_name": row[1],
                "scheduled_at": row[2].isoformat() if row[2] else None,
                "payload_json": _json_value(row[3], {}),
            }
        finally:
            conn.close()

    def list_interviews(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT interview_id, round_name, scheduled_at, payload_json "
                    "FROM interviews WHERE user_id = %s AND application_id = %s "
                    "ORDER BY created_at",
                    (normalized, str(application_id)),
                ).fetchall()
            return [
                {
                    "interview_id": str(row[0]),
                    "application_id": str(application_id),
                    "round_name": row[1],
                    "scheduled_at": row[2].isoformat() if row[2] else None,
                    "payload_json": _json_value(row[3], {}),
                }
                for row in rows
            ]
        finally:
            conn.close()

    def get_interview(
        self, user_id: str, application_id: str, interview_id: str
    ) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT interview_id, round_name, scheduled_at, payload_json "
                    "FROM interviews WHERE user_id = %s AND application_id = %s "
                    "AND interview_id = %s",
                    (normalized, str(application_id), str(interview_id)),
                ).fetchone()
            if row is None:
                return None
            return {
                "interview_id": str(row[0]),
                "application_id": str(application_id),
                "round_name": row[1],
                "scheduled_at": row[2].isoformat() if row[2] else None,
                "payload_json": _json_value(row[3], {}),
            }
        finally:
            conn.close()

    def delete_interview(
        self, user_id: str, application_id: str, interview_id: str
    ) -> bool:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                result = conn.execute(
                    "DELETE FROM interviews WHERE user_id = %s AND application_id = %s "
                    "AND interview_id = %s",
                    (normalized, str(application_id), str(interview_id)),
                )
            return bool(result.rowcount)
        finally:
            conn.close()

    def create_offer(
        self, user_id: str, application_id: str, fields: dict[str, Any]
    ) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        offer_id = str(uuid.uuid4())
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO offers "
                    "(offer_id, user_id, application_id, compensation_json, payload_json) "
                    "VALUES (%s, %s, %s, %s, %s)",
                    (
                        offer_id,
                        normalized,
                        str(application_id),
                        json.dumps(fields.get("compensation") or {}),
                        json.dumps(fields.get("payload") or {}),
                    ),
                )
        finally:
            conn.close()
        return {
            "offer_id": offer_id,
            "application_id": str(application_id),
            "compensation_json": dict(fields.get("compensation") or {}),
            "payload_json": dict(fields.get("payload") or {}),
        }

    def list_offers(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT offer_id, compensation_json, payload_json "
                    "FROM offers WHERE user_id = %s AND application_id = %s "
                    "ORDER BY created_at",
                    (normalized, str(application_id)),
                ).fetchall()
            return [
                {
                    "offer_id": str(row[0]),
                    "application_id": str(application_id),
                    "compensation_json": _json_value(row[1], {}),
                    "payload_json": _json_value(row[2], {}),
                }
                for row in rows
            ]
        finally:
            conn.close()

    def get_offer(
        self, user_id: str, application_id: str, offer_id: str
    ) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT offer_id, compensation_json, payload_json "
                    "FROM offers WHERE user_id = %s AND application_id = %s "
                    "AND offer_id = %s",
                    (normalized, str(application_id), str(offer_id)),
                ).fetchone()
            if row is None:
                return None
            return {
                "offer_id": str(row[0]),
                "application_id": str(application_id),
                "compensation_json": _json_value(row[1], {}),
                "payload_json": _json_value(row[2], {}),
            }
        finally:
            conn.close()

    def update_offer(
        self, user_id: str, application_id: str, offer_id: str, patch: dict[str, Any]
    ) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        assignments = []
        values: list[Any] = []
        if isinstance(patch.get("compensation"), dict):
            assignments.append("compensation_json = %s")
            values.append(json.dumps(patch["compensation"]))
        if isinstance(patch.get("payload"), dict):
            assignments.append("payload_json = payload_json || %s::jsonb")
            values.append(json.dumps(patch["payload"]))
        if not assignments:
            return self.get_offer(user_id, application_id, offer_id)
        values.extend([normalized, str(application_id), str(offer_id)])
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                result = conn.execute(
                    f"UPDATE offers SET {', '.join(assignments)} "
                    "WHERE user_id = %s AND application_id = %s AND offer_id = %s",
                    tuple(values),
                )
            if not result.rowcount:
                return None
            return self.get_offer(user_id, application_id, offer_id)
        finally:
            conn.close()

    def delete_offer(
        self, user_id: str, application_id: str, offer_id: str
    ) -> bool:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                result = conn.execute(
                    "DELETE FROM offers WHERE user_id = %s AND application_id = %s "
                    "AND offer_id = %s",
                    (normalized, str(application_id), str(offer_id)),
                )
            return bool(result.rowcount)
        finally:
            conn.close()

    def create_outreach_draft(
        self, user_id: str, application_id: str, fields: dict[str, Any]
    ) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        content = str(fields.get("content") or "").strip()
        if not content:
            raise ValueError("content is required")
        draft_id = str(uuid.uuid4())
        payload = dict(fields.get("payload") or {})
        payload.setdefault("status", str(fields.get("status") or "draft")[:32])
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO outreach_drafts "
                    "(draft_id, user_id, application_id, content, payload_json) "
                    "VALUES (%s, %s, %s, %s, %s)",
                    (
                        draft_id,
                        normalized,
                        str(application_id),
                        content[:20000],
                        json.dumps(payload),
                    ),
                )
        finally:
            conn.close()
        return {
            "draft_id": draft_id,
            "application_id": str(application_id),
            "content": content[:20000],
            "payload_json": payload,
            "status": payload["status"],
        }

    def update_outreach_draft(
        self, user_id: str, application_id: str, draft_id: str, patch: dict[str, Any]
    ) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        assignments = []
        values: list[Any] = []
        payload: dict[str, Any] = {}
        if "content" in patch:
            content = str(patch.get("content") or "").strip()
            if not content:
                raise ValueError("content must not be empty")
            assignments.append("content = %s")
            values.append(content[:20000])
        if "status" in patch:
            payload["status"] = str(patch.get("status") or "draft")[:32]
        if isinstance(patch.get("payload"), dict):
            payload.update(patch["payload"])
        if payload:
            assignments.append("payload_json = payload_json || %s::jsonb")
            values.append(json.dumps(payload))
        if not assignments:
            return None
        values.extend([normalized, str(application_id), str(draft_id)])
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    f"UPDATE outreach_drafts SET {', '.join(assignments)} "
                    "WHERE user_id = %s AND application_id = %s AND draft_id = %s "
                    "RETURNING draft_id, content, payload_json",
                    tuple(values),
                ).fetchone()
            if row is None:
                return None
            stored = _json_value(row[2], {})
            return {
                "draft_id": str(row[0]),
                "application_id": str(application_id),
                "content": row[1],
                "payload_json": stored,
                "status": stored.get("status", "draft"),
            }
        finally:
            conn.close()

    def list_outreach_drafts(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT draft_id, content, payload_json FROM outreach_drafts "
                    "WHERE user_id = %s AND application_id = %s ORDER BY created_at",
                    (normalized, str(application_id)),
                ).fetchall()
            return [
                {
                    "draft_id": str(row[0]),
                    "application_id": str(application_id),
                    "content": row[1],
                    "payload_json": _json_value(row[2], {}),
                    "status": _json_value(row[2], {}).get("status", "draft"),
                }
                for row in rows
            ]
        finally:
            conn.close()

    def get_outreach_draft(
        self, user_id: str, application_id: str, draft_id: str
    ) -> dict[str, Any] | None:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT draft_id, content, payload_json FROM outreach_drafts "
                    "WHERE user_id = %s AND application_id = %s AND draft_id = %s",
                    (normalized, str(application_id), str(draft_id)),
                ).fetchone()
            if row is None:
                return None
            stored = _json_value(row[2], {})
            return {
                "draft_id": str(row[0]),
                "application_id": str(application_id),
                "content": row[1],
                "payload_json": stored,
                "status": stored.get("status", "draft"),
            }
        finally:
            conn.close()

    def delete_outreach_draft(
        self, user_id: str, application_id: str, draft_id: str
    ) -> bool:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                result = conn.execute(
                    "DELETE FROM outreach_drafts WHERE user_id = %s AND application_id = %s "
                    "AND draft_id = %s",
                    (normalized, str(application_id), str(draft_id)),
                )
            return bool(result.rowcount)
        finally:
            conn.close()

    def record_outreach_event(
        self, user_id: str, application_id: str, fields: dict[str, Any]
    ) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id)
        draft_id = str(fields.get("draft_id") or "").strip()
        event_type = str(fields.get("event_type") or "").strip()[:64]
        if not event_type:
            raise ValueError("event_type is required")
        event_id = str(uuid.uuid4())
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT 1 FROM outreach_drafts WHERE user_id = %s "
                    "AND application_id = %s AND draft_id = %s",
                    (normalized, str(application_id), draft_id),
                ).fetchone()
                if row is None:
                    raise ValueError("draft_id does not belong to this application")
                conn.execute(
                    "INSERT INTO outreach_events "
                    "(event_id, user_id, draft_id, event_type, payload_json) "
                    "VALUES (%s, %s, %s, %s, %s)",
                    (
                        event_id,
                        normalized,
                        draft_id,
                        event_type,
                        json.dumps(fields.get("payload") or {}),
                    ),
                )
        finally:
            conn.close()
        return {
            "event_id": event_id,
            "application_id": str(application_id),
            "draft_id": draft_id,
            "event_type": event_type,
            "payload_json": dict(fields.get("payload") or {}),
        }

    def list_outreach_events(self, user_id: str, application_id: str) -> list[dict[str, Any]]:
        normalized = _normalize_tenant_uuid(user_id)
        conn = self._scoped_conn(user_id)
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT event_id, draft_id, event_type, payload_json, created_at "
                    "FROM outreach_events WHERE user_id = %s "
                    "AND draft_id IN (SELECT draft_id FROM outreach_drafts "
                    "WHERE user_id = %s AND application_id = %s) ORDER BY created_at",
                    (normalized, normalized, str(application_id)),
                ).fetchall()
            return [
                {
                    "event_id": str(row[0]),
                    "application_id": str(application_id),
                    "draft_id": str(row[1]),
                    "event_type": row[2],
                    "payload_json": _json_value(row[3], {}),
                    "created_at": row[4].isoformat() if row[4] else None,
                }
                for row in rows
            ]
        finally:
            conn.close()

    def put_source_entry(self, entry: dict[str, Any]) -> dict[str, Any]:
        source_id = str(entry.get("source_id") or "").strip()
        if not source_id:
            raise ValueError("source_id is required")
        conn = self._admin_conn()
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO source_registry_entries "
                    "(source_id, domain, tier, connector_type, terms_status, health_status) "
                    "VALUES (%s, %s, %s, %s, %s, %s) "
                    "ON CONFLICT (source_id) DO UPDATE SET tier = EXCLUDED.tier, "
                    "terms_status = EXCLUDED.terms_status, "
                    "health_status = EXCLUDED.health_status, updated_at = now()",
                    (
                        source_id,
                        str(entry.get("domain") or ""),
                        int(entry.get("tier") or 3),
                        str(entry.get("connector_type") or "manual"),
                        str(entry.get("terms_status") or "unknown"),
                        str(entry.get("health_status") or "unknown"),
                    ),
                )
            return dict(entry)
        finally:
            conn.close()

    def list_source_entries(self) -> list[dict[str, Any]]:
        conn = self._admin_conn()
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT source_id, domain, tier, connector_type, terms_status, "
                    "health_status, failure_streak, rate_limit_rps "
                    "FROM source_registry_entries ORDER BY source_id"
                ).fetchall()
            return [
                {
                    "source_id": row[0],
                    "domain": row[1],
                    "tier": row[2],
                    "connector_type": row[3],
                    "terms_status": row[4],
                    "health_status": row[5],
                    "failure_streak": row[6],
                    "rate_limit_rps": float(row[7]) if row[7] is not None else None,
                }
                for row in rows
            ]
        finally:
            conn.close()

    def update_source_entry(self, source_id: str, patch: dict[str, Any]) -> dict[str, Any] | None:
        allowed = {
            "tier": "tier",
            "terms_status": "terms_status",
            "health_status": "health_status",
            "rate_limit_rps": "rate_limit_rps",
            "failure_streak": "failure_streak",
            "connector_type": "connector_type",
        }
        assignments = [f"{column} = %s" for key, column in allowed.items() if key in patch]
        values = [patch[key] for key in allowed if key in patch]
        if not assignments:
            return None
        conn = self._admin_conn()
        try:
            with conn.transaction():
                result = conn.execute(
                    f"UPDATE source_registry_entries SET {', '.join(assignments)}, "
                    "updated_at = now() WHERE source_id = %s",
                    (*values, str(source_id)),
                )
                if not result.rowcount:
                    return None
            return {"source_id": str(source_id), **patch}
        finally:
            conn.close()

    def add_quarantine(self, entry: dict[str, Any]) -> dict[str, Any]:
        quarantine_id = str(entry.get("quarantine_id") or uuid.uuid4())
        conn = self._admin_conn()
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO source_quarantine "
                    "(quarantine_id, source_id, reason, payload_json, status) "
                    "VALUES (%s, %s, %s, %s, 'open')",
                    (
                        quarantine_id,
                        str(entry.get("source_id") or ""),
                        str(entry.get("reason") or "unspecified"),
                        json.dumps(entry.get("payload_json") or {}),
                    ),
                )
            return {**entry, "quarantine_id": quarantine_id, "status": "open"}
        finally:
            conn.close()

    def list_quarantine(self, *, status: str = "open") -> list[dict[str, Any]]:
        conn = self._admin_conn()
        try:
            with conn.transaction():
                if status == "all":
                    rows = conn.execute(
                        "SELECT quarantine_id, source_id, reason, status, created_at "
                        "FROM source_quarantine ORDER BY created_at DESC"
                    ).fetchall()
                else:
                    rows = conn.execute(
                        "SELECT quarantine_id, source_id, reason, status, created_at "
                        "FROM source_quarantine WHERE status = %s ORDER BY created_at DESC",
                        (status,),
                    ).fetchall()
            return [
                {
                    "quarantine_id": str(row[0]),
                    "source_id": row[1],
                    "reason": row[2],
                    "status": row[3],
                    "created_at": row[4].isoformat() if row[4] else None,
                }
                for row in rows
            ]
        finally:
            conn.close()

    def resolve_quarantine(
        self, quarantine_id: str, resolution: str, *, note: str = ""
    ) -> dict[str, Any] | None:
        if resolution not in {"accepted", "rejected"}:
            raise ValueError("resolution must be accepted or rejected")
        conn = self._admin_conn()
        try:
            with conn.transaction():
                result = conn.execute(
                    "UPDATE source_quarantine SET status = %s, resolved_at = now() "
                    "WHERE quarantine_id = %s",
                    (resolution, str(quarantine_id)),
                )
                if not result.rowcount:
                    return None
            return {"quarantine_id": str(quarantine_id), "status": resolution, "note": note}
        finally:
            conn.close()

    def record_employer_override(self, employer_id: str, override: dict[str, Any]) -> dict[str, Any]:
        conn = self._admin_conn()
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO employer_overrides (employer_id, override_json) VALUES (%s, %s) "
                    "ON CONFLICT (employer_id) DO UPDATE SET override_json = EXCLUDED.override_json, "
                    "updated_at = now()",
                    (str(employer_id), json.dumps(override)),
                )
            return {"employer_id": str(employer_id), "override_json": dict(override)}
        finally:
            conn.close()

    def list_employer_overrides(self) -> list[dict[str, Any]]:
        conn = self._admin_conn()
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT employer_id, override_json, updated_at FROM employer_overrides"
                ).fetchall()
            return [
                {
                    "employer_id": row[0],
                    "override_json": row[1] if isinstance(row[1], dict) else json.loads(row[1] or "{}"),
                    "updated_at": row[2].isoformat() if row[2] else None,
                }
                for row in rows
            ]
        finally:
            conn.close()

    def add_model_registry_entry(self, entry: dict[str, Any]) -> dict[str, Any]:
        model_id = str(entry.get("model_id") or "").strip()
        if not model_id:
            raise ValueError("model_id is required")
        conn = self._admin_conn()
        try:
            with conn.transaction():
                if entry.get("active"):
                    conn.execute("UPDATE model_registry_entries SET active = FALSE")
                conn.execute(
                    "INSERT INTO model_registry_entries (model_id, version, ndcg10, active) "
                    "VALUES (%s, %s, %s, %s) ON CONFLICT (model_id) DO UPDATE "
                    "SET version = EXCLUDED.version, ndcg10 = EXCLUDED.ndcg10, "
                    "active = EXCLUDED.active",
                    (
                        model_id,
                        str(entry.get("version") or ""),
                        float(entry.get("ndcg10") or 0.0),
                        bool(entry.get("active")),
                    ),
                )
            return dict(entry, model_id=model_id)
        finally:
            conn.close()

    def list_model_registry_entries(self) -> list[dict[str, Any]]:
        conn = self._admin_conn()
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT model_id, version, ndcg10, active, created_at "
                    "FROM model_registry_entries ORDER BY created_at DESC"
                ).fetchall()
            return [
                {
                    "model_id": row[0],
                    "version": row[1],
                    "ndcg10": float(row[2]),
                    "active": bool(row[3]),
                    "created_at": row[4].isoformat() if row[4] else None,
                }
                for row in rows
            ]
        finally:
            conn.close()

    def activate_model(self, model_id: str) -> dict[str, Any] | None:
        conn = self._admin_conn()
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT 1 FROM model_registry_entries WHERE model_id = %s", (str(model_id),)
                ).fetchone()
                if row is None:
                    return None
                conn.execute("UPDATE model_registry_entries SET active = FALSE")
                conn.execute(
                    "UPDATE model_registry_entries SET active = TRUE WHERE model_id = %s",
                    (str(model_id),),
                )
            return {"model_id": str(model_id), "active": True}
        finally:
            conn.close()

    def record_cost(
        self, usd: float, *, action: str = "llm", user_id: str | None = None
    ) -> dict[str, Any]:
        normalized = _normalize_tenant_uuid(user_id) if user_id else None
        cost_id = str(uuid.uuid4())
        conn = self._admin_conn()
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO admin_costs (cost_id, user_id, action, usd) VALUES (%s, %s, %s, %s)",
                    (cost_id, normalized, str(action), round(float(usd), 6)),
                )
            return {"cost_id": cost_id, "usd": round(float(usd), 6), "action": action}
        finally:
            conn.close()

    def monthly_cost_total(self) -> float:
        conn = self._admin_conn()
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT COALESCE(SUM(usd), 0) FROM admin_costs "
                    "WHERE created_at >= date_trunc('month', now())"
                ).fetchone()
            return round(float(row[0]), 6) if row else 0.0
        finally:
            conn.close()

    def cost_summary(self) -> dict[str, Any]:
        conn = self._admin_conn()
        try:
            with conn.transaction():
                rows = conn.execute(
                    "SELECT action, SUM(usd), COUNT(*) FROM admin_costs "
                    "WHERE created_at >= date_trunc('month', now()) GROUP BY action"
                ).fetchall()
            by_action = {str(row[0]): round(float(row[1]), 6) for row in rows}
            return {
                "period": datetime.now(timezone.utc).strftime("%Y-%m"),
                "total_usd": round(sum(by_action.values()), 6),
                "by_action": by_action,
                "entries": sum(int(row[2]) for row in rows),
            }
        finally:
            conn.close()


def create_tenant_store():
    import os

    dsn = os.environ.get("DATABASE_URL", "").strip()
    if dsn:
        return PostgresTenantStore(dsn)
    return TenantStore()
