"""v2.4 API routes: quotas, billing, admin, engagements, e-mail intel, tailoring.

Mounted by :func:`backend.app.main.create_app` before the ``/v1`` alias loop, so
every route here is served under both ``/api/v1`` and ``/v1``.

All handlers reuse the existing auth dependency, problem documents, ETag helpers
and tenant store.  Nothing in this module imports FastAPI at module scope: it is
only imported inside :func:`install`, keeping the pure helpers importable in the
minimal test environment.
"""

from __future__ import annotations

import asyncio
import base64
import hashlib
import hmac
import json
import os
import re
import threading
import time
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any, Callable, Mapping, Sequence

from . import schemas
from .services import fractional
from .services.llm_router import (
    LLMRouter,
    PIIVault,
    Provider,
    TaskClass,
    _default_providers,
)
from pydantic import BaseModel

# Keep references to the originally imported callables so the CV-parse route can
# detect either api_v24-level or llm_router-module-level monkeypatching in tests.
_ORIGINAL_LLMROUTER = LLMRouter
_ORIGINAL_DEFAULT_PROVIDERS = _default_providers
_ORIGINAL_PIIVAULT = PIIVault
_ORIGINAL_TASKCLASS = TaskClass
from .services.budget import DailyQuotaExceeded, PlatformBudgetExhausted
from .services.factdiff import FactDiffV2, FactScope
from .services.typst_compiler import (
    TEMPLATES,
    CompileResult,
    build_export,
    compile_pdf,
    render_cover_letter,
)
from .services.upload_security import (
    MAX_UPLOAD_BYTES,
    UnsafeDocument,
    detect_injection,
    sanitize_document,
    validate_cv_upload,
    wrap_untrusted,
)

TAILORING_COLLECTION = "tailor_sessions"
EXPORT_COLLECTION = "cv_exports"
ENGAGEMENT_COLLECTION = "engagements"
CONSENT_COLLECTION = "consent_records"

STRIPE_TOLERANCE_SECONDS = 300
PLAY_TOKEN_MIN_LENGTH = 20
SSE_HEARTBEAT_SECONDS = 15.0
PERSONA_DEFAULTS: dict[str, Any] = {
    "name": "",
    "target_titles": [],
    "seniority": None,
    "locations": [],
    "work_mode": None,
    "employment_types": [],
    "salary_floor": None,
    "currency": None,
    "hard_exclusions": [],
    "preferred_tone": None,
    "is_active": False,
}
DEFAULT_PLAY_PRODUCTS = {
    "applyallai_pro_monthly": "pro",
    "applyallai_pro_annual": "pro",
    "applyallai_fractional_monthly": "fractional_pro",
    "applyallai_fractional_annual": "fractional_pro",
}


class CvParseRequest(BaseModel):
    text: str = ""


CV_PARSE_SYSTEM = """You are an ATS resume parser. Extract structured JSON from the CV text.
Rules:
- Return ONLY valid JSON matching the schema below.
- full_name: Person's name only (strip degrees/post-nominals like PhD, FHEA (UK)).
- location: City and/or country only (e.g. "Qatar" or "Doha, Qatar"). Never put the person's name or availability notes here.
- headline: Short professional title (2-8 words).
- target_roles: 3-6 realistic job titles this person qualifies for based on their CV.
- skills: Technical tools, instruments, software, methodologies, and domain competencies ONLY. NEVER include section headers ("Courses Taught", "CERTIFICATIONS"), cities, countries, dates, or reference names/universities.
- experiences: Include academic, research, teaching, industry, and clinical roles. Each item: {"title": str, "employer": str, "location": str, "start_ym": str, "end_ym": str, "bullets": [str]}.
- education: [{"degree": str, "institution": str, "year": str}].
- certifications: [str].
"""


@dataclass
class V24Deps:
    """Services injected by ``create_app`` (kept explicit for tests)."""

    store: Any
    budget: Any
    cipher: Any
    email_intel: Any
    object_store: Any
    fx_cache: Any
    llm_router: Any
    factdiff: FactDiffV2 = field(default_factory=FactDiffV2)
    play_verifier: Callable[[Mapping[str, Any]], Mapping[str, Any]] | None = None
    event_bus: "EventBus" = field(default_factory=lambda: EventBus())


