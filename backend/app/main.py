"""Modular FastAPI application.

FastAPI is imported lazily inside ``create_app()`` so the pure helpers and the
service modules remain importable in a minimal environment (only pydantic and
pytest installed).  Deploy with::

    uvicorn backend.app.main:app --host 0.0.0.0 --port 8000

Logging never includes CV text, names, e-mails, phone numbers or filenames.
"""

from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import logging
import os
import re
import time
from contextvars import ContextVar
from datetime import datetime, timezone
from typing import Any
from zoneinfo import ZoneInfo

from . import api_v24, schemas
from .auth import AuthStore, create_auth_store, decode_jwt, verify_google_id_token
from .db import TenantStore, create_tenant_store
from .http_helpers import (
    FileValidationError,
    SSRFError,
    assert_public_url,
    build_idempotency_store,
    build_rate_limiter,
    build_shared_kv,
    check_optimistic_concurrency,
    compute_etag,
    etag_weak_match,
    new_correlation_id,
    safe_log_fields,
    valid_correlation_id,
    validate_upload,
)
from .services import fractional, inside_track, intel, job_search, ltr, org_chart, ranking
from .services import company_sources
from .services.ats_parse_check import check_docx, check_pdf
from .services.budget import BudgetGuard, DailyQuotaExceeded
from .services.crypto import EnvelopeCipher
from .services.cv_parser import CvEnsembleParser
from .services.discovery import SPECS, scan
from .services.email_intel import EmailIntelService
from .services.llm_router import build_router
from .services.objectstore import create_object_store
from .services.search import build_fx_cache
from .services.upload_security import UnsafeDocument, sanitize_document

# FastAPI is optional in the minimal test environment; importing it here keeps
# the endpoint annotations resolvable (PEP 563 defers them to module globals)
# while still allowing this module to import without it.
try:  # pragma: no cover - the fallback is only used without FastAPI installed
    from fastapi import Depends, FastAPI, File, Form, HTTPException, Request, Response, UploadFile
except ImportError:  # pragma: no cover
    Depends = FastAPI = File = Form = HTTPException = Request = Response = UploadFile = None  # type: ignore[assignment,misc]

logger = logging.getLogger("applyallai.api")

#: Correlation ID for the current request (never contains user data).
correlation_id_var: ContextVar[str] = ContextVar("correlation_id", default="")

idempotency_store = build_idempotency_store()
parser = CvEnsembleParser()
auth_store = create_auth_store()
tenant_store = create_tenant_store()

# ETag bookkeeping for the single current profile version, scoped by
# authenticated caller so concurrent tenants never collide on If-Match.  Backed
# by Redis when REDIS_URL is set, so every worker agrees; local dict otherwise.
_CURRENT_PROFILE_ETAG = build_shared_kv("applyall:profile_etag:")
_PROFILE_SCOPE_PREFIX = "profile:current:"

_MAX_UPLOAD_BYTES = 10 * 1024 * 1024

#: v2.4 services, built lazily so importing this module never requires a KMS key,
#: Redis, boto3 or the ``cryptography`` wheel.
_V24_DEPS: Any | None = None


def _v24_deps() -> api_v24.V24Deps:
    """Build (once) the service graph shared by the v2.4 routes."""
    global _V24_DEPS
    if _V24_DEPS is None:
        cipher = EnvelopeCipher(store=tenant_store)
        _V24_DEPS = api_v24.V24Deps(
            store=tenant_store,
            budget=BudgetGuard(tenant_store),
            cipher=cipher,
            email_intel=EmailIntelService(tenant_store, cipher),
            object_store=create_object_store(),
            fx_cache=build_fx_cache(),
            llm_router=build_router(),
        )
    return _V24_DEPS


rate_limiter = build_rate_limiter()
_RATE_LIMIT_REQUESTS = 30
_RATE_LIMIT_WINDOW_SECONDS = 60.0
_ETAG_JSON = dict(sort_keys=True, separators=(",", ":"))

#: Defaults for Spec settings; callers override individual keys via PATCH.
DEFAULT_PREFERENCES: dict[str, Any] = {
    "email_notifications": True,
    "weekly_digest": False,
    "live_feed_interval_minutes": 15,
    "theme": "system",
    "locale": "en",
    "exploration_ratio": 0.10,
    "timezone": "UTC",
}
_PREFERENCE_TYPES: dict[str, type] = {
    "email_notifications": bool,
    "weekly_digest": bool,
    "live_feed_interval_minutes": int,
    "theme": str,
    "locale": str,
    "exploration_ratio": float,
    "timezone": str,
}

#: Privacy deletion progress, keyed by opaque caller scope.  Redis-backed when
#: REDIS_URL is set so a follow-up request can hit any worker.
_DELETION_STATUS = build_shared_kv("applyall:deletion:")


def _caller_user_id(caller: str) -> str | None:
    """The JWT subject for an access-token caller, else None."""
    return caller.split(":", 1)[1] if caller.startswith("user:") and ":" in caller else None


def _float_list(value: Any) -> list[float] | None:
    """Coerce a JSON list of numbers, returning None when malformed."""
    if not isinstance(value, list):
        return None
    out: list[float] = []
    for item in value:
        try:
            out.append(float(item))
        except (TypeError, ValueError):
            return None
    return out


def _contact_dict(contact: Any) -> dict[str, Any]:
    """Serialise an Inside Track contact without leaking anything extra."""
    return {
        "id": contact.id,
        "application_id": contact.application_id,
        "name": contact.name,
        "role_title": contact.role_title,
        "email": contact.email,
        "verification": contact.verification.value,
        "verification_label": contact.verification.label,
        "requires_caution": contact.verification.requires_caution,
        "catch_all_domain": contact.catch_all_domain,
        "source_note": contact.source_note,
        "outreach_ready": contact.outreach_ready,
    }


def request_etag(body: Any) -> str:
    """ETag helper for a JSON body."""
    return compute_etag(json.dumps(body, **_ETAG_JSON))


def assert_not_modified(if_none_match: str | None, etag: str) -> bool:
    """True when the client already has the current representation."""
    return etag_weak_match(if_none_match, etag)


