"""Schema pack and regression tests.

Covers the single ``_require_auth`` definition, the restored discovery scan
route, the 18-state application transition matrix, outbox idempotency and the
Spec v2.4 Annex B5 quota tiers.
"""

from __future__ import annotations

import inspect
import uuid
from datetime import datetime, timezone

import pytest
from pydantic import ValidationError

from backend.app import main, schemas
from backend.app.auth import issue_jwt
from backend.app.db import (
    RLS_SCHEMA_SQL,
    PostgresTenantStore,
    TenantStore,
)

STAGES = [stage.value for stage in schemas.ApplicationStage]


@pytest.fixture(autouse=True)
def _reset_rate_limiter():
    main.rate_limiter.reset()
    yield
    main.rate_limiter.reset()


def _client(monkeypatch):
    pytest.importorskip("fastapi")
    from fastapi.testclient import TestClient

    monkeypatch.delenv("API_AUTH_TOKEN", raising=False)
    monkeypatch.setenv("APP_ENV", "test")
    return TestClient(main.create_app())


# ---------------------------------------------------------------------------
# Regression 1: one auth implementation that actually verifies JWTs
# ---------------------------------------------------------------------------


def test_require_auth_is_defined_once():
    assert inspect.getsource(main).count("def _require_auth(") == 1


def test_invalid_missing_and_expired_jwt_are_rejected(monkeypatch):
    pytest.importorskip("fastapi")
    from fastapi.testclient import TestClient

    monkeypatch.setenv("APP_ENV", "production")
    monkeypatch.setenv("API_AUTH_TOKEN", "expected-secret")
    monkeypatch.setenv("JWT_SECRET", "schema-pack-test-secret")
    client = TestClient(main.create_app())

    assert client.get("/api/v1/auth/me").status_code == 401
    assert (
        client.get("/api/v1/auth/me", headers={"Authorization": "Bearer not-a-jwt"}).status_code
        == 401
    )
    expired = issue_jwt("expired-user", ttl_seconds=-1)
    assert (
        client.get(
            "/api/v1/auth/me", headers={"Authorization": f"Bearer {expired}"}
        ).status_code
        == 401
    )
    # A token signed with another secret is not accepted either.
    monkeypatch.setenv("JWT_SECRET", "different-secret")
    foreign = issue_jwt("foreign-user", ttl_seconds=600)
    monkeypatch.setenv("JWT_SECRET", "schema-pack-test-secret")
    assert (
        client.get(
            "/api/v1/auth/me", headers={"Authorization": f"Bearer {foreign}"}
        ).status_code
        == 401
    )


# ---------------------------------------------------------------------------
# Regression 2: the discovery scan route still runs its full handler
# ---------------------------------------------------------------------------


def test_discovery_scan_route_executes_and_saves_feed(monkeypatch):
    class _Listing:
        def as_dict(self) -> dict[str, str]:
            return {"job_id": "j-1", "title": "Senior Android Engineer"}

    class _Result:
        listings = [_Listing()]

        def as_dict(self) -> dict[str, list[dict[str, str]]]:
            return {"listings": [listing.as_dict() for listing in self.listings]}

    monkeypatch.setattr(main, "scan", lambda connector, board: _Result())
    monkeypatch.setattr(main, "guard_source_url", lambda url, connector: url)
    client = _client(monkeypatch)

    response = client.post("/api/v1/discovery/scan?connector=greenhouse&board=acme")
    assert response.status_code == 200
    assert response.json()["listings"][0]["job_id"] == "j-1"

    feed = client.get("/api/v1/radar/feed")
    assert feed.status_code == 200
    assert feed.json()["listings"][0]["job_id"] == "j-1"


# ---------------------------------------------------------------------------
# The 18-state application transition validator
# ---------------------------------------------------------------------------


def test_eighteen_states_and_full_transition_matrix():
    assert len(STAGES) == 18
    assert set(STAGES) == set(schemas.STAGE_TRANSITIONS)

    for source in STAGES:
        allowed = set(schemas.allowed_stage_transitions(source))
        assert allowed == set(schemas.STAGE_TRANSITIONS[source])
        for target in STAGES:
            if target == source or target in allowed:
                assert schemas.validate_stage_transition(source, target) is schemas.ApplicationStage(
                    target
                )
            else:
                with pytest.raises(schemas.InvalidStageTransition):
                    schemas.validate_stage_transition(source, target)