class EventBus:
    """Per-caller fan-out for the in-app SSE stream.

    Each subscriber owns a bounded queue.  A slow or disconnected client loses
    its oldest pending event instead of blocking the request that publishes it.

    When ``REDIS_URL`` is configured (or passed as ``redis_url``) events are
    published to and consumed from the Redis Pub/Sub channel ``t:{user_id}:events``
    so multiple workers share a single fan-out.  When Redis is unavailable or
    unset the bus falls back to the in-process ``asyncio.Queue`` behaviour, which
    keeps unit tests and single-process deployments working.
    """

    def __init__(self, *, max_queue: int = 64, redis_url: str | None = None) -> None:
        self.max_queue = max(1, int(max_queue))
        self.redis_url = redis_url if redis_url is not None else os.environ.get("REDIS_URL")
        self._subscribers: dict[str, set[asyncio.Queue[dict[str, Any]]]] = {}
        self._redis_listeners: dict[int, tuple[Any, Any]] = {}

    def _channel(self, caller: str) -> str:
        return f"t:{caller}:events"

    def _deliver(self, queue: asyncio.Queue[dict[str, Any]], event: dict[str, Any]) -> None:
        if queue.full():
            try:
                queue.get_nowait()
            except asyncio.QueueEmpty:  # pragma: no cover - race with a consumer
                pass
        try:
            queue.put_nowait(event)
        except asyncio.QueueFull:  # pragma: no cover - bounded queue race
            pass

    def subscribe(self, caller: str) -> asyncio.Queue[dict[str, Any]]:
        queue: asyncio.Queue[dict[str, Any]] = asyncio.Queue(maxsize=self.max_queue)
        self._subscribers.setdefault(caller, set()).add(queue)
        if self.redis_url:
            try:
                import redis as _redis

                stop = threading.Event()
                client = _redis.Redis.from_url(self.redis_url, decode_responses=True)
                pubsub = client.pubsub()
                pubsub.subscribe(self._channel(caller))

                def _listen() -> None:
                    try:
                        for message in pubsub.listen():
                            if stop.is_set():
                                break
                            if not isinstance(message, dict) or message.get("type") != "message":
                                continue
                            try:
                                event = json.loads(message.get("data") or "{}")
                            except (TypeError, ValueError):
                                continue
                            try:
                                loop = asyncio.get_event_loop()
                                loop.call_soon_threadsafe(self._deliver, queue, event)
                            except RuntimeError:
                                self._deliver(queue, event)
                    finally:
                        try:
                            pubsub.unsubscribe(self._channel(caller))
                        except Exception:  # noqa: BLE001 - best effort cleanup
                            pass
                        try:
                            pubsub.close()
                        except Exception:  # noqa: BLE001 - best effort cleanup
                            pass

                thread = threading.Thread(target=_listen, daemon=True, name=f"eventbus-{caller}")
                thread.start()
                self._redis_listeners[id(queue)] = (thread, stop)
            except Exception:  # noqa: BLE001 - fall back to in-process delivery
                self.redis_url = None
        return queue

    def unsubscribe(self, caller: str, queue: asyncio.Queue[dict[str, Any]]) -> None:
        subscribers = self._subscribers.get(caller)
        if subscribers:
            subscribers.discard(queue)
            if not subscribers:
                self._subscribers.pop(caller, None)
        listener = self._redis_listeners.pop(id(queue), None)
        if listener is not None:
            _thread, stop = listener
            stop.set()

    def publish(self, caller: str, event_type: str, data: Mapping[str, Any]) -> dict[str, Any]:
        event = {
            "event_id": uuid.uuid4().hex,
            "type": str(event_type)[:64],
            "data": dict(data),
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        if self.redis_url:
            try:
                import redis as _redis

                client = _redis.Redis.from_url(self.redis_url, decode_responses=True)
                client.publish(self._channel(caller), json.dumps(event, default=str))
                # Do not also deliver in-process: the Redis listener for each
                # subscriber (including this process) receives the message.
                return event
            except Exception:  # noqa: BLE001 - fall back to in-process delivery
                self.redis_url = None
        for queue in list(self._subscribers.get(caller, ())):
            self._deliver(queue, event)
        return event

    def subscriber_count(self, caller: str) -> int:
        return len(self._subscribers.get(caller, ()))


def _etag(payload: Any) -> str:
    return '"' + hashlib.sha256(
        json.dumps(payload, sort_keys=True, separators=(",", ":"), default=str).encode("utf-8")
    ).hexdigest() + '"'


def _bearer(request: Any) -> str:
    header = str(request.headers.get("authorization", "")).strip()
    scheme, _, supplied = header.partition(" ")
    return supplied.strip() if scheme.lower() == "bearer" else ""


def _tier_for(store: Any, caller: str) -> str:
    record = store.get_entitlement(caller) if hasattr(store, "get_entitlement") else None
    if record and record.get("plan_tier") in schemas.PLAN_QUOTAS:
        return str(record["plan_tier"])
    return schemas.PlanTier.FREE.value


def _public_tailoring(session: Mapping[str, Any]) -> dict[str, Any]:
    return {
        "session_id": session["session_id"],
        "job_id": session["job_id"],
        "changes": session.get("changes", []),
        "cover_letter": session.get("cover_letter"),
        "fact_diff": session.get("fact_diff", {}),
        "status": session.get("status", "draft"),
        "created_at": session.get("created_at"),
        "updated_at": session.get("updated_at"),
    }


def install(app: Any, *, require_auth: Any, deps: V24Deps) -> None:
    """Register the v2.4 routes on ``app``."""
    from fastapi import Depends, File, HTTPException, Request, Response, UploadFile
    from fastapi.responses import JSONResponse

    # FastAPI resolves postponed annotations from module globals.  Expose the
    # lazily imported Request so `request: Request` routes get the ASGI request
    # instead of a required query parameter.
    globals()["Request"] = Request

    store = deps.store

    def problem(
        status: int,
        title: str,
        detail: str,
        slug: str,
        *,
        instance: str | None = None,
        **extra: Any,
    ) -> JSONResponse:
        return JSONResponse(
            status_code=status,
            content=schemas.problem_document(
                status, title, detail, type_slug=slug, instance=instance, **extra
            ),
            media_type=schemas.PROBLEM_JSON_CONTENT_TYPE,
        )

    async def body(request: Request, *, allow_empty: bool = False) -> dict[str, Any]:
        try:
            payload = await request.json()
        except Exception as exc:  # noqa: BLE001 - malformed body
            if allow_empty:
                return {}
            raise HTTPException(status_code=400, detail="valid JSON object required") from exc
        if not isinstance(payload, dict):
            if allow_empty:
                return {}
            raise HTTPException(status_code=400, detail="valid JSON object required")
        return payload

    def admin_guard(request: Request) -> None:
        expected = os.environ.get("ADMIN_API_TOKEN", "").strip()
        production = os.environ.get("APP_ENV", "").strip().lower() == "production"
        if expected:
            supplied = _bearer(request)
            if not supplied or not hmac.compare_digest(supplied, expected):
                raise HTTPException(status_code=403, detail="admin token required")
        elif production:
            raise HTTPException(status_code=403, detail="ADMIN_API_TOKEN is not configured")

    def check_if_match(request: Request, current: str, *, required: bool = False) -> None:
        supplied = request.headers.get("if-match")
        if not supplied:
            if required:
                raise HTTPException(status_code=428, detail="If-Match is required")
            return
        tokens = [token.strip() for token in supplied.split(",")]
        if current not in tokens and "*" not in tokens:
            raise HTTPException(status_code=409, detail="version conflict")

    # ------------------------------------------------------------------
    # Quotas and billing
    # ------------------------------------------------------------------
    @app.get("/api/v1/quotas")
    async def quotas(caller: str = Depends(require_auth)) -> dict[str, Any]:
        return deps.budget.snapshot(caller, _tier_for(store, caller))

    @app.get("/api/v1/billing/entitlements")
    async def billing_entitlements(caller: str = Depends(require_auth)) -> dict[str, Any]:
        tier = _tier_for(store, caller)
        record = store.get_entitlement(caller) if hasattr(store, "get_entitlement") else None
        usage = deps.budget.snapshot(caller, tier)
        return {
            "plan_tier": tier,
            "quotas": schemas.quotas_for_tier(tier),
            "period_date": usage["period_date"],
            "resets_at": usage["resets_at"],
            "usage": usage["actions"],
            "circuit": usage["circuit"],
            "entitlement": record,
        }

    @app.post("/api/v1/billing/verify-play")
    async def billing_verify_play(
        request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        payload = await body(request)
        token = str(payload.get("purchase_token") or "").strip()
        product_id = str(payload.get("product_id") or "").strip()
        package_name = str(payload.get("package_name") or "").strip()
        if len(token) < PLAY_TOKEN_MIN_LENGTH:
            return problem(
                400,
                "Invalid Play purchase token",
                "purchase_token is missing or too short",
                "invalid-play-token",
                instance=request.url.path,
            )
        raw_map = os.environ.get("PLAY_PRODUCT_TIERS", "").strip()
        try:
            products = {**DEFAULT_PLAY_PRODUCTS, **json.loads(raw_map)} if raw_map else DEFAULT_PLAY_PRODUCTS
        except ValueError:
            products = DEFAULT_PLAY_PRODUCTS
        tier = products.get(product_id)
        if tier is None:
            return problem(
                400,
                "Unknown Play product",
                "product_id is not mapped to a subscription tier",
                "unknown-play-product",
                instance=request.url.path,
            )
        expected_package = os.environ.get("PLAY_PACKAGE_NAME", "").strip()
        if expected_package and package_name and package_name != expected_package:
            return problem(
                400,
                "Package mismatch",
                "purchase was issued for a different application",
                "play-package-mismatch",
                instance=request.url.path,
            )
        verifier = deps.play_verifier
        if verifier is not None:
            result = dict(verifier(payload))
            if not result.get("verified"):
                return problem(
                    402,
                    "Play purchase could not be verified",
                    str(result.get("reason") or "verification failed"),
                    "play-verification-failed",
                    instance=request.url.path,
                )
        else:
            result = {"verified": True, "mode": "offline-structural"}
        store.set_entitlement(caller, tier)
        return {
            "verified": True,
            "mode": result.get("mode", "offline-structural"),
            "plan_tier": tier,
            "product_id": product_id,
            "entitlement": store.get_entitlement(caller),
        }

    def _verify_stripe(signature_header: str, raw: bytes, secret: str) -> bool:
        parts = {}
        for item in signature_header.split(","):
            key, _, value = item.strip().partition("=")
            if key and value:
                parts.setdefault(key, value)
        timestamp = parts.get("t")
        signature = parts.get("v1")
        if not timestamp or not signature:
            return False
        try:
            if abs(time.time() - int(timestamp)) > STRIPE_TOLERANCE_SECONDS:
                return False
        except ValueError:
            return False
        expected = hmac.new(
            secret.encode("utf-8"), f"{timestamp}.".encode("utf-8") + raw, hashlib.sha256
        ).hexdigest()
        return hmac.compare_digest(expected, signature)

    @app.post("/api/v1/billing/stripe/webhook")
    async def billing_stripe_webhook(request: Request) -> Any:
        raw = await request.body()
        secret = os.environ.get("STRIPE_WEBHOOK_SECRET", "").strip()
        signature = str(request.headers.get("stripe-signature", ""))
        if secret:
            if not _verify_stripe(signature, raw, secret):
                return problem(
                    400,
                    "Invalid Stripe signature",
                    "webhook signature verification failed",
                    "stripe-signature-invalid",
                    instance=request.url.path,
                )
        elif os.environ.get("APP_ENV", "").strip().lower() == "production":
            return problem(
                503,
                "Stripe webhook not configured",
                "STRIPE_WEBHOOK_SECRET is not set",
                "stripe-not-configured",
                instance=request.url.path,
            )
        try:
            event = json.loads(raw.decode("utf-8")) if raw else {}
        except ValueError:
            return problem(400, "Malformed event", "body is not JSON", "stripe-malformed")
        event_type = str(event.get("type") or "")
        obj = (event.get("data") or {}).get("object") or {}
        metadata = obj.get("metadata") or {}
        user_id = str(metadata.get("user_id") or "").strip()
        tier = str(metadata.get("tier") or "").strip()
        if event_type.startswith("customer.subscription.") and user_id:
            if event_type.endswith("deleted") or obj.get("status") in {"canceled", "unpaid"}:
                store.set_entitlement(user_id, schemas.PlanTier.FREE.value)
            elif tier in schemas.PLAN_QUOTAS:
                store.set_entitlement(user_id, tier)
        return {"received": True, "type": event_type, "applied": bool(user_id)}

    # ------------------------------------------------------------------
    # Admin: sources, quarantine, employer overrides, models, replay, costs
    # ------------------------------------------------------------------
    @app.get("/api/v1/admin/sources")
    async def admin_sources(request: Request, caller: str = Depends(require_auth)) -> Any:
        admin_guard(request)
        return {"sources": store.list_source_entries()}

    @app.patch("/api/v1/admin/sources")
    async def admin_sources_patch(request: Request, caller: str = Depends(require_auth)) -> Any:
        admin_guard(request)
        payload = await body(request)
        source_id = str(payload.pop("source_id", "")).strip()
        if not source_id:
            return problem(400, "source_id required", "body must include source_id", "missing-source-id")
        if "tier" in payload:
            try:
                tier = int(payload["tier"])
            except (TypeError, ValueError):
                return problem(400, "Invalid tier", "tier must be 1..4", "invalid-tier")
            if not 1 <= tier <= 4:
                return problem(400, "Invalid tier", "tier must be 1..4", "invalid-tier")
            payload["tier"] = tier
        updated = store.update_source_entry(source_id, payload)
        if updated is None:
            return problem(404, "Unknown source", "source_id is not registered", "unknown-source")
        return {"source": updated}

    @app.patch("/api/v1/admin/sources/{source_id}")
    async def admin_source_patch(
        source_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        admin_guard(request)
        payload = await body(request)
        updated = store.update_source_entry(source_id, payload)
        if updated is None:
            return problem(404, "Unknown source", "source_id is not registered", "unknown-source")
        return {"source": updated}

    @app.get("/api/v1/admin/quarantine")
    async def admin_quarantine(
        request: Request, status: str = "open", caller: str = Depends(require_auth)
    ) -> Any:
        admin_guard(request)
        if status not in {"open", "accepted", "rejected", "all"}:
            return problem(400, "Invalid status", "status filter is invalid", "invalid-quarantine-status")
        return {"quarantine": store.list_quarantine(status=status)}

    @app.post("/api/v1/admin/quarantine/{quarantine_id}/resolve")
    async def admin_quarantine_resolve(
        quarantine_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        admin_guard(request)
        payload = await body(request)
        resolution = str(payload.get("resolution") or "").strip()
        if resolution not in {"accepted", "rejected"}:
            return problem(
                400, "Invalid resolution", "resolution must be accepted or rejected", "invalid-resolution"
            )
        record = store.resolve_quarantine(
            quarantine_id, resolution, note=str(payload.get("note") or "")
        )
        if record is None:
            return problem(404, "Unknown quarantine entry", "no such entry", "unknown-quarantine")
        return {"quarantine": record}

    @app.post("/api/v1/admin/employers/{employer_id}/override")
    async def admin_employer_override(
        employer_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        admin_guard(request)
        payload = await body(request)
        override = {
            "allowed": bool(payload.get("allowed", False)),
            "note": str(payload.get("note") or "")[:500],
            "company_domain": str(payload.get("company_domain") or "")[:255],
            "set_by": "admin",
            "set_at": datetime.now(timezone.utc).isoformat(),
        }
        return {"override": store.record_employer_override(employer_id, override)}

    @app.get("/api/v1/admin/models/rollback")
    async def admin_models(request: Request, caller: str = Depends(require_auth)) -> Any:
        admin_guard(request)
        entries = store.list_model_registry_entries()
        active = next((entry for entry in entries if entry.get("active")), None)
        return {"active": active, "models": entries}

    @app.post("/api/v1/admin/models/rollback")
    async def admin_models_rollback(request: Request, caller: str = Depends(require_auth)) -> Any:
        admin_guard(request)
        payload = await body(request)
        model_id = str(payload.get("model_id") or "").strip()
        if not model_id:
            return problem(400, "model_id required", "body must include model_id", "missing-model-id")
        result = store.activate_model(model_id)
        if result is None:
            return problem(404, "Unknown model", "model_id is not registered", "unknown-model")
        return {"rolled_back_to": result, "models": store.list_model_registry_entries()}

    @app.post("/api/v1/admin/temporal/replay", status_code=202)
    async def admin_temporal_replay(
        request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        admin_guard(request)
        payload = await body(request)
        workflow_id = str(payload.get("workflow_id") or "").strip()
        if not workflow_id or len(workflow_id) > 128:
            return problem(400, "workflow_id required", "body must include workflow_id", "missing-workflow-id")
        configured = bool(os.environ.get("TEMPORAL_HOST", "").strip())
        return {
            "status": "accepted",
            "dispatch": "queued" if configured else "unconfigured",
            "workflow_id": workflow_id,
            "run_id": str(payload.get("run_id") or "")[:128] or None,
            "requested_at": datetime.now(timezone.utc).isoformat(),
        }

    @app.get("/api/v1/admin/costs")
    async def admin_costs(request: Request, caller: str = Depends(require_auth)) -> Any:
        admin_guard(request)
        return {"costs": store.cost_summary(), "circuit": deps.budget.circuit_status()}

    # ------------------------------------------------------------------
    # Fractional engagements and capacity
    # ------------------------------------------------------------------
    def _engagement_payload(payload: Mapping[str, Any]) -> dict[str, Any]:
        exclusivity = str(payload.get("exclusivity") or "unknown").strip().lower()
        if exclusivity not in {"explicit", "non_exclusive", "unknown"}:
            raise ValueError("exclusivity must be explicit, non_exclusive or unknown")
        status = str(payload.get("status") or "active").strip().lower()
        if status not in {"proposed", "active", "paused", "ended"}:
            raise ValueError("status is invalid")
        try:
            weekly_hours = float(payload.get("weekly_hours") or 0)
        except (TypeError, ValueError) as exc:
            raise ValueError("weekly_hours must be a number") from exc
        if not 0 <= weekly_hours <= 168:
            raise ValueError("weekly_hours must be between 0 and 168")
        record = {
            "client_name": str(payload.get("client_name") or "").strip()[:200],
            "role_title": str(payload.get("role_title") or "").strip()[:200],
            "industry": str(payload.get("industry") or "").strip()[:120],
            "product": str(payload.get("product") or "").strip()[:120],
            "exclusivity": exclusivity,
            "weekly_hours": weekly_hours,
            "rate_amount": payload.get("rate_amount"),
            "rate_currency": str(payload.get("rate_currency") or "").upper()[:3] or None,
            "status": status,
            "summary": str(payload.get("summary") or "")[:4000],
        }
        if not record["client_name"]:
            raise ValueError("client_name is required")
        return record

    @app.get("/api/v1/engagements")
    async def engagements_list(
        caller: str = Depends(require_auth), budget_hours: float = 40.0
    ) -> Any:
        records = store.list_documents(caller, ENGAGEMENT_COLLECTION)
        active_hours = [
            float(record.get("weekly_hours") or 0)
            for record in records
            if record.get("status") == "active"
        ]
        return {
            "engagements": [_public_engagement(record) for record in records],
            "capacity": fractional.assess_capacity(float(budget_hours), active_hours),
        }

    def _public_engagement(record: Mapping[str, Any]) -> dict[str, Any]:
        return {key: value for key, value in record.items() if key != "_etag"}

    @app.post("/api/v1/engagements", status_code=201)
    async def engagements_create(request: Request, caller: str = Depends(require_auth)) -> Any:
        payload = await body(request)
        try:
            record = _engagement_payload(payload)
        except ValueError as exc:
            return problem(400, "Invalid engagement", str(exc), "invalid-engagement")
        engagement_id = str(uuid.uuid4())
        now = datetime.now(timezone.utc).isoformat()
        record.update(
            {
                "engagement_id": engagement_id,
                "created_at": now,
                "updated_at": now,
                "idempotency_key": str(payload.get("idempotency_key") or "")[:128] or None,
            }
        )
        record["_etag"] = _etag(record)
        store.upsert_document(caller, ENGAGEMENT_COLLECTION, engagement_id, record)
        return Response(
            content=json.dumps(_public_engagement(record), default=str),
            status_code=201,
            media_type="application/json",
            headers={"ETag": record["_etag"]},
        )

    @app.post("/api/v1/engagements/{engagement_id}/conflict-assessment")
    async def engagement_conflict(
        engagement_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        candidate_record = store.get_document(caller, ENGAGEMENT_COLLECTION, engagement_id)
        payload = await body(request, allow_empty=True)
        raw_candidate = payload.get("candidate")
        if candidate_record is None and not isinstance(raw_candidate, dict):
            return problem(404, "Unknown engagement", "no such engagement", "unknown-engagement")
        source = raw_candidate if isinstance(raw_candidate, dict) else candidate_record
        candidate = fractional.EngagementContext(
            industry=str(source.get("industry") or ""),
            product=str(source.get("product") or ""),
            exclusivity=str(source.get("exclusivity") or "unknown"),
        )
        active = []
        for record in store.list_documents(caller, ENGAGEMENT_COLLECTION):
            if record.get("engagement_id") == engagement_id or record.get("status") != "active":
                continue
            active.append(
                fractional.EngagementContext(
                    industry=str(record.get("industry") or ""),
                    product=str(record.get("product") or ""),
                    exclusivity=str(record.get("exclusivity") or "unknown"),
                )
            )
        return {
            "engagement_id": engagement_id,
            "active_engagements_compared": len(active),
            **fractional.assess_non_legal_conflict(candidate, active),
        }

    # ------------------------------------------------------------------
    # CASA-safe e-mail intel
    # ------------------------------------------------------------------
    @app.post("/api/v1/email-intel/connect", status_code=201)
    async def email_connect(request: Request, caller: str = Depends(require_auth)) -> Any:
        payload = await body(request)
        mode = str(payload.get("mode") or "forwarding").strip().lower()
        try:
            if mode == "imap":
                result = deps.email_intel.connect_imap(
                    caller,
                    host=str(payload.get("host") or ""),
                    port=int(payload.get("port") or 993),
                    username=str(payload.get("username") or ""),
                    password=str(payload.get("password") or ""),
                    use_ssl=bool(payload.get("use_ssl", True)),
                )
            elif mode == "forwarding":
                result = deps.email_intel.connect_forwarding(
                    caller, label=str(payload.get("label") or "")
                )
            else:
                return problem(
                    400,
                    "Invalid connection mode",
                    "mode must be imap or forwarding",
                    "invalid-email-mode",
                )
        except (ValueError, TypeError) as exc:
            return problem(400, "Invalid e-mail connection", str(exc), "invalid-email-connection")
        return result

    @app.delete("/api/v1/email-intel/revoke")
    async def email_revoke(
        request: Request, caller: str = Depends(require_auth)
    ) -> dict[str, Any]:
        params = request.query_params
        return deps.email_intel.revoke(caller, params.get("account_id"))

    @app.get("/api/v1/email-intel/events")
    async def email_events(
        caller: str = Depends(require_auth), limit: int = 100
    ) -> dict[str, Any]:
        return {"events": deps.email_intel.events(caller, limit=limit)}

    @app.get("/api/v1/email-intel/accounts")
    async def email_accounts(caller: str = Depends(require_auth)) -> dict[str, Any]:
        return {"accounts": deps.email_intel.accounts(caller)}

    # ------------------------------------------------------------------
    # Tailoring, fact-diff, exports
    # ------------------------------------------------------------------
    def _tailor_changes(
        job_description: str, master_facts: Sequence[str]
    ) -> list[dict[str, Any]]:
        jd_tokens = set(re.findall(r"[a-z][a-z0-9+#.-]{2,}", job_description.lower()))
        changes = []
        for fact in master_facts:
            text = str(fact).strip()
            if not text:
                continue
            fact_tokens = set(re.findall(r"[a-z][a-z0-9+#.-]{2,}", text.lower()))
            overlap = sorted(jd_tokens & fact_tokens)
            changes.append(
                {
                    "section": "experience",
                    "text": text,
                    "matched_keywords": overlap[:12],
                    "rationale": "verbatim profile fact ranked by job-description overlap",
                }
            )
        changes.sort(key=lambda item: (-len(item["matched_keywords"]), item["text"]))
        return changes

    @app.post("/api/v1/jobs/{job_id}/tailor")
    async def tailor_job(job_id: str, request: Request, caller: str = Depends(require_auth)) -> Any:
        payload = await body(request)
        job_description = str(payload.get("job_description") or "").strip()
        if len(job_description) < 20:
            return problem(
                400,
                "Job description required",
                "job_description must be at least 20 characters",
                "missing-job-description",
            )
        master_facts = payload.get("master_facts") or []
        if not isinstance(master_facts, list) or not master_facts:
            return problem(
                400,
                "Profile facts required",
                "master_facts must be a non-empty list of verified facts",
                "missing-master-facts",
            )
        try:
            deps.budget.charge(caller, "tailor", tier=_tier_for(store, caller))
        except DailyQuotaExceeded as exc:
            return problem(402, "Daily quota exhausted", str(exc), "daily-quota-exceeded", **exc.decision.as_dict())
        except PlatformBudgetExhausted as exc:
            return JSONResponse(
                status_code=503,
                content=exc.as_problem(instance=request.url.path),
                media_type=schemas.PROBLEM_JSON_CONTENT_TYPE,
            )

        changes = _tailor_changes(job_description, master_facts)
        claims = [change["text"] for change in changes]
        report = deps.factdiff.assess(claims, [str(f) for f in master_facts], scope=FactScope.CV)
        session_id = str(uuid.uuid4())
        now = datetime.now(timezone.utc).isoformat()
        session = {
            "session_id": session_id,
            "job_id": job_id,
            "changes": changes,
            "cover_letter": None,
            "fact_diff": report.as_dict(),
            "status": "draft" if report.passes() else "needs_review",
            "untrusted_job_description": wrap_untrusted(job_description, source="job_description"),
            "injection_findings": detect_injection(job_description),
            "created_at": now,
            "updated_at": now,
        }
        session["_etag"] = _etag(_public_tailoring(session))
        store.upsert_document(caller, TAILORING_COLLECTION, session_id, session)
        return Response(
            content=json.dumps(_public_tailoring(session), default=str),
            status_code=201,
            media_type="application/json",
            headers={"ETag": session["_etag"]},
        )

    def _require_application(caller: str, application_id: str) -> dict[str, Any]:
        record = store.get_application(caller, application_id)
        if record is None:
            raise HTTPException(status_code=404, detail="application not found")
        return record

    def _public_persona(record: Mapping[str, Any]) -> dict[str, Any]:
        public = {**PERSONA_DEFAULTS, **{key: value for key, value in record.items() if key != "_etag"}}
        return public

    def _parse_scheduled_at(value: Any) -> str | None:
        if value in (None, ""):
            return None
        try:
            parsed = datetime.fromisoformat(str(value).replace("Z", "+00:00"))
        except ValueError as exc:
            raise ValueError("scheduled_at must be an ISO-8601 timestamp") from exc
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        return parsed.astimezone(timezone.utc).isoformat()

    def _load_session(caller: str, session_id: str) -> dict[str, Any]:
        session = store.get_document(caller, TAILORING_COLLECTION, session_id)
        if session is None:
            raise HTTPException(status_code=404, detail="tailoring session not found")
        return session

    @app.get("/api/v1/tailoring/{session_id}")
    async def tailoring_get(session_id: str, caller: str = Depends(require_auth)) -> Any:
        session = _load_session(caller, session_id)
        return Response(
            content=json.dumps(_public_tailoring(session), default=str),
            status_code=200,
            media_type="application/json",
            headers={"ETag": session.get("_etag", _etag(_public_tailoring(session)))},
        )

    @app.patch("/api/v1/tailoring/{session_id}/changes")
    async def tailoring_changes(
        session_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        session = _load_session(caller, session_id)
        check_if_match(request, session.get("_etag", ""), required=True)
        payload = await body(request)
        changes = payload.get("changes")
        master_facts = payload.get("master_facts")
        if not isinstance(changes, list) or not changes:
            return problem(400, "Invalid changes", "changes must be a non-empty list", "invalid-changes")
        if not isinstance(master_facts, list) or not master_facts:
            return problem(
                400, "Invalid evidence", "master_facts must be a non-empty list", "invalid-evidence"
            )
        texts = [str(item.get("text") if isinstance(item, dict) else item) for item in changes]
        report = deps.factdiff.assess(texts, [str(f) for f in master_facts], scope=FactScope.CV)
        session["changes"] = changes
        session["fact_diff"] = report.as_dict()
        session["status"] = "draft" if report.passes() else "needs_review"
        session["updated_at"] = datetime.now(timezone.utc).isoformat()
        session["_etag"] = _etag(_public_tailoring(session))
        store.upsert_document(caller, TAILORING_COLLECTION, session_id, session)
        return Response(
            content=json.dumps(_public_tailoring(session), default=str),
            status_code=200,
            media_type="application/json",
            headers={"ETag": session["_etag"]},
        )

    @app.patch("/api/v1/tailoring/{session_id}/cover-letter")
    async def tailoring_cover_letter(
        session_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        session = _load_session(caller, session_id)
        check_if_match(request, session.get("_etag", ""), required=True)
        payload = await body(request)
        cover_letter = str(payload.get("cover_letter") or "").strip()
        if len(cover_letter) < 20:
            return problem(
                400, "Cover letter required", "cover_letter is too short", "invalid-cover-letter"
            )
        master_facts = payload.get("master_facts") or []
        role_facts = payload.get("role_facts") or []
        if not isinstance(master_facts, list) or not master_facts:
            return problem(400, "Invalid evidence", "master_facts is required", "invalid-evidence")
        if not isinstance(role_facts, list):
            return problem(400, "Invalid evidence", "role_facts must be a list", "invalid-evidence")
        report = deps.factdiff.assess(
            cover_letter,
            [str(f) for f in master_facts],
            scope=FactScope.COVER_LETTER,
            role_evidence=[str(f) for f in role_facts],
        )
        session["cover_letter"] = cover_letter
        session["fact_diff"] = report.as_dict()
        session["status"] = "draft" if report.passes() else "needs_review"
        session["updated_at"] = datetime.now(timezone.utc).isoformat()
        session["_etag"] = _etag(_public_tailoring(session))
        store.upsert_document(caller, TAILORING_COLLECTION, session_id, session)
        return Response(
            content=json.dumps(_public_tailoring(session), default=str),
            status_code=200,
            media_type="application/json",
            headers={"ETag": session["_etag"]},
        )

    @app.post("/api/v1/tailoring/{session_id}/approve")
    async def tailoring_approve(
        session_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        session = _load_session(caller, session_id)
        check_if_match(request, session.get("_etag", ""))
        report = session.get("fact_diff") or {}
        rate = float(report.get("unsupported_claim_rate") or 0.0)
        if rate > DEFAULT_FACTDIFF_THRESHOLD or report.get("scope_violations"):
            return problem(
                409,
                "Unsupported claims block approval",
                "every claim must be supported by profile evidence",
                "unsupported-claims",
                unsupported_claim_rate=rate,
                unsupported_claims=report.get("claims", []),
            )
        session["status"] = "approved"
        session["updated_at"] = datetime.now(timezone.utc).isoformat()
        session["approved_at"] = session["updated_at"]
        session["_etag"] = _etag(_public_tailoring(session))
        store.upsert_document(caller, TAILORING_COLLECTION, session_id, session)
        return Response(
            content=json.dumps(_public_tailoring(session), default=str),
            status_code=200,
            media_type="application/json",
            headers={"ETag": session["_etag"]},
        )

    def _store_export(caller: str, record: dict[str, Any], pdf: bytes | None, source: str) -> dict[str, Any]:
        export_id = record["export_id"]
        from .services.objectstore import export_key

        object_key = export_key(caller, export_id, content=pdf or source.encode("utf-8"))
        record["object_key"] = object_key
        if pdf:
            deps.object_store.put(object_key, pdf, content_type="application/pdf")
            record["presigned"] = deps.object_store.presigned_get(object_key).as_dict()
        record["_etag"] = _etag({k: v for k, v in record.items() if k != "_etag"})
        store.upsert_document(caller, EXPORT_COLLECTION, export_id, record)
        return record

    @app.post("/api/v1/cv-exports", status_code=201)
    async def cv_exports(request: Request, caller: str = Depends(require_auth)) -> Any:
        payload = await body(request)
        template = str(payload.get("template") or "modern")
        if template not in TEMPLATES:
            return problem(
                400, "Unknown template", f"template must be one of {sorted(TEMPLATES)}", "unknown-template"
            )
        resume = payload.get("resume")
        if not isinstance(resume, dict):
            return problem(400, "Resume required", "resume must be an object", "missing-resume")
        try:
            source, result = build_export(resume, template, compile=bool(payload.get("compile", True)))
        except ValueError as exc:
            return problem(400, "Invalid resume", str(exc), "invalid-resume")
        export_id = uuid.uuid4().hex
        record = {
            "export_id": export_id,
            "kind": "cv",
            "template": template,
            "source": source,
            "compile": result.as_dict(),
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        _store_export(caller, record, result.pdf_bytes, source)
        public = {key: value for key, value in record.items() if key != "_etag"}
        return Response(
            content=json.dumps(public, default=str),
            status_code=201,
            media_type="application/json",
            headers={"ETag": record["_etag"]},
        )

    @app.get("/api/v1/cv-exports/{export_id}")
    async def cv_export_get(export_id: str, caller: str = Depends(require_auth)) -> Any:
        record = store.get_document(caller, EXPORT_COLLECTION, export_id)
        if record is None:
            raise HTTPException(status_code=404, detail="export not found")
        public = {key: value for key, value in record.items() if key != "_etag"}
        return Response(
            content=json.dumps(public, default=str),
            status_code=200,
            media_type="application/json",
            headers={"ETag": record.get("_etag", "")},
        )

    @app.post("/api/v1/cv/export-pdf")
    async def cv_export_pdf(request: Request, caller: str = Depends(require_auth)) -> Any:
        """Compile a CV with Typst and return the PDF bytes plus the ATS report.

        A compiled export answers with ``application/pdf``; the ATS parse report
        rides in ``X-Ats-Report`` (base64 JSON) together with ``X-Ats-Score`` and
        ``X-Typst-Status``.  When Typst is unavailable the body is JSON with the
        deterministic ``source`` so the client can render its local fallback.
        """
        payload = await body(request)
        template = str(payload.get("template") or "modern")
        if template not in TEMPLATES:
            return problem(
                400, "Unknown template", f"template must be one of {sorted(TEMPLATES)}", "unknown-template"
            )
        resume = payload.get("resume")
        if not isinstance(resume, dict):
            return problem(400, "Resume required", "resume must be an object", "missing-resume")
        try:
            source, result = build_export(resume, template, compile=bool(payload.get("compile", True)))
        except ValueError as exc:
            return problem(400, "Invalid resume", str(exc), "invalid-resume")

        ats = result.ats or {}
        headers = {
            "X-Typst-Status": result.reason,
            "X-Typst-Template": template,
            "X-Source-Sha256": result.source_sha256,
            "X-Ats-Score": f"{float(ats.get('score') or 0.0):.4f}",
            "X-Ats-Report": base64.b64encode(
                json.dumps(ats, separators=(",", ":")).encode("utf-8")
            ).decode("ascii"),
        }
        if result.ok and result.pdf_bytes is not None:
            return Response(
                content=result.pdf_bytes,
                status_code=200,
                media_type="application/pdf",
                headers=headers,
            )
        return JSONResponse(
            status_code=200,
            content={
                "ok": False,
                "reason": result.reason,
                "template": template,
                "source_sha256": result.source_sha256,
                "source": source,
                "ats": ats,
            },
            headers=headers,
        )

    # ------------------------------------------------------------------
    # Semantic CV parsing (LLM-backed)
    # ------------------------------------------------------------------
    @app.post("/api/v1/cv/parse")
    async def parse_cv_semantic(
        req: CvParseRequest, caller: str = Depends(require_auth)
    ) -> Any:
        raw_text = (req.text or "").strip()
        if len(raw_text) < 40:
            return {"error": "CV text too short"}

        email = next(
            iter(re.findall(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}", raw_text)),
            "",
        )
        phone = next(iter(re.findall(r"\+?\d[\d\s\-()]{7,}\d", raw_text)), "")
        linkedin = next(
            iter(
                re.findall(
                    r"https?://(?:[a-z]{2,3}\.)?linkedin\.com/in/[^\s)>\]]+",
                    raw_text,
                    re.I,
                )
            ),
            "",
        )

        from .services import llm_router as _lr_mod

        _LLMRouter = LLMRouter
        _default_providers_fn = _default_providers
        _PIIVault = PIIVault
        _TaskClass = TaskClass
        if globals().get("LLMRouter") is not _ORIGINAL_LLMROUTER:
            _LLMRouter = globals()["LLMRouter"]
        elif _lr_mod.LLMRouter is not _ORIGINAL_LLMROUTER:
            _LLMRouter = _lr_mod.LLMRouter
        if globals().get("_default_providers") is not _ORIGINAL_DEFAULT_PROVIDERS:
            _default_providers_fn = globals()["_default_providers"]
        elif _lr_mod._default_providers is not _ORIGINAL_DEFAULT_PROVIDERS:
            _default_providers_fn = _lr_mod._default_providers
        if globals().get("PIIVault") is not _ORIGINAL_PIIVAULT:
            _PIIVault = globals()["PIIVault"]
        elif _lr_mod.PIIVault is not _ORIGINAL_PIIVAULT:
            _PIIVault = _lr_mod.PIIVault
        if globals().get("TaskClass") is not _ORIGINAL_TASKCLASS:
            _TaskClass = globals()["TaskClass"]
        elif _lr_mod.TaskClass is not _ORIGINAL_TASKCLASS:
            _TaskClass = _lr_mod.TaskClass

        vault = _PIIVault()
        safe_text = vault.strip(raw_text)[:14000]

        router = _LLMRouter(_default_providers_fn(), max_attempts=1, timeout=20.0)
        result = await router.execute(
            _TaskClass.PUBLIC_JD,
            safe_text,
            system_prompt=CV_PARSE_SYSTEM,
            instruction=(
                "Parse this CV into JSON with keys: full_name, headline, location, "
                "summary, target_roles, skills, experiences, education, certifications."
            ),
            temperature=0.0,
            max_tokens=2000,
        )

        cleaned = re.sub(r"^```(?:json)?\s*|\s*```$", "", result.text.strip(), flags=re.M)
        data = json.loads(cleaned)

        low_src = raw_text.lower()
        data["contact_email"] = email
        data["phone"] = phone
        data["linkedin_url"] = linkedin
        data["skills"] = [
            s
            for s in data.get("skills", [])
            if isinstance(s, str)
            and 2 <= len(s.strip()) <= 45
            and s.strip().lower() in low_src
        ][:40]
        data["parser"] = f"llm:{result.provider.name}:{result.provider.model}"
        return data

    # ------------------------------------------------------------------
    # Annex A1 career personas
    # ------------------------------------------------------------------
    @app.get("/api/v1/personas")
    async def personas_list(caller: str = Depends(require_auth)) -> dict[str, Any]:
        return {"personas": [_public_persona(r) for r in store.list_personas(caller)]}

    @app.post("/api/v1/personas", status_code=201)
    async def personas_create(request: Request, caller: str = Depends(require_auth)) -> Any:
        payload = await body(request)
        try:
            record = store.create_persona(caller, payload)
        except ValueError as exc:
            return problem(400, "Invalid persona", str(exc), "invalid-persona")
        public = _public_persona(record)
        deps.event_bus.publish(caller, "persona.created", {"persona_id": public["persona_id"]})
        return Response(
            content=json.dumps(public, default=str),
            status_code=201,
            media_type="application/json",
            headers={"ETag": _etag(public)},
        )

    @app.patch("/api/v1/personas/{persona_id}")
    async def personas_patch(
        persona_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        payload = await body(request)
        try:
            record = store.update_persona(caller, persona_id, payload)
        except ValueError as exc:
            return problem(400, "Invalid persona", str(exc), "invalid-persona")
        if record is None:
            return problem(404, "Unknown persona", "no such persona", "unknown-persona")
        public = _public_persona(record)
        deps.event_bus.publish(caller, "persona.updated", {"persona_id": public["persona_id"]})
        return Response(
            content=json.dumps(public, default=str),
            status_code=200,
            media_type="application/json",
            headers={"ETag": _etag(public)},
        )

    @app.post("/api/v1/personas/{persona_id}/activate")
    async def personas_activate(persona_id: str, caller: str = Depends(require_auth)) -> Any:
        record = store.activate_persona(caller, persona_id)
        if record is None:
            return problem(404, "Unknown persona", "no such persona", "unknown-persona")
        public = _public_persona(record)
        deps.event_bus.publish(caller, "persona.activated", {"persona_id": public["persona_id"]})
        return {"persona": public}

    # ------------------------------------------------------------------
    # War Room interviews, offers and outreach
    # ------------------------------------------------------------------
    @app.post("/api/v1/applications/{application_id}/interviews", status_code=201)
    async def interviews_create(
        application_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        _require_application(caller, application_id)
        payload = await body(request)
        try:
            record = store.create_interview(
                caller,
                application_id,
                {
                    "round_name": payload.get("round_name"),
                    "scheduled_at": _parse_scheduled_at(payload.get("scheduled_at")),
                    "payload": payload.get("payload") if isinstance(payload.get("payload"), dict) else {},
                },
            )
        except ValueError as exc:
            return problem(400, "Invalid interview", str(exc), "invalid-interview")
        deps.event_bus.publish(
            caller, "interview.created", {"application_id": application_id, "interview_id": record["interview_id"]}
        )
        return record

    @app.patch("/api/v1/applications/{application_id}/interviews/{interview_id}")
    async def interviews_patch(
        application_id: str,
        interview_id: str,
        request: Request,
        caller: str = Depends(require_auth),
    ) -> Any:
        _require_application(caller, application_id)
        payload = await body(request)
        patch: dict[str, Any] = {}
        for key in ("round_name", "payload"):
            if key in payload:
                patch[key] = payload[key]
        if "scheduled_at" in payload:
            try:
                patch["scheduled_at"] = _parse_scheduled_at(payload.get("scheduled_at"))
            except ValueError as exc:
                return problem(400, "Invalid interview", str(exc), "invalid-interview")
        try:
            record = store.update_interview(caller, application_id, interview_id, patch)
        except ValueError as exc:
            return problem(400, "Invalid interview", str(exc), "invalid-interview")
        if record is None:
            return problem(404, "Unknown interview", "no such interview", "unknown-interview")
        deps.event_bus.publish(
            caller, "interview.updated", {"application_id": application_id, "interview_id": interview_id}
        )
        return record

    @app.post("/api/v1/applications/{application_id}/offers", status_code=201)
    async def offers_create(
        application_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        _require_application(caller, application_id)
        payload = await body(request)
        compensation = payload.get("compensation")
        if not isinstance(compensation, dict) or not compensation:
            return problem(
                400, "Invalid offer", "compensation must be a non-empty object", "invalid-offer"
            )
        record = store.create_offer(
            caller,
            application_id,
            {
                "compensation": compensation,
                "payload": payload.get("payload") if isinstance(payload.get("payload"), dict) else {},
            },
        )
        deps.event_bus.publish(
            caller, "offer.created", {"application_id": application_id, "offer_id": record["offer_id"]}
        )
        return record

    @app.post("/api/v1/applications/{application_id}/outreach-drafts", status_code=201)
    async def outreach_drafts_create(
        application_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        _require_application(caller, application_id)
        payload = await body(request)
        try:
            record = store.create_outreach_draft(
                caller,
                application_id,
                {
                    "content": payload.get("content"),
                    "status": payload.get("status"),
                    "payload": payload.get("payload") if isinstance(payload.get("payload"), dict) else {},
                },
            )
        except ValueError as exc:
            return problem(400, "Invalid outreach draft", str(exc), "invalid-outreach-draft")
        deps.event_bus.publish(
            caller, "outreach.draft.created", {"application_id": application_id, "draft_id": record["draft_id"]}
        )
        return record

    @app.patch("/api/v1/applications/{application_id}/outreach-drafts/{draft_id}")
    async def outreach_drafts_patch(
        application_id: str,
        draft_id: str,
        request: Request,
        caller: str = Depends(require_auth),
    ) -> Any:
        _require_application(caller, application_id)
        payload = await body(request)
        patch: dict[str, Any] = {}
        for key in ("content", "status", "payload"):
            if key in payload:
                patch[key] = payload[key]
        try:
            record = store.update_outreach_draft(
                caller, application_id, draft_id, patch
            )
        except ValueError as exc:
            return problem(400, "Invalid outreach draft", str(exc), "invalid-outreach-draft")
        if record is None:
            return problem(404, "Unknown outreach draft", "no such draft", "unknown-outreach-draft")
        deps.event_bus.publish(
            caller, "outreach.draft.updated", {"application_id": application_id, "draft_id": draft_id}
        )
        return record

    @app.post("/api/v1/applications/{application_id}/outreach-events", status_code=201)
    async def outreach_events_create(
        application_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        _require_application(caller, application_id)
        payload = await body(request)
        try:
            record = store.record_outreach_event(
                caller,
                application_id,
                {
                    "draft_id": payload.get("draft_id"),
                    "event_type": payload.get("event_type"),
                    "payload": payload.get("payload") if isinstance(payload.get("payload"), dict) else {},
                },
            )
        except ValueError as exc:
            return problem(400, "Invalid outreach event", str(exc), "invalid-outreach-event")
        deps.event_bus.publish(
            caller,
            "outreach.event.recorded",
            {"application_id": application_id, "event_id": record["event_id"]},
        )
        return record

    @app.get("/api/v1/personas/{persona_id}")
    async def personas_get(persona_id: str, caller: str = Depends(require_auth)) -> Any:
        record = store.get_persona(caller, persona_id)
        if record is None:
            return problem(404, "Unknown persona", "no such persona", "unknown-persona")
        return _public_persona(record)

    @app.delete("/api/v1/personas/{persona_id}", status_code=204, response_model=None)
    async def personas_delete(persona_id: str, caller: str = Depends(require_auth)) -> Response:
        deleted = store.delete_persona(caller, persona_id)
        if not deleted:
            return problem(404, "Unknown persona", "no such persona", "unknown-persona")
        deps.event_bus.publish(caller, "persona.deleted", {"persona_id": persona_id})
        return Response(status_code=204)

    @app.get("/api/v1/applications/{application_id}/interviews")
    async def interviews_list(
        application_id: str, caller: str = Depends(require_auth)
    ) -> dict[str, Any]:
        _require_application(caller, application_id)
        return {"interviews": store.list_interviews(caller, application_id)}

    @app.get("/api/v1/applications/{application_id}/interviews/{interview_id}")
    async def interviews_get(
        application_id: str, interview_id: str, caller: str = Depends(require_auth)
    ) -> Any:
        _require_application(caller, application_id)
        record = store.get_interview(caller, application_id, interview_id)
        if record is None:
            return problem(404, "Unknown interview", "no such interview", "unknown-interview")
        return record

    @app.delete("/api/v1/applications/{application_id}/interviews/{interview_id}", status_code=204, response_model=None)
    async def interviews_delete(
        application_id: str, interview_id: str, caller: str = Depends(require_auth)
    ) -> Response:
        _require_application(caller, application_id)
        deleted = store.delete_interview(caller, application_id, interview_id)
        if not deleted:
            return problem(404, "Unknown interview", "no such interview", "unknown-interview")
        deps.event_bus.publish(
            caller, "interview.deleted", {"application_id": application_id, "interview_id": interview_id}
        )
        return Response(status_code=204)

    @app.get("/api/v1/applications/{application_id}/offers")
    async def offers_list(
        application_id: str, caller: str = Depends(require_auth)
    ) -> dict[str, Any]:
        _require_application(caller, application_id)
        return {"offers": store.list_offers(caller, application_id)}

    @app.patch("/api/v1/applications/{application_id}/offers/{offer_id}")
    async def offers_patch(
        application_id: str,
        offer_id: str,
        request: Request,
        caller: str = Depends(require_auth),
    ) -> Any:
        _require_application(caller, application_id)
        payload = await body(request)
        patch: dict[str, Any] = {}
        for key in ("compensation", "payload"):
            if key in payload:
                patch[key] = payload[key]
        record = store.update_offer(caller, application_id, offer_id, patch)
        if record is None:
            return problem(404, "Unknown offer", "no such offer", "unknown-offer")
        deps.event_bus.publish(
            caller, "offer.updated", {"application_id": application_id, "offer_id": offer_id}
        )
        return record

    @app.delete("/api/v1/applications/{application_id}/offers/{offer_id}", status_code=204, response_model=None)
    async def offers_delete(
        application_id: str, offer_id: str, caller: str = Depends(require_auth)
    ) -> Response:
        _require_application(caller, application_id)
        deleted = store.delete_offer(caller, application_id, offer_id)
        if not deleted:
            return problem(404, "Unknown offer", "no such offer", "unknown-offer")
        deps.event_bus.publish(
            caller, "offer.deleted", {"application_id": application_id, "offer_id": offer_id}
        )
        return Response(status_code=204)

    @app.get("/api/v1/applications/{application_id}/outreach-drafts")
    async def outreach_drafts_list(
        application_id: str, caller: str = Depends(require_auth)
    ) -> dict[str, Any]:
        _require_application(caller, application_id)
        return {"outreach_drafts": store.list_outreach_drafts(caller, application_id)}

    @app.delete("/api/v1/applications/{application_id}/outreach-drafts/{draft_id}", status_code=204, response_model=None)
    async def outreach_drafts_delete(
        application_id: str, draft_id: str, caller: str = Depends(require_auth)
    ) -> Response:
        _require_application(caller, application_id)
        deleted = store.delete_outreach_draft(caller, application_id, draft_id)
        if not deleted:
            return problem(404, "Unknown outreach draft", "no such draft", "unknown-outreach-draft")
        deps.event_bus.publish(
            caller, "outreach.draft.deleted", {"application_id": application_id, "draft_id": draft_id}
        )
        return Response(status_code=204)

    # ------------------------------------------------------------------
    # Real-time in-app alerts (Server-Sent Events)
    # ------------------------------------------------------------------
    @app.get("/api/v1/events/stream")
    async def events_stream(request: Request, caller: str = Depends(require_auth)) -> Any:
        from fastapi.responses import StreamingResponse

        async def event_source():
            queue = deps.event_bus.subscribe(caller)
            try:
                yield ": connected\n\n"
                while True:
                    if await request.is_disconnected():
                        break
                    try:
                        event = await asyncio.wait_for(
                            queue.get(), timeout=SSE_HEARTBEAT_SECONDS
                        )
                    except asyncio.TimeoutError:
                        yield ": keepalive\n\n"
                        continue
                    yield (
                        f"id: {event['event_id']}\n"
                        f"event: {event['type']}\n"
                        f"data: {json.dumps(event, default=str)}\n\n"
                    )
            finally:
                deps.event_bus.unsubscribe(caller, queue)

        return StreamingResponse(
            event_source(),
            media_type="text/event-stream",
            headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
        )

    @app.post("/api/v1/cover-letter-exports", status_code=201)
    async def cover_letter_exports(request: Request, caller: str = Depends(require_auth)) -> Any:
        payload = await body(request)
        session_id = str(payload.get("session_id") or "").strip()
        session = _load_session(caller, session_id) if session_id else None
        body_text = str(payload.get("body") or (session or {}).get("cover_letter") or "").strip()
        if len(body_text) < 20:
            return problem(
                400, "Cover letter required", "body is too short", "missing-cover-letter"
            )
        paragraphs = [p for p in re.split(r"\n{2,}", body_text) if p.strip()]
        template = str(payload.get("template") or "classic")
        source = render_cover_letter(
            full_name=str(payload.get("full_name") or "Candidate")[:120],
            company=str(payload.get("company") or "")[:120],
            role=str(payload.get("role") or "")[:120],
            body=paragraphs,
            template=template,
        )
        if bool(payload.get("compile", True)):
            result = compile_pdf(source, template=template)
        else:
            result = CompileResult(
                ok=False,
                reason="compile_skipped",
                source_sha256=hashlib.sha256(source.encode("utf-8")).hexdigest(),
                template=template,
            )
        export_id = uuid.uuid4().hex
        record = {
            "export_id": export_id,
            "kind": "cover_letter",
            "template": template,
            "source": source,
            "compile": result.as_dict(),
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        _store_export(caller, record, result.pdf_bytes, source)
        public = {key: value for key, value in record.items() if key != "_etag"}
        return Response(
            content=json.dumps(public, default=str),
            status_code=201,
            media_type="application/json",
            headers={"ETag": record["_etag"]},
        )

    @app.post("/api/v1/cv-uploads", status_code=201)
    async def cv_uploads(
        request: Request,
        caller: str = Depends(require_auth),
        file: UploadFile = File(...),
    ) -> Any:
        data = await file.read(MAX_UPLOAD_BYTES + 1)
        if len(data) > MAX_UPLOAD_BYTES:
            return problem(413, "File too large", "uploads are capped at 10 MB", "upload-too-large")
        try:
            validated = validate_cv_upload(
                filename=file.filename, content_type=file.content_type, data=data
            )
        except ValueError as exc:
            return problem(415, "Unsupported upload", str(exc), "unsupported-upload")
        try:
            deps.budget.charge(caller, "cv_upload", tier=_tier_for(store, caller))
        except DailyQuotaExceeded as exc:
            return problem(402, "Daily quota exhausted", str(exc), "daily-quota-exceeded", **exc.decision.as_dict())
        try:
            sanitized, report = sanitize_document(validated.kind, data)
        except UnsafeDocument as exc:
            return problem(415, "Unsafe document", str(exc), "unsafe-document")
        return {"upload": report.as_dict(), "kind": validated.kind, "size": len(sanitized)}

    # ------------------------------------------------------------------
    # War Room applications (persisted, 18-state log)
    # ------------------------------------------------------------------
    @app.get("/api/v1/applications")
    async def applications_list(caller: str = Depends(require_auth)) -> dict[str, Any]:
        return {"applications": store.list_applications(caller)}

    @app.post("/api/v1/applications", status_code=201)
    async def applications_create(request: Request, caller: str = Depends(require_auth)) -> Any:
        payload = await body(request)
        stage = str(payload.get("stage") or "Discovered")
        try:
            schemas.ApplicationStage(stage)
        except ValueError:
            return problem(400, "Invalid stage", "stage is not one of the 18 canonical stages", "invalid-stage")
        record = store.create_application(
            caller,
            job_id=str(payload.get("job_id") or "")[:200] or None,
            company=str(payload.get("company") or "")[:200] or None,
            title=str(payload.get("title") or "")[:200] or None,
            persona_id=str(payload.get("persona_id") or "") or None,
            stage=stage,
            metadata=payload.get("metadata") if isinstance(payload.get("metadata"), dict) else {},
        )
        deps.event_bus.publish(
            caller, "application.created", {"application_id": record["application_id"]}
        )
        return record

    @app.get("/api/v1/applications/{application_id}/events")
    async def application_events(
        application_id: str, caller: str = Depends(require_auth)
    ) -> Any:
        record = store.get_application(caller, application_id)
        if record is None:
            raise HTTPException(status_code=404, detail="application not found")
        return {"events": store.list_application_events(caller, application_id)}

    @app.get("/api/v1/applications/{application_id}")
    async def application_get(application_id: str, caller: str = Depends(require_auth)) -> Any:
        record = store.get_application(caller, application_id)
        if record is None:
            raise HTTPException(status_code=404, detail="application not found")
        return record

    @app.post("/api/v1/applications/{application_id}/stage")
    async def application_stage(
        application_id: str, request: Request, caller: str = Depends(require_auth)
    ) -> Any:
        payload = await body(request)
        to_stage = str(payload.get("to_stage") or "")
        try:
            updated = store.update_application_stage(
                caller,
                application_id,
                to_stage,
                actor=str(payload.get("actor") or "user")[:64],
                metadata=payload.get("metadata") if isinstance(payload.get("metadata"), dict) else {},
            )
        except schemas.InvalidStageTransition as exc:
            return JSONResponse(
                status_code=409,
                content=exc.as_problem(instance=request.url.path),
                media_type=schemas.PROBLEM_JSON_CONTENT_TYPE,
            )
        except ValueError:
            return problem(400, "Invalid stage", "to_stage is not a canonical stage", "invalid-stage")
        if updated is None:
            raise HTTPException(status_code=404, detail="application not found")
        deps.event_bus.publish(
            caller,
            "application.stage_changed",
            {"application_id": application_id, "to_stage": updated.get("stage")},
        )
        return updated

    # ------------------------------------------------------------------
    # Consent
    # ------------------------------------------------------------------
    @app.post("/api/v1/privacy/consent", status_code=201)
    async def privacy_consent(request: Request, caller: str = Depends(require_auth)) -> Any:
        payload = await body(request)
        purpose = str(payload.get("purpose") or "").strip()
        policy_version = str(payload.get("policy_version") or "").strip()
        if not purpose or not policy_version:
            return problem(
                400,
                "Consent record incomplete",
                "purpose and policy_version are required",
                "invalid-consent",
            )
        record = {
            "consent_id": str(uuid.uuid4()),
            "purpose": purpose[:120],
            "granted": bool(payload.get("granted", False)),
            "policy_version": policy_version[:40],
            "evidence": payload.get("evidence") if isinstance(payload.get("evidence"), dict) else {},
            "created_at": datetime.now(timezone.utc).isoformat(),
        }
        store.upsert_document(caller, CONSENT_COLLECTION, record["consent_id"], record)
        return record

    @app.get("/api/v1/privacy/consent")
    async def privacy_consent_list(caller: str = Depends(require_auth)) -> dict[str, Any]:
        return {"consents": store.list_documents(caller, CONSENT_COLLECTION)}

    # ------------------------------------------------------------------
    # Intel read endpoints (live aggregation over tenant data)
    # ------------------------------------------------------------------
    from .services import intel as intel_service

    def _feed_jobs(caller: str) -> list[dict[str, Any]]:
        return [job for job in store.get_feed(caller) if isinstance(job, dict)]

    @app.get("/api/v1/intel/salary")
    async def intel_salary_get(
        caller: str = Depends(require_auth), currency: str = ""
    ) -> dict[str, Any]:
        salaries = []
        for job in _feed_jobs(caller):
            try:
                value = float(job.get("salary_mid") or job.get("salary_max") or 0)
            except (TypeError, ValueError):
                value = 0.0
            if value > 0:
                salaries.append(value)
        result = intel_service.salary_quantiles(salaries)
        result["currency"] = (currency or "USD").upper()
        return result

    @app.get("/api/v1/intel/companies")
    async def intel_companies_get(caller: str = Depends(require_auth)) -> dict[str, Any]:
        counts: dict[str, int] = {}
        for job in _feed_jobs(caller):
            name = str(job.get("company") or "unknown").strip() or "unknown"
            counts[name] = counts.get(name, 0) + 1
        companies = [
            {"company": name, "job_count": count}
            for name, count in sorted(counts.items(), key=lambda item: (-item[1], item[0]))
        ]
        return {"companies": companies, "sample_size": sum(counts.values())}

    @app.get("/api/v1/intel/conversion")
    async def intel_conversion_get(caller: str = Depends(require_auth)) -> dict[str, Any]:
        stages = [str(app.get("stage") or "") for app in store.list_applications(caller)]
        result = intel_service.conversion_funnel(stages)
        result["applications"] = len(stages)
        return result

    # ------------------------------------------------------------------
    # Admin Operations Console (server-rendered HTML + HTMX, no build step)
    # ------------------------------------------------------------------
    def console_guard(request: Request) -> None:
        """Admin token, or the ``saga_admin_role`` header, admits the console."""
        role_supplied = str(request.headers.get("x-saga-admin-role", "")).strip()
        role_expected = os.environ.get("SAGA_ADMIN_ROLE", "saga_admin_role").strip() or "saga_admin_role"
        if role_supplied and hmac.compare_digest(role_supplied, role_expected):
            return
        admin_guard(request)

    def _console_snapshot() -> dict[str, Any]:
        def _safe(method: str, *args: Any, **kwargs: Any) -> Any:
            handler = getattr(store, method, None)
            if handler is None:
                return None
            try:
                return handler(*args, **kwargs)
            except Exception:  # noqa: BLE001 - console must render degraded, not fail
                return None

        return {
            "sources": _safe("list_source_entries") or [],
            "quarantine": _safe("list_quarantine", status="open") or [],
            "overrides": _safe("list_employer_overrides") or [],
            "models": _safe("list_model_registry_entries") or [],
            "costs": _safe("cost_summary") or {},
        }

    def _console_response(request: Request) -> Any:
        from fastapi.responses import HTMLResponse

        console_guard(request)
        snapshot = _console_snapshot()
        snapshot["generated_at"] = datetime.now(timezone.utc).isoformat(timespec="seconds")
        return HTMLResponse(render_admin_console(snapshot))

    @app.get("/admin/console")
    async def admin_console(request: Request) -> Any:
        return _console_response(request)

    @app.get("/api/v1/admin/console")
    async def admin_console_v1(request: Request) -> Any:
        return _console_response(request)


DEFAULT_FACTDIFF_THRESHOLD = 0.001


# ---------------------------------------------------------------------------
# Admin Operations Console rendering (pure stdlib, importable without FastAPI)
# ---------------------------------------------------------------------------


def _html(value: Any) -> str:
    return (
        str("" if value is None else value)
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace('"', "&quot;")
        .replace("'", "&#39;")
    )


def _table(headers: Sequence[str], rows: Sequence[Sequence[Any]], *, empty: str) -> str:
    if not rows:
        return f'<p class="oc-muted">{_html(empty)}</p>'
    head = "".join(f"<th>{_html(header)}</th>" for header in headers)
    body = "".join(
        "<tr>" + "".join(f"<td>{_html(cell)}</td>" for cell in row) + "</tr>" for row in rows
    )
    return f'<div class="scroll"><table><thead><tr>{head}</tr></thead><tbody>{body}</tbody></table></div>'


def render_admin_console(snapshot: Mapping[str, Any]) -> str:
    """Render the five operations panels from a snapshot mapping.

    Zero JavaScript is required: the page is complete HTML.  When HTMX is
    available it refreshes the ``#console`` element every 30 seconds; without
    it the browser still shows the initial server render.
    """
    sources = snapshot.get("sources") or []
    quarantine = snapshot.get("quarantine") or []
    overrides = snapshot.get("overrides") or []
    models = snapshot.get("models") or []
    costs = snapshot.get("costs") or {}

    source_rows = [
        [
            record.get("source_id"),
            record.get("domain"),
            record.get("tier"),
            record.get("connector_type"),
            record.get("terms_status"),
            record.get("health_status"),
        ]
        for record in sources
        if isinstance(record, Mapping)
    ]
    quarantine_rows = [
        [
            record.get("quarantine_id"),
            record.get("source_id") or record.get("domain"),
            record.get("reason"),
            record.get("status"),
            record.get("created_at"),
        ]
        for record in quarantine
        if isinstance(record, Mapping)
    ]
    override_rows = []
    for record in overrides:
        if not isinstance(record, Mapping):
            continue
        payload = record.get("override_json")
        payload = payload if isinstance(payload, Mapping) else record
        override_rows.append(
            [
                record.get("employer_id"),
                "allowed" if payload.get("allowed") else "blocked",
                payload.get("company_domain"),
                payload.get("note"),
                payload.get("set_at") or record.get("updated_at"),
            ]
        )
    model_rows = [
        [
            record.get("model_id"),
            record.get("version"),
            "active" if record.get("active") else "inactive",
            record.get("ndcg10", record.get("baseline_ndcg10")),
            record.get("created_at"),
        ]
        for record in models
        if isinstance(record, Mapping)
    ]
    active_models = [record for record in models if isinstance(record, Mapping) and record.get("active")]
    active_model = active_models[0].get("model_id") if active_models else "none"

    month_total = (
        costs.get("month_total", costs.get("total_usd", costs.get("total", 0)))
        if isinstance(costs, Mapping)
        else 0
    )
    by_action = costs.get("by_action") if isinstance(costs, Mapping) else {}
    cost_rows = [
        [action, quantity]
        for action, quantity in sorted((by_action or {}).items())
    ] if isinstance(by_action, Mapping) else []
    if not cost_rows and isinstance(costs, Mapping):
        cost_rows = [[key, value] for key, value in sorted(costs.items()) if key != "by_action"]

    return f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="refresh" content="60">
<title>ApplyAllAI — Admin Operations Console</title>
<script src="https://unpkg.com/htmx.org@1.9.12/dist/htmx.min.js" defer></script>
<style>
:root {{ color-scheme: light dark; --line: #8884; --muted: #6b7280; }}
body {{ font: 15px/1.45 system-ui, -apple-system, Segoe UI, sans-serif; margin: 0; padding: 24px; }}
h1 {{ font-size: 1.35rem; margin: 0 0 4px; }}
h2 {{ font-size: 1rem; margin: 0 0 10px; }}
.oc-muted {{ color: var(--muted); }}
.grid {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(320px, 1fr)); gap: 16px; margin-top: 16px; }}
.panel {{ border: 1px solid var(--line); border-radius: 10px; padding: 14px; }}
.scroll {{ overflow-x: auto; }}
table {{ border-collapse: collapse; width: 100%; font-size: 0.85rem; }}
th, td {{ text-align: left; padding: 6px 8px; border-bottom: 1px solid var(--line); white-space: nowrap; }}
th {{ font-weight: 600; }}
.badge {{ display: inline-block; border: 1px solid var(--line); border-radius: 999px; padding: 2px 9px; font-size: 0.78rem; }}
</style>
</head>
<body>
<div id="console" hx-get="/admin/console" hx-trigger="every 30s" hx-select="#console" hx-swap="outerHTML">
<header>
<h1>Admin Operations Console</h1>
<p class="oc-muted">Generated {_html(snapshot.get("generated_at", ""))} · active model
<span class="badge">{_html(active_model)}</span> · month cost
<span class="badge">{_html(month_total)}</span></p>
</header>
<main class="grid">
<section class="panel" id="source-health">
<h2>Source Health</h2>
{_table(("Source", "Domain", "Tier", "Connector", "Terms", "Health"), source_rows, empty="No registered sources.")}
</section>
<section class="panel" id="quarantine">
<h2>Quarantine Queue</h2>
{_table(("ID", "Source", "Reason", "Status", "Created"), quarantine_rows, empty="Quarantine is empty.")}
</section>
<section class="panel" id="employer-overrides">
<h2>Employer Overrides</h2>
{_table(("Employer", "Decision", "Domain", "Note", "Set at"), override_rows, empty="No overrides recorded.")}
</section>
<section class="panel" id="model-rollback">
<h2>Model Rollback</h2>
{_table(("Model", "Version", "State", "NDCG@10", "Registered"), model_rows, empty="No models registered.")}
</section>
<section class="panel" id="cost-ledger">
<h2>Cohort Cost Ledger</h2>
{_table(("Bucket", "Amount"), cost_rows, empty="No cost entries recorded.")}
</section>
</main>
</div>
</body>
</html>"""