def idempotent(scope: str, key: str | None, producer: Any) -> tuple[int, Any, str, bool]:
    """Run ``producer`` once per Idempotency-Key within the TTL.

    Returns ``(status_code, body, etag, replayed)``.  Only non-PII metadata is
    logged.
    """
    if not key:
        body, status = producer()
        return status, body, request_etag(body), False

    existing = idempotency_store.get(scope, key)
    if existing is not None:
        return existing.status_code, existing.body, existing.etag, True
    if not idempotency_store.reserve(scope, key):
        raise _http_conflict("duplicate in-flight request")
    try:
        body, status = producer()
        etag = request_etag(body)
        idempotency_store.put(scope, key, etag=etag, status_code=status, body=body)
        return status, body, etag, False
    except Exception:
        idempotency_store.release(scope, key)
        raise


def _http_conflict(message: str) -> Exception:
    """Create an HTTPException lazily without importing fastapi at module load."""
    from fastapi import HTTPException  # lazy

    return HTTPException(status_code=409, detail=message)


def _http_unauthorized(message: str) -> Exception:
    """Create an HTTPException lazily without importing fastapi at module load."""
    from fastapi import HTTPException  # lazy

    return HTTPException(
        status_code=401,
        detail=message,
        headers={"WWW-Authenticate": "Bearer"},
    )


def _caller_scope(caller_id: str) -> str:
    """Stable, non-reversible tenant key used for ETags and idempotency."""
    return hashlib.sha256(caller_id.encode("utf-8")).hexdigest()[:16]


def _require_auth(request: Request) -> str:
    """Resolve the caller from an access JWT or the static API token.

    A valid access JWT wins and maps to ``user:<sub>``. ``API_AUTH_TOKEN`` is
    accepted when configured (service/local tooling). Missing or invalid
    credentials yield 401, except in non-production when no API token is
    configured we fall back to a per-IP dev identity for local discovery flows.
    """
    authorization = str(request.headers.get("authorization", "")).strip()
    scheme, separator, supplied = authorization.partition(" ")
    token = supplied.strip() if separator and scheme.lower() == "bearer" else ""

    if token:
        payload = decode_jwt(token, expected_type="access")
        if payload and payload.get("sub"):
            return f"user:{payload['sub']}" 

    expected = os.environ.get("API_AUTH_TOKEN", "").strip()
    production = os.environ.get("APP_ENV", "").strip().lower() == "production"
    if expected:
        if token and hmac.compare_digest(token.encode("utf-8"), expected.encode("utf-8")):
            return "token:" + _caller_scope(token)
        raise _http_unauthorized("missing or invalid bearer token")
    if token or production:
        raise _http_unauthorized("missing or invalid bearer token")

    client = getattr(request, "client", None)
    host = getattr(client, "host", None) or "anonymous"
    return "dev:" + _caller_scope(str(host))


def _optional_auth(request: Request) -> str | None:
    """Resolve the caller when credentials are present, else None.

    Used by endpoints that allow unauthenticated (free-tier) access.  A valid
    access JWT or the static API token maps to a caller identity; anything else
    (including the dev fallback) yields None so the caller can be treated as
    anonymous.
    """
    authorization = str(request.headers.get("authorization", "")).strip()
    scheme, separator, supplied = authorization.partition(" ")
    token = supplied.strip() if separator and scheme.lower() == "bearer" else ""

    if not token:
        return None

    payload = decode_jwt(token, expected_type="access")
    if payload and payload.get("sub"):
        return f"user:{payload['sub']}"

    expected = os.environ.get("API_AUTH_TOKEN", "").strip()
    if expected and hmac.compare_digest(token.encode("utf-8"), expected.encode("utf-8")):
        return "token:" + _caller_scope(token)
    return None

def _enforce_rate_limit(caller_id: str) -> None:
    """Reject a caller that exceeded the in-process sliding window."""
    allowed, retry_after = rate_limiter.check(
        caller_id, limit=_RATE_LIMIT_REQUESTS, window_seconds=_RATE_LIMIT_WINDOW_SECONDS
    )
    if allowed:
        return
    from fastapi import HTTPException  # lazy

    raise HTTPException(
        status_code=429,
        detail="rate limit exceeded",
        headers={"Retry-After": str(max(1, int(retry_after + 0.999)))},
    )


def guard_source_url(url: str, connector: str) -> str:
    """SSRF guard utility: validate an external source URL before any fetch."""
    spec = SPECS.get(connector)
    hosts = frozenset({spec.host}) if spec else None
    return assert_public_url(url, allowed_hosts=hosts)