def test_valid_forward_skip_and_withdrawal_paths():
    for source, target in (
        ("Discovered", "Shortlisted"),
        ("Shortlisted", "CV Draft"),
        ("CV Draft", "Ready to Apply"),
        ("Ready to Apply", "Applied"),
        # Forward skips are allowed once applied.
        ("Applied", "Interview"),
        ("Interview", "Offer"),
        ("Offer", "Negotiation"),
        ("Negotiation", "Accepted"),
        ("Applied", "Withdrawn"),
        ("Withdrawn", "Closed"),
        ("Rejected", "Closed"),
    ):
        assert schemas.validate_stage_transition(source, target).value == target


def test_invalid_jumps_raise_rfc7807_problem_document():
    for source, target in (
        ("Discovered", "Offer"),
        ("Applied", "Accepted"),
        ("Interview", "Applied"),
        ("Closed", "Discovered"),
    ):
        with pytest.raises(schemas.InvalidStageTransition) as excinfo:
            schemas.validate_stage_transition(source, target)
        problem = excinfo.value.as_problem(instance="/v1/applications/a1/transitions")
        assert problem["type"].endswith("/invalid-stage-transition")
        assert problem["status"] == 409
        assert problem["from_stage"] == source
        assert problem["to_stage"] == target
        assert problem["allowed_transitions"] == list(
            schemas.allowed_stage_transitions(source)
        )


def test_application_event_model_rejects_invalid_transition():
    fields = {
        "event_id": uuid.uuid4(),
        "application_id": uuid.uuid4(),
        "user_id": uuid.uuid4(),
    }
    event = schemas.ApplicationEvent(
        **fields, from_stage="Interview", to_stage="Offer", actor="user"
    )
    assert event.to_stage is schemas.ApplicationStage.OFFER

    with pytest.raises(ValidationError) as excinfo:
        schemas.ApplicationEvent(**fields, from_stage="Applied", to_stage="Accepted")
    assert "invalid application stage transition" in str(excinfo.value)


def test_transition_route_returns_problem_json(monkeypatch):
    client = _client(monkeypatch)

    accepted = client.post(
        "/api/v1/applications/app-1/transitions",
        json={"from_stage": "Interview", "to_stage": "Offer"},
    )
    assert accepted.status_code == 200
    assert accepted.json()["valid"] is True
    assert accepted.json()["to_stage"] == "Offer"

    rejected = client.post(
        "/api/v1/applications/app-1/transitions",
        json={"from_stage": "Discovered", "to_stage": "Offer"},
    )
    assert rejected.status_code == 409
    assert rejected.headers["content-type"].startswith("application/problem+json")
    assert rejected.json()["type"].endswith("invalid-stage-transition")

    assert (
        client.post(
            "/api/v1/applications/app-1/transitions",
            json={"from_stage": "Nope", "to_stage": "Offer"},
        ).status_code
        == 400
    )


# ---------------------------------------------------------------------------
# Outbox discriminated union and idempotency
# ---------------------------------------------------------------------------


def test_outbox_payload_discriminated_union():
    event_id = str(uuid.uuid4())
    save = schemas.parse_outbox_event(
        {"type": "save_job", "event_id": event_id, "job_id": "j1"}
    )
    assert isinstance(save, schemas.SaveJobEvent)

    dismiss = schemas.parse_outbox_event(
        {"type": "dismiss_job", "event_id": event_id, "job_id": "j1", "reason": "not a fit"}
    )
    assert isinstance(dismiss, schemas.DismissJobEvent)

    stage = schemas.parse_outbox_event(
        {
            "type": "application_stage",
            "event_id": event_id,
            "application_id": str(uuid.uuid4()),
            "from_stage": "Applied",
            "to_stage": "Screening",
        }
    )
    assert isinstance(stage, schemas.ApplicationStageEvent)

    patch = schemas.parse_outbox_event(
        {"type": "profile_patch", "event_id": event_id, "patch": {"headline": "CTO"}}
    )
    assert isinstance(patch, schemas.ProfilePatchEvent)

    with pytest.raises(ValidationError):
        schemas.parse_outbox_event({"type": "unknown", "event_id": event_id})
    with pytest.raises(ValidationError):
        schemas.parse_outbox_event({"type": "profile_patch", "event_id": event_id, "patch": {}})
    with pytest.raises(ValidationError):
        schemas.parse_outbox_event(
            {
                "type": "application_stage",
                "event_id": event_id,
                "application_id": str(uuid.uuid4()),
                "from_stage": "Discovered",
                "to_stage": "Offer",
            }
        )


def test_outbox_idempotency_constraint_and_store_behaviour():
    assert "outbox_events_user_event_idx" in RLS_SCHEMA_SQL
    assert "ON outbox_events (user_id, event_id)" in RLS_SCHEMA_SQL
    assert "ON CONFLICT (event_id) DO NOTHING" in inspect.getsource(
        PostgresTenantStore.replay_outbox
    )

    store = TenantStore()
    batch = [{"event_id": "e1"}, {"event_id": "e2"}]
    assert store.replay_outbox("user-a", batch) == ["e1", "e2"]
    assert store.replay_outbox("user-a", batch) == ["e1", "e2"]
    assert store.get_outbox_ids("user-a") == ["e1", "e2"]
    assert store.get_outbox_ids("user-b") == []