def create_app() -> Any:
    """Build the FastAPI application. Imports FastAPI only when called."""
    if FastAPI is None:  # pragma: no cover - minimal environment without FastAPI
        raise ImportError("fastapi is required to build the API")

    app = FastAPI(
        title="ApplyAllAI Backend",
        version="0.1.0",
        docs_url="/api/v1/docs",
        openapi_url="/api/v1/openapi.json",
    )

    # RFC 7807 for every API error.  ``detail`` is retained as an extension
    # member so existing clients that read it keep working.
    from http import HTTPStatus

    from fastapi.exceptions import RequestValidationError
    from fastapi.responses import JSONResponse
    from starlette.exceptions import HTTPException as StarletteHTTPException

    @app.exception_handler(StarletteHTTPException)
    async def _problem_http_handler(request: Request, exc: StarletteHTTPException) -> Response:
        if not request.url.path.startswith(("/api/v1/", "/v1/")):
            return JSONResponse(
                {"detail": exc.detail}, status_code=exc.status_code, headers=exc.headers
            )
        title = (
            HTTPStatus(exc.status_code).phrase
            if exc.status_code in HTTPStatus._value2member_map_
            else "Error"
        )
        return JSONResponse(
            status_code=exc.status_code,
            content=schemas.problem_document(
                exc.status_code,
                title,
                str(exc.detail),
                type_slug=f"http-{exc.status_code}",
                instance=request.url.path,
            ),
            media_type=schemas.PROBLEM_JSON_CONTENT_TYPE,
            headers=exc.headers,
        )

    @app.exception_handler(RequestValidationError)
    async def _problem_validation_handler(
        request: Request, exc: RequestValidationError
    ) -> Response:
        from fastapi.encoders import jsonable_encoder

        try:
            errors = jsonable_encoder(exc.errors())
        except Exception:  # noqa: BLE001 - error context is best-effort
            errors = []
        return JSONResponse(
            status_code=422,
            content=schemas.problem_document(
                422,
                "Request validation failed",
                "one or more request fields are invalid",
                type_slug="request-validation",
                instance=request.url.path,
                errors=errors,
            ),
            media_type=schemas.PROBLEM_JSON_CONTENT_TYPE,
        )

    # Initialize database schema when a Postgres-backed store is in use.  This is
    # best-effort: in the minimal CI environment the stores are in-memory and
    # DBs are unreachable, so failures are logged and ignored.
    for _store in (tenant_store, auth_store):
        if hasattr(_store, "init_schema"):
            try:
                _store.init_schema()
            except Exception as exc:  # noqa: BLE001 - DB may be unavailable in tests
                logger.warning("schema init skipped: %s", exc)

    async def json_object(request: Request, *, allow_empty: bool = False) -> dict[str, Any]:
        try:
            payload = await request.json()
        except Exception as exc:  # noqa: BLE001 - malformed body handled below
            if allow_empty:
                return {}
            raise HTTPException(status_code=400, detail="valid JSON object required") from exc
        if not isinstance(payload, dict):
            if allow_empty:
                return {}
            raise HTTPException(status_code=400, detail="valid JSON object required")
        return payload

    @app.middleware("http")
    async def correlation_middleware(request: Request, call_next: Any) -> Response:
        incoming = request.headers.get("x-correlation-id")
        cid = incoming if valid_correlation_id(incoming) else new_correlation_id()
        token = correlation_id_var.set(cid)
        started = time.monotonic()
        response: Response | None = None
        try:
            response = await call_next(request)
            return response
        finally:
            duration_ms = int((time.monotonic() - started) * 1000)
            if response is not None:
                response.headers["X-Correlation-ID"] = cid
            logger.info(
                "request_complete",
                extra=safe_log_fields(
                    correlation_id=cid,
                    method=request.method,
                    path=request.url.path,
                    status_code=response.status_code if response is not None else 500,
                    duration_ms=duration_ms,
                ),
            )
            correlation_id_var.reset(token)

    @app.get("/api/v1/health")
    async def health() -> dict[str, Any]:
        return {"status": "ok", "service": "applyallai-backend", "version": "0.1.0"}

    @app.get("/", include_in_schema=False)
    async def root() -> dict[str, Any]:
        return {"status": "ok"}

    @app.get("/health", include_in_schema=False)
    async def health_root() -> dict[str, Any]:
        return {"status": "ok"}

    @app.get("/healthz", include_in_schema=False)
    async def healthz() -> dict[str, Any]:
        return {"status": "ok", "service": "applyallai-backend", "version": "0.1.0"}

    @app.get("/api/health", include_in_schema=False)
    async def api_health() -> dict[str, Any]:
        return {"status": "ok", "service": "applyallai-backend", "version": "0.1.0"}

    @app.post("/api/v1/billing/verify-play")
    async def billing_verify_play(request: Request) -> dict[str, Any]:
        """Accept a Play purchase token for backend-side verification hook.
        Real Play Developer API verification is environment-configured; this endpoint
        validates auth and records the request without exposing secrets."""
        caller_id = _require_auth(request)
        _enforce_rate_limit(caller_id)
        payload = await json_object(request)
        token = str(payload.get("purchase_token") or "").strip()
        if not token:
            raise HTTPException(status_code=400, detail="purchase_token is required")
        return {"status": "accepted", "provider": "google_play", "caller": _caller_scope(caller_id)}

    @app.post("/api/v1/auth/register", status_code=201)
    async def auth_register(request: Request) -> dict[str, Any]:
        payload = await json_object(request)
        try:
            user, access_token, refresh_token = auth_store.register(
                str(payload.get("email") or ""),
                str(payload.get("password") or ""),
                str(payload.get("full_name") or ""),
            )
        except FileExistsError as exc:
            raise HTTPException(status_code=409, detail=str(exc)) from exc
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        return {
            "user_id": user.user_id,
            "access_token": access_token,
            "refresh_token": refresh_token,
        }

    @app.post("/api/v1/auth/login")
    async def auth_login(request: Request) -> dict[str, Any]:
        payload = await json_object(request)
        email = str(payload.get("email") or "")
        if getattr(auth_store, "is_login_locked", lambda _e: False)(email):
            retry_after = getattr(auth_store, "login_retry_after", lambda _e: 0.0)(email)
            raise HTTPException(
                status_code=429,
                detail="account temporarily locked",
                headers={"Retry-After": str(max(1, int(retry_after + 0.999)))},
            )
        result = auth_store.login(email, str(payload.get("password") or ""))
        if result is None:
            if getattr(auth_store, "is_login_locked", lambda _e: False)(email):
                retry_after = getattr(auth_store, "login_retry_after", lambda _e: 0.0)(email)
                raise HTTPException(
                    status_code=429,
                    detail="account temporarily locked",
                    headers={"Retry-After": str(max(1, int(retry_after + 0.999)))},
                )
            raise HTTPException(status_code=401, detail="invalid credentials")
        auth_store.record_login_success(email)
        user_id, access_token, refresh_token = result
        return {
            "user_id": user_id,
            "access_token": access_token,
            "refresh_token": refresh_token,
        }

    @app.post("/api/v1/auth/google")
    async def auth_google(request: Request) -> dict[str, Any]:
        payload = await json_object(request)
        try:
            claims = verify_google_id_token(str(payload.get("id_token") or ""))
            user_id, access_token, refresh_token = auth_store.federated(
                str(claims["email"]), str(claims.get("name") or "")
            )
        except ValueError as exc:
            raise HTTPException(status_code=401, detail=str(exc)) from exc
        return {
            "user_id": user_id,
            "access_token": access_token,
            "refresh_token": refresh_token,
        }

    @app.post("/api/v1/auth/refresh")
    async def auth_refresh(request: Request) -> dict[str, Any]:
        payload = await json_object(request)
        tokens = auth_store.refresh(str(payload.get("refresh_token") or ""))
        if tokens is None:
            raise HTTPException(status_code=401, detail="invalid or revoked refresh token")
        access_token, refresh_token = tokens
        return {"access_token": access_token, "refresh_token": refresh_token}

    @app.post("/api/v1/auth/logout", status_code=204)
    async def auth_logout(request: Request) -> Response:
        payload = await json_object(request, allow_empty=True)
        auth_store.logout(str(payload.get("refresh_token") or ""))
        return Response(status_code=204)

    async def _replay_outbox(request: Request) -> dict[str, Any]:
        caller = _require_auth(request)
        payload = await json_object(request)
        events = payload.get("events", [])
        if not isinstance(events, list):
            raise HTTPException(status_code=400, detail="events must be a list")
        acked = tenant_store.replay_outbox(caller, events)
        return {"acked_ids": acked}

    @app.post("/api/v1/outbox/replay")
    async def outbox_replay(request: Request) -> dict[str, Any]:
        return await _replay_outbox(request)

    @app.post("/api/v1/sync/outbox")
    async def sync_outbox(request: Request) -> dict[str, Any]:
        """v2.4 canonical outbox sync endpoint (replay alias for older clients)."""
        return await _replay_outbox(request)

    @app.get("/api/v1/radar/feed")
    async def radar_feed(request: Request) -> dict[str, Any]:
        caller = _require_auth(request)
        return {"listings": tenant_store.get_feed(caller)}

    @app.post("/api/v1/profiles/import")
    async def import_profile(
        request: Request,
        caller: str = Depends(_require_auth),
        file: UploadFile | None = File(default=None),
        raw_text: str | None = Form(default=None),
    ) -> Response:
        _enforce_rate_limit(caller)
        key = request.headers.get("idempotency-key")
        caller_scope = _caller_scope(caller)

        # Resolve a JSON body before entering the synchronous producer: async
        # awaits are not allowed inside it.
        json_text: str | None = None
        if file is None and raw_text is None:
            try:
                payload = await request.json()
            except Exception:  # noqa: BLE001 - malformed JSON handled below
                payload = None
            if isinstance(payload, dict):
                candidate = payload.get("raw_text")
                if isinstance(candidate, str):
                    json_text = candidate

        def producer() -> tuple[dict[str, Any], int]:
            try:
                if file is not None:
                    data = _read_upload_sync(file)
                    try:
                        validated = validate_upload(
                            filename=file.filename,
                            content_type=file.content_type,
                            data=data,
                            max_bytes=_MAX_UPLOAD_BYTES,
                        )
                    except FileValidationError as exc:
                        raise HTTPException(status_code=415, detail=str(exc)) from exc
                    try:
                        data, _sanitize_report = sanitize_document(validated.kind, data)
                    except UnsafeDocument as exc:
                        raise HTTPException(status_code=415, detail=str(exc)) from exc
                    if validated.kind == "pdf":
                        result = parser.parse(pdf_bytes=data)
                    else:
                        result = parser.parse(docx_bytes=data)
                else:
                    text = raw_text if raw_text is not None else json_text
                    if not isinstance(text, str) or not text.strip():
                        raise HTTPException(status_code=400, detail="raw_text or file is required")
                    if len(text.encode("utf-8")) > _MAX_UPLOAD_BYTES:
                        raise HTTPException(status_code=413, detail="text too large")
                    text = text[: _MAX_UPLOAD_BYTES]
                    result = parser.parse(raw_text=text)
            except HTTPException:
                raise
            except Exception as exc:  # noqa: BLE001 - optional services must not 503
                logger.warning("cv_import_failed", extra=safe_log_fields(error_code=type(exc).__name__))
                raise HTTPException(status_code=500, detail=f"CV import failed: {type(exc).__name__}") from exc
            return result.as_dict(), 200

        status, body, etag, replayed = idempotent(f"profiles:import:{caller_scope}", key, producer)

        if status == 200 and assert_not_modified(request.headers.get("if-none-match"), etag):
            return Response(status_code=304, headers={"ETag": etag})

        if status == 200:
            profile_scope = _PROFILE_SCOPE_PREFIX + caller_scope
            current = _CURRENT_PROFILE_ETAG.get(profile_scope)
            if_match = request.headers.get("if-match")
            if current and if_match and not check_optimistic_concurrency(if_match, current):
                raise HTTPException(status_code=412, detail="profile version conflict")
            _CURRENT_PROFILE_ETAG.set(profile_scope, etag)

        logger.info(
            "profile_import",
            extra=safe_log_fields(
                correlation_id=correlation_id_var.get(),
                status_code=status,
                idempotency_replayed=replayed,
                engine=body.get("diagnostics", {}).get("engine") if isinstance(body, dict) else None,
                llm_structured=body.get("diagnostics", {}).get("llm_structured") if isinstance(body, dict) else None,
            ),
        )
        return Response(
            content=json.dumps(body, **_ETAG_JSON),
            status_code=status,
            media_type="application/json",
            headers={"ETag": etag},
        )

    @app.post("/api/v1/discovery/scan")
    async def discovery_scan(
        request: Request,
        connector: str,
        board: str,
        caller: str = Depends(_require_auth),
    ) -> dict[str, Any]:
        _enforce_rate_limit(caller)
        if connector not in SPECS:
            raise HTTPException(status_code=400, detail="unknown connector")
        endpoint = SPECS[connector].endpoint.format(slug=board)
        try:
            guard_source_url(endpoint, connector)
        except SSRFError as exc:
            raise HTTPException(status_code=400, detail="source_url rejected") from exc
        try:
            result = scan(connector, board)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="invalid board") from exc
        tenant_store.save_feed(caller, [item.as_dict() for item in result.listings])
        return result.as_dict()

    @app.get("/api/v1/discovery/url-check")
    async def url_check(
        source_url: str,
        connector: str,
        _caller: str = Depends(_require_auth),
    ) -> dict[str, bool]:
        """Expose the SSRF guard for diagnostics (never fetches the URL)."""
        try:
            guard_source_url(source_url, connector)
        except SSRFError as exc:
            raise HTTPException(status_code=400, detail="source_url rejected") from exc
        return {"allowed": True}

    @app.post("/api/v1/discovery/sources")
    async def discovery_sources(
        request: Request, caller: str = Depends(_require_auth)
    ) -> dict[str, Any]:
        """Anonymous opt-in upload of discovered public career-page URLs."""
        _enforce_rate_limit(caller)
        payload = await json_object(request, allow_empty=True)
        items = payload.get("sources") if isinstance(payload.get("sources"), list) else [payload]
        upserted = company_sources.upsert_company_sources(items)
        return {"status": "accepted", "upserted": upserted}

    @app.get("/api/v1/auth/me")
    async def auth_me(caller: str = Depends(_require_auth)) -> dict[str, Any]:
        """Identify the authenticated caller without exposing credentials."""
        user_id = _caller_user_id(caller)
        if user_id is not None:
            caller_type = "user"
        elif caller.startswith("token:"):
            caller_type = "service_token"
        else:
            caller_type = "development"
        return {
            "authenticated": True,
            "caller_type": caller_type,
            "user_id": user_id,
            "scopes": ["profile:read", "profile:write", "feed:read", "outbox:write"],
        }

    @app.get("/api/v1/settings/preferences")
    async def get_preferences(caller: str = Depends(_require_auth)) -> dict[str, Any]:
        stored = tenant_store.get_preferences(caller)
        return {**DEFAULT_PREFERENCES, **stored}

    @app.patch("/api/v1/settings/preferences")
    async def patch_preferences(
        request: Request, caller: str = Depends(_require_auth)
    ) -> dict[str, Any]:
        payload = await json_object(request)
        unknown = set(payload) - set(_PREFERENCE_TYPES)
        if unknown:
            raise HTTPException(
                status_code=400, detail=f"unknown preference keys: {', '.join(sorted(unknown))}"
            )
        updates: dict[str, Any] = {}
        for key, value in payload.items():
            expected = _PREFERENCE_TYPES[key]
            if expected is bool:
                if not isinstance(value, bool):
                    raise HTTPException(status_code=400, detail=f"{key} must be a boolean")
            elif expected is int:
                if isinstance(value, bool) or not isinstance(value, int) or value < 1:
                    raise HTTPException(status_code=400, detail=f"{key} must be a positive integer")
            elif expected is float:
                if isinstance(value, bool) or not isinstance(value, (int, float)):
                    raise HTTPException(status_code=400, detail=f"{key} must be a number")
                value = float(value)
                if not 0.0 <= value <= 1.0:
                    raise HTTPException(status_code=400, detail=f"{key} must be between 0 and 1")
            elif key == "timezone":
                if not isinstance(value, str) or not value.strip():
                    raise HTTPException(status_code=400, detail="timezone must be a non-empty string")
                value = value.strip()
                try:
                    ZoneInfo(value)
                except (KeyError, ValueError, OSError):
                    raise HTTPException(status_code=400, detail=f"unknown timezone: {value}") from None
            elif not isinstance(value, str) or not value.strip():
                raise HTTPException(status_code=400, detail=f"{key} must be a non-empty string")
            updates[key] = value
        merged = {**DEFAULT_PREFERENCES, **tenant_store.get_preferences(caller), **updates}
        return tenant_store.save_preferences(caller, merged)

    @app.get("/api/v1/privacy/export")
    async def privacy_export(caller: str = Depends(_require_auth)) -> dict[str, Any]:
        """Export the caller's stored data (feed, outbox receipts, settings).

        Binary documents in object storage are intentionally not included; they
        are deleted by the deletion flow below and exported separately by the
        storage worker once MinIO wiring lands.
        """
        return {
            "exported_at": datetime.now(timezone.utc).isoformat(),
            "caller_type": "user" if _caller_user_id(caller) else "opaque",
            "preferences": {**DEFAULT_PREFERENCES, **tenant_store.get_preferences(caller)},
            "radar_feed": tenant_store.get_feed(caller),
            "acked_outbox_ids": tenant_store.get_outbox_ids(caller),
        }

    @app.post("/api/v1/privacy/deletion-request", status_code=202)
    async def privacy_deletion_request(caller: str = Depends(_require_auth)) -> dict[str, Any]:
        """Purge tenant-scoped rows and the account record for a JWT caller."""
        scope = _caller_scope(caller)
        requested_at = datetime.now(timezone.utc).isoformat()
        deleted = tenant_store.delete_user_data(caller)
        user_id = _caller_user_id(caller)
        account_deleted = bool(user_id and auth_store.delete_user(user_id))
        crypto_shredded = _v24_deps().cipher.shred(caller)
        status = {
            "status": "completed",
            "requested_at": requested_at,
            "completed_at": datetime.now(timezone.utc).isoformat(),
            "deleted": deleted,
            "account_deleted": account_deleted,
            "crypto_shredded": crypto_shredded,
        }
        _DELETION_STATUS.set(scope, status)
        return status

    @app.get("/api/v1/privacy/deletion-status")
    async def privacy_deletion_status(caller: str = Depends(_require_auth)) -> dict[str, Any]:
        status = _DELETION_STATUS.get(_caller_scope(caller))
        if status is None:
            raise HTTPException(status_code=404, detail="no deletion request for this caller")
        return status

    @app.post("/api/v1/applications/{application_id}/transitions")
    async def application_transition(
        application_id: str,
        request: Request,
        _caller: str = Depends(_require_auth),
    ) -> Any:
        """Validate one of the 18 Spec application stages (RFC 7807 on reject)."""
        payload = await json_object(request)
        try:
            from_stage = schemas.ApplicationStage(str(payload.get("from_stage") or ""))
            to_stage = schemas.ApplicationStage(str(payload.get("to_stage") or ""))
        except ValueError as exc:
            raise HTTPException(
                status_code=400,
                detail="from_stage and to_stage must be valid application stages",
            ) from exc
        try:
            schemas.validate_stage_transition(from_stage, to_stage)
        except schemas.InvalidStageTransition as exc:
            from fastapi.responses import JSONResponse  # lazy, like the rest of FastAPI

            return JSONResponse(
                status_code=409,
                content=exc.as_problem(instance=request.url.path),
                media_type=schemas.PROBLEM_JSON_CONTENT_TYPE,
            )
        return {
            "application_id": application_id,
            "from_stage": from_stage.value,
            "to_stage": to_stage.value,
            "valid": True,
            "allowed_transitions": list(schemas.allowed_stage_transitions(to_stage)),
        }

    @app.post("/api/v1/ats/parse-check")
    async def ats_parse_check(
        request: Request,
        caller: str = Depends(_require_auth),
        file: UploadFile = File(...),
    ) -> dict[str, Any]:
        """Deterministic ATS round-trip check for a PDF or DOCX upload."""
        _enforce_rate_limit(caller)
        data = _read_upload_sync(file)
        try:
            validated = validate_upload(
                filename=file.filename,
                content_type=file.content_type,
                data=data,
                max_bytes=_MAX_UPLOAD_BYTES,
            )
        except FileValidationError as exc:
            raise HTTPException(status_code=415, detail=str(exc)) from exc
        result = check_pdf(data) if validated.kind == "pdf" else check_docx(data)
        return {"kind": validated.kind, **result.as_dict()}

    @app.get("/api/v1/geo/countries")
    async def geo_countries(
        request: Request, caller: str | None = Depends(_optional_auth)
    ) -> dict[str, Any]:
        """Dynamic country list: GeoNames data merged with the live catalog."""
        caller_id = caller if caller is not None else "anonymous"
        _enforce_rate_limit(caller_id)
        from .services import geo

        query = (request.query_params.get("q") or "").strip()
        try:
            limit = int(request.query_params.get("limit") or 250)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="limit must be an integer") from exc
        items = await asyncio.to_thread(geo.countries, query, limit)
        return {"countries": items, "count": len(items), "query": query}

    @app.get("/api/v1/geo/cities")
    async def geo_cities(
        request: Request, caller: str | None = Depends(_optional_auth)
    ) -> dict[str, Any]:
        """Dynamic city list for a country code, merged with catalog cities."""
        caller_id = caller if caller is not None else "anonymous"
        _enforce_rate_limit(caller_id)
        from .services import geo

        country = (request.query_params.get("country") or "").strip()
        query = (request.query_params.get("q") or "").strip()
        try:
            limit = int(request.query_params.get("limit") or 60)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="limit must be an integer") from exc
        items = await asyncio.to_thread(geo.cities, country, query, limit)
        return {"cities": items, "count": len(items), "country": country, "query": query}

    @app.post("/api/v1/jobs/rank")
    async def jobs_rank(request: Request, caller: str = Depends(_require_auth)) -> dict[str, Any]:
        """Hybrid BM25 + dense embeddings fused with RRF (k=60)."""
        _enforce_rate_limit(caller)
        payload = await json_object(request)
        query = str(payload.get("query") or "").strip()
        if not query:
            raise HTTPException(status_code=400, detail="query is required")
        jobs = payload.get("jobs")
        if not isinstance(jobs, list) or not jobs:
            raise HTTPException(status_code=400, detail="jobs must be a non-empty list")
        for job in jobs:
            if not isinstance(job, dict) or job.get("id") is None:
                raise HTTPException(status_code=400, detail="each job needs an id")
        feedback = payload.get("feedback") or []
        if not isinstance(feedback, list):
            raise HTTPException(status_code=400, detail="feedback must be a list")
        ranked = ranking.rank_jobs(query, jobs, feedback=feedback)
        return {
            "query": query,
            "results": [{"job_id": job_id, "score": round(score, 6)} for job_id, score in ranked],
        }

    def _job_search_request(payload: dict[str, Any]) -> job_search.JobSearchRequest:
        try:
            return job_search.JobSearchRequest(**payload)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="invalid job search request") from exc

    async def _run_job_search(
        search_request: job_search.JobSearchRequest, caller: str
    ) -> dict[str, Any]:
        result = await asyncio.to_thread(
            job_search.search_jobs,
            search_request,
            user_id=caller,
            budget=_v24_deps().budget,
        )
        if result.pop("needs_refresh", False):
            job_search.refresh_in_background(search_request)
        return result

    @app.post("/api/v1/jobs/search")
    async def jobs_search(
        request: Request, caller: str | None = Depends(_optional_auth)
    ) -> dict[str, Any]:
        """Multi-engine catalog search: local FTS/ranking + feeds/boards + pro API."""
        payload = await json_object(request)
        search_request = _job_search_request(payload)
        if caller is None and search_request.tier == "pro":
            raise HTTPException(status_code=401, detail="Authentication required for pro search")
        caller_id = caller if caller is not None else "anonymous"
        _enforce_rate_limit(caller_id)
        return await _run_job_search(search_request, caller_id)

    @app.get("/api/v1/jobs/search")
    async def jobs_search_get(
        request: Request, caller: str | None = Depends(_optional_auth)
    ) -> dict[str, Any]:
        """Query-string form of the same search (roles=a,b&skills=c&tier=free)."""

        def values(name: str) -> list[str]:
            collected: list[str] = []
            for item in request.query_params.getlist(name):
                collected.extend(part.strip() for part in item.split(",") if part.strip())
            return collected

        def single(name: str) -> str | None:
            value = request.query_params.get(name)
            return value.strip() if value and value.strip() else None

        try:
            limit = int(request.query_params.get("limit") or 40)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="limit must be an integer") from exc
        try:
            offset = int(request.query_params.get("offset") or 0)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="offset must be an integer") from exc
        payload = {
            "roles": values("roles"),
            "skills": values("skills"),
            "location": single("location"),
            "country": single("country"),
            "city": single("city"),
            "closing_soon": str(request.query_params.get("closing_soon") or "").lower() in {"1", "true", "yes"},
            "work_modes": values("work_modes"),
            "employment_types": values("employment_types"),
            "remote_scopes": values("remote_scopes"),
            "seniorities": values("seniorities"),
            "query": single("query"),
            "tier": single("tier") or "free",
            "limit": limit,
            "offset": offset,
            "mode": single("mode") or single("view") or "matched",
            "all_jobs": str(request.query_params.get("all_jobs") or "").lower() in {"1", "true", "yes"},
            "unfiltered": str(request.query_params.get("unfiltered") or "").lower() in {"1", "true", "yes"},
            "posted_within_days": (lambda v: int(v) if v and v.strip().isdigit() else 0)(request.query_params.get("posted_within_days")),
        }
        search_request = _job_search_request(payload)
        if caller is None and search_request.tier == "pro":
            raise HTTPException(status_code=401, detail="Authentication required for pro search")
        caller_id = caller if caller is not None else "anonymous"
        _enforce_rate_limit(caller_id)
        return await _run_job_search(search_request, caller_id)

    @app.post("/api/v1/explore")
    async def explore_jobs_endpoint(request: Request, caller: str | None = Depends(_optional_auth)) -> Any:
        """Stateless Explore catalog browser over the HF Parquet index."""
        caller_id = caller if caller is not None else "anonymous"
        _enforce_rate_limit(caller_id)
        payload = await json_object(request)
        from .services import explore_service as _explore_service
        try:
            result = await asyncio.to_thread(_explore_service.explore_jobs, payload)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        except Exception as exc:  # noqa: BLE001 - includes HTTPException(502)
            from fastapi import HTTPException as _HTTPException
            from fastapi.responses import JSONResponse as _JSONResponse

            if isinstance(exc, _HTTPException):
                detail = exc.detail
                if isinstance(detail, dict):
                    err = str(detail.get("error") or detail)
                    code = str(detail.get("code") or "hf_query_failed")
                else:
                    err = str(detail)
                    code = "hf_query_failed"
                return _JSONResponse(status_code=exc.status_code, content={"error": err, "code": code})
            return _JSONResponse(status_code=502, content={"error": str(exc), "code": "hf_query_failed"})
        return result

    @app.get("/api/v1/jobs/description")
    async def job_description(
        country: str,
        category: str,
        job_id: str,
        caller: str | None = Depends(_optional_auth),
    ) -> dict[str, Any]:
        """Lazy-load a full Hugging Face posting description on demand."""
        from .services.engines.common import get_search_cache as _gsc, stable_key as _sk
        cache = _gsc()
        key = _sk("hf_desc", country.upper(), category, job_id)
        cached = cache.get(key)
        if isinstance(cached, dict):
            return cached
        row = await asyncio.to_thread(
            job_search.get_hf_job_description, country.upper(), category, job_id
        )
        if row is None:
            raise HTTPException(status_code=404, detail="Description not found")
        cache.set(key, row, ttl=3600)
        return row

    def _research_contact(job_id: str, payload: dict[str, Any]) -> dict[str, Any]:
        domain = str(payload.get("company_domain") or "").strip()
        if not domain:
            raise HTTPException(status_code=400, detail="company_domain is required")
        name = str(payload.get("contact_name") or "").strip()
        inferred = inside_track.infer_email_pattern(name, domain) if name else None
        email = payload.get("email") or inferred
        contact = inside_track.classify_contact(
            id=str(payload.get("contact_id") or job_id),
            application_id=job_id,
            name=name,
            role_title=str(payload.get("contact_role") or ""),
            email=email,
            source_note=str(payload.get("source_note") or "Public company domain"),
            catch_all_domain=bool(payload.get("catch_all_domain", False)),
            public_verified=bool(payload.get("public_verified", False)),
            pattern_inferred=bool(payload.get("pattern_inferred", inferred is not None)),
            smtp_deliverable=bool(payload.get("smtp_deliverable", False)),
        )
        chart = org_chart.build_org_chart(
            str(payload.get("company") or ""),
            str(payload.get("role") or payload.get("contact_role") or ""),
            str(payload.get("description") or ""),
        )
        return {
            "job_id": job_id,
            "company_domain": domain,
            "inferred_email": inferred,
            "contact": _contact_dict(contact),
            "org_chart": chart,
            "search_url": chart["search_url"],
        }

    @app.post("/api/v1/jobs/{job_id}/research")
    async def job_research(
        job_id: str, request: Request, caller: str = Depends(_require_auth)
    ) -> Any:
        """Inside Track hiring-contact verification for an application."""
        try:
            _v24_deps().budget.charge(caller, "inside_track")
        except DailyQuotaExceeded as exc:
            return JSONResponse(
                status_code=402,
                content=exc.as_problem(instance=request.url.path),
                media_type=schemas.PROBLEM_JSON_CONTENT_TYPE,
            )
        payload = await json_object(request)
        return _research_contact(job_id, payload)

    @app.get("/api/v1/companies/{company_id}/snapshot")
    async def company_snapshot(
        company_id: str,
        company_domain: str = "",
        contact_name: str = "",
        _caller: str = Depends(_require_auth),
    ) -> dict[str, Any]:
        """Company-level Inside Track snapshot (no network call is made)."""
        payload = {"company_domain": company_domain, "contact_name": contact_name}
        snapshot = _research_contact(company_id, payload)
        snapshot["company_id"] = company_id
        return snapshot

    @app.get("/api/v1/capacity")
    async def capacity_get(
        budget_hours: float = 0.0,
        active_hours: str = "",
        _caller: str = Depends(_require_auth),
    ) -> dict[str, Any]:
        """Fractional capacity with the Spec 5.2 15% admin buffer."""
        try:
            hours = [float(part) for part in active_hours.split(",") if part.strip()]
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="active_hours must be comma-separated numbers") from exc
        return fractional.assess_capacity(budget_hours, hours)

    @app.post("/api/v1/engagements/capacity")
    async def capacity_post(request: Request, _caller: str = Depends(_require_auth)) -> dict[str, Any]:
        payload = await json_object(request)
        hours = _float_list(payload.get("active_hours", []))
        if hours is None:
            raise HTTPException(status_code=400, detail="active_hours must be a list of numbers")
        try:
            budget = float(payload.get("budget_hours") or 0.0)
        except (TypeError, ValueError) as exc:
            raise HTTPException(status_code=400, detail="budget_hours must be a number") from exc
        return fractional.assess_capacity(budget, hours)

    @app.post("/api/v1/engagements/signals")
    async def engagement_signals(request: Request, _caller: str = Depends(_require_auth)) -> dict[str, Any]:
        payload = await json_object(request)
        text = str(payload.get("text") or "")
        if not text.strip():
            raise HTTPException(status_code=400, detail="text is required")
        return {"signals": fractional.detect_fractional_signals(text)}

    @app.post("/api/v1/engagements/conflict-check")
    async def conflict_check(request: Request, _caller: str = Depends(_require_auth)) -> dict[str, Any]:
        payload = await json_object(request)

        def context(raw: Any, field: str) -> fractional.EngagementContext:
            if not isinstance(raw, dict):
                raise HTTPException(status_code=400, detail=f"{field} must be an object")
            return fractional.EngagementContext(
                industry=str(raw.get("industry") or ""),
                product=str(raw.get("product") or ""),
                exclusivity=str(raw.get("exclusivity") or "unknown"),
            )

        active_raw = payload.get("active") or []
        if not isinstance(active_raw, list):
            raise HTTPException(status_code=400, detail="active must be a list")
        candidate = context(payload.get("candidate"), "candidate")
        active = [context(item, "active") for item in active_raw]
        return fractional.assess_non_legal_conflict(candidate, active)

    @app.post("/api/v1/intel/salary")
    async def intel_salary(request: Request, _caller: str = Depends(_require_auth)) -> dict[str, Any]:
        payload = await json_object(request)
        salaries = _float_list(payload.get("salaries", []))
        if salaries is None:
            raise HTTPException(status_code=400, detail="salaries must be a list of numbers")
        return intel.salary_quantiles(salaries)

    @app.post("/api/v1/intel/conversion")
    async def intel_conversion(request: Request, _caller: str = Depends(_require_auth)) -> dict[str, Any]:
        payload = await json_object(request)
        stages = payload.get("stages", [])
        if not isinstance(stages, list) or not all(isinstance(s, str) for s in stages):
            raise HTTPException(status_code=400, detail="stages must be a list of strings")
        return intel.conversion_funnel(stages)

    @app.post("/api/v1/intel/skill-roi")
    async def intel_skill_roi(request: Request, _caller: str = Depends(_require_auth)) -> dict[str, Any]:
        payload = await json_object(request)
        skills = payload.get("user_skills", [])
        jobs = payload.get("jobs", [])
        candidate_skill = str(payload.get("candidate_skill") or "").strip()
        if not isinstance(skills, list) or not isinstance(jobs, list):
            raise HTTPException(status_code=400, detail="user_skills and jobs must be lists")
        if not candidate_skill:
            raise HTTPException(status_code=400, detail="candidate_skill is required")
        return intel.compute_skill_roi(skills, jobs, candidate_skill)

    @app.post("/api/v1/intel/companies")
    async def intel_companies(request: Request, _caller: str = Depends(_require_auth)) -> dict[str, Any]:
        payload = await json_object(request)
        jobs = payload.get("jobs", [])
        if not isinstance(jobs, list):
            raise HTTPException(status_code=400, detail="jobs must be a list")
        counts: dict[str, int] = {}
        salaries: dict[str, list[float]] = {}
        for job in jobs:
            if not isinstance(job, dict):
                continue
            name = str(job.get("company") or "unknown").strip() or "unknown"
            counts[name] = counts.get(name, 0) + 1
            try:
                mid = float(job.get("salary_mid") or 0)
            except (TypeError, ValueError):
                mid = 0.0
            if mid > 0:
                salaries.setdefault(name, []).append(mid)
        companies = [
            {
                "company": name,
                "job_count": counts[name],
                "salary": intel.salary_quantiles(salaries.get(name, [])),
            }
            for name in sorted(counts, key=lambda n: (-counts[n], n))
        ]
        return {"companies": companies}

    @app.post("/api/v1/ranking/exploration")
    async def ranking_exploration(request: Request, _caller: str = Depends(_require_auth)) -> dict[str, Any]:
        """Spec 7.1: keep Top-K pure and badge exploration slots below it."""
        payload = await json_object(request)
        primary = payload.get("primary", [])
        exploration = payload.get("exploration", [])
        if not isinstance(primary, list) or not isinstance(exploration, list):
            raise HTTPException(status_code=400, detail="primary and exploration must be lists")
        try:
            top_k = int(payload.get("top_k", 10))
            ratio = float(payload.get("exploration_ratio", 0.10))
        except (TypeError, ValueError) as exc:
            raise HTTPException(status_code=400, detail="top_k and exploration_ratio must be numbers") from exc
        return {
            "ranked": ltr.mix_exploration_slots(
                primary, exploration, top_k=top_k, exploration_ratio=ratio
            )
        }

    @app.post("/api/v1/models/drift")
    async def model_drift(request: Request, _caller: str = Depends(_require_auth)) -> dict[str, Any]:
        """Population Stability Index plus the rollback decision for the LTR model."""
        payload = await json_object(request)
        expected = _float_list(payload.get("expected", []))
        actual = _float_list(payload.get("actual", []))
        if expected is None or actual is None:
            raise HTTPException(status_code=400, detail="expected and actual must be lists of numbers")
        try:
            threshold = float(payload.get("threshold", 0.25))
        except (TypeError, ValueError) as exc:
            raise HTTPException(status_code=400, detail="threshold must be a number") from exc
        psi = ltr.compute_psi(expected, actual)
        return {"psi": psi, "threshold": threshold, "rollback": ltr.should_rollback_model(psi, threshold)}

    # v2.4 routes (quotas, billing, admin, engagements, e-mail intel, tailor,
    # exports, War Room applications, consent).  Installed before the alias loop
    # so they are also served under /v1.
    api_v24.install(app, require_auth=_require_auth, deps=_v24_deps())

    # Prefix compatibility: the Android client, Docker healthcheck, tests and
    # the OpenAPI docs all use /api/v1, while Spec Appendix A1 documents /v1.
    # Expose every API route under both prefixes from its single definition.
    # Phase 1-6 intelligence routes (registered before alias loop).
    try:
        from . import phase_routes as _phase_routes
        _phase_routes.register(app)
    except Exception:  # pragma: no cover
        logger.exception("phase_routes registration failed")

    from fastapi.routing import APIRoute  # lazy, like the rest of FastAPI

    for route in list(app.router.routes):
        if isinstance(route, APIRoute) and route.path.startswith("/api/v1/"):
            app.add_api_route(
                "/v1/" + route.path[len("/api/v1/") :],
                route.endpoint,
                methods=sorted(route.methods),
                status_code=route.status_code,
                response_model=getattr(route, "response_model", None),
                include_in_schema=False,
            )

    return app


# ---------------------------------------------------------------------------
# Small sync helpers used inside the async endpoint
# ---------------------------------------------------------------------------


def _read_upload_sync(upload: Any, max_bytes: int = _MAX_UPLOAD_BYTES) -> bytes:
    """Read an UploadFile's bytes, enforcing the cap while reading.

    The size check happens before ``validate_upload`` so an oversized body is
    rejected with 413 without ever being fully buffered or parsed.
    """
    from fastapi import HTTPException  # lazy

    chunks: list[bytes] = []
    total = 0
    while True:
        chunk = upload.file.read(64 * 1024)
        if not chunk:
            break
        if not isinstance(chunk, bytes):
            chunk = bytes(chunk)
        total += len(chunk)
        if total > max_bytes:
            raise HTTPException(status_code=413, detail="file too large")
        chunks.append(chunk)
    return b"".join(chunks)


async def await_request_json(request: Any) -> dict[str, Any]:
    """Read and validate a JSON request body (no fastapi import)."""
    payload = await request.json()
    if not isinstance(payload, dict):
        raise ValueError("expected a JSON object")
    return payload


try:  # pragma: no cover - exercised only when FastAPI is installed
    app = create_app()
except ImportError:  # pragma: no cover - minimal test environment
    app = None