# ---------------------------------------------------------------------------
# Quotas (Annex B5) and UTC reset
# ---------------------------------------------------------------------------


def test_quota_tiers_match_annex_b5():
    assert schemas.quota_for("free", "tailor") == 3
    assert schemas.quota_for("free", "inside_track") == 2
    assert schemas.quota_for("free", "cv_upload") == 3
    assert schemas.quotas_for_tier("pro") == {"tailor": 25, "inside_track": 15, "cv_upload": 10}
    assert schemas.quotas_for_tier("fractional_pro") == {
        "tailor": 50,
        "inside_track": 30,
        "cv_upload": 30,
    }
    assert schemas.quota_remaining("free", "inside_track", 5) == 0

    entitlement = schemas.Entitlement(user_id=uuid.uuid4(), plan_tier="pro")
    assert entitlement.quotas == {"tailor": 25, "inside_track": 15, "cv_upload": 10}

    reset = schemas.next_utc_midnight(datetime(2026, 3, 4, 23, 59, tzinfo=timezone.utc))
    assert reset == datetime(2026, 3, 5, 0, 0, tzinfo=timezone.utc)

    entry = schemas.BudgetLedgerEntry(
        entry_id=uuid.uuid4(), user_id=uuid.uuid4(), action="cv_upload", quantity=2
    )
    assert entry.period_date == schemas.current_utc_date()
    with pytest.raises(ValidationError):
        schemas.BudgetLedgerEntry(
            entry_id=uuid.uuid4(), user_id=uuid.uuid4(), action="tailor", quantity=0
        )


# ---------------------------------------------------------------------------
# DDL surface
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    "table",
    [
        "career_personas",
        "profile_versions",
        "applications",
        "application_events",
        "outbox_events",
        "entitlements",
        "budget_ledger",
    ],
)
def test_tenant_tables_force_row_level_security(table):
    assert f"CREATE TABLE IF NOT EXISTS {table}" in RLS_SCHEMA_SQL
    assert f"ALTER TABLE {table} ENABLE ROW LEVEL SECURITY" in RLS_SCHEMA_SQL
    assert f"ALTER TABLE {table} FORCE ROW LEVEL SECURITY" in RLS_SCHEMA_SQL
    assert "NULLIF(current_setting('app.current_user_id', true), '')::uuid" in RLS_SCHEMA_SQL
    assert "WITH CHECK (user_id = NULLIF(current_setting" in RLS_SCHEMA_SQL


def test_embeddings_catalog_and_plan_constraints():
    assert "embedding_384 vector(384)" in RLS_SCHEMA_SQL
    assert "embedding_1024 vector(1024)" in RLS_SCHEMA_SQL
    assert "USING hnsw" in RLS_SCHEMA_SQL
    assert "soft_deleted_at" in RLS_SCHEMA_SQL
    assert "CHECK (tier BETWEEN 1 AND 4)" in RLS_SCHEMA_SQL
    assert "CHECK (plan_tier IN ('free', 'pro', 'fractional_pro'))" in RLS_SCHEMA_SQL
    assert "GRANT SELECT ON source_registry_entries TO app_user" in RLS_SCHEMA_SQL
    assert "source_registry_entries TO worker_role, saga_admin_role" in RLS_SCHEMA_SQL


def test_persona_profile_and_catalog_models():
    persona = schemas.CareerPersona(
        persona_id=uuid.uuid4(),
        user_id=uuid.uuid4(),
        name="Fractional CTO",
        salary_floor=90000,
        currency="eur",
        work_mode="remote",
    )
    assert persona.currency == "EUR"
    with pytest.raises(ValidationError):
        schemas.CareerPersona(
            persona_id=uuid.uuid4(), user_id=uuid.uuid4(), name="Bad", currency="EURO"
        )

    with pytest.raises(ValidationError):
        schemas.ProfileVersion(
            version_id=uuid.uuid4(),
            user_id=uuid.uuid4(),
            version=1,
            embedding_384=[0.0] * 10,
        )

    with pytest.raises(ValidationError):
        schemas.SourceRegistryEntry(
            source_id="s1", domain="example.com", tier=5, connector_type="greenhouse"
        )
    entry = schemas.SourceRegistryEntry(
        source_id="gh", domain="boards.greenhouse.io", tier=2, connector_type="greenhouse"
    )
    assert entry.tier == 2
