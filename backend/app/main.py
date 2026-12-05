"""Modular FastAPI application.

FastAPI is imported lazily inside ``create_app()`` so the pure helpers and the
service modules remain importable in a minimal environment (only pydantic and
pytest installed).  Deploy with::

    uvicorn backend.app.main:app --host 0.0.0.0 --port 8000

Logging never includes CV text, names, e-mails, phone numbers or filenames.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import logging
import os
import re
import time
from contextvars import ContextVar
from typing import Any

from .auth import create_auth_store, decode_jwt
from .db import create_tenant_store
from .http_helpers import (
    FileValidationError,
    IdempotencyStore,
    SlidingWindowRateLimiter,
    SSRFError,
    assert_public_url,
    check_optimistic_concurrency,
    compute_etag,
    etag_weak_match,
    new_correlation_id,
    safe_log_fields,
    valid_correlation_id,
    validate_upload,
)
from .services.cv_parser import CvEnsembleParser
from .services.discovery import SPECS, scan
from .services.fractional import (
    EngagementContext,
    assess_capacity,
    assess_non_legal_conflict,
    detect_fractional_signals,
)
from .services.intel import (
    compute_skill_roi,
    conversion_funnel,
    salary_quantiles,
)

# FastAPI is optional in the minimal test environment; importing it here keeps
# the endpoint annotations resolvable (PEP 563 defers them to module globals)
# while still allowing this module to import without it.
try:  # pragma: no cover - the fallback is only used without FastAPI installed
    from fastapi import Depends, FastAPI, File, Form, HTTPException, Query, Request, Response, UploadFile
except ImportError:  # pragma: no cover
    Depends = FastAPI = File = Form = HTTPException = Request = Response = UploadFile = None  # type: ignore[assignment,misc]

logger = logging.getLogger("applyallai.api")

#: Correlation ID for the current request (never contains user data).
correlation_id_var: ContextVar[str] = ContextVar("correlation_id", default="")

idempotency_store = IdempotencyStore()
parser = CvEnsembleParser()
auth_store = create_auth_store()
tenant_store = create_tenant_store()

# In-memory ETag bookkeeping for the single current profile version, scoped by
# authenticated caller so concurrent tenants never collide on If-Match.  In a
# multi-worker deployment back this with Redis / a version column in Postgres.
_CURRENT_PROFILE_ETAG: dict[str, str] = {}
_PROFILE_SCOPE_PREFIX = "profile:current:"

_MAX_UPLOAD_BYTES = 10 * 1024 * 1024

rate_limiter = SlidingWindowRateLimiter()
_RATE_LIMIT_REQUESTS = 30
_RATE_LIMIT_WINDOW_SECONDS = 60.0
_ETAG_JSON = dict(sort_keys=True, separators=(",", ":"))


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

    return HTTPException(status_code=401, detail=message)


def _caller_scope(caller_id: str) -> str:
    """Stable, non-reversible tenant key used for ETags and idempotency."""
    return hashlib.sha256(caller_id.encode("utf-8")).hexdigest()[:16]


def _require_auth(request: Request) -> str:
    """Authenticate a Bearer token and return an opaque caller identifier.

    ``API_AUTH_TOKEN`` is required in production and optional in local/dev; when
    it is unset outside production requests fall back to a per-IP caller so
    ETags and rate limits are still isolated.  Raw tokens are never logged or
    returned.
    """
    from fastapi import HTTPException  # lazy

    expected = os.environ.get("API_AUTH_TOKEN")
    production = os.environ.get("APP_ENV", "").strip().lower() == "production"
    authorization = request.headers.get("authorization", "")
    scheme, separator, supplied = authorization.partition(" ")
    supplied = supplied.strip()
    authenticated = (
        bool(separator)
        and scheme.lower() == "bearer"
        and bool(supplied)
        and bool(expected)
        and hmac.compare_digest(supplied.encode("utf-8"), expected.encode("utf-8"))
    )
    if authenticated:
        return "token:" + _caller_scope(supplied)
    if expected is None and not production:
        client = getattr(request, "client", None)
        host = getattr(client, "host", None) or "anonymous"
        return "dev:" + _caller_scope(str(host))
    raise HTTPException(
        status_code=401,
        detail="missing or invalid bearer token",
        headers={"WWW-Authenticate": "Bearer"},
    )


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

    if hasattr(tenant_store, "init_schema"):
        try:
            tenant_store.init_schema()
        except Exception:  # noqa: BLE001 - database may be unavailable at boot
            logger.warning("tenant_schema_init_failed")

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
        result = auth_store.login(
            str(payload.get("email") or ""),
            str(payload.get("password") or ""),
        )
        if result is None:
            raise HTTPException(status_code=401, detail="invalid credentials")
        user_id, access_token, refresh_token = result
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

    @app.post("/api/v1/outbox/replay")
    async def outbox_replay(request: Request) -> dict[str, Any]:
        caller = _require_auth(request)
        payload = await json_object(request)
        events = payload.get("events", [])
        if not isinstance(events, list):
            raise HTTPException(status_code=400, detail="events must be a list")
        acked = tenant_store.replay_outbox(caller, events)
        return {"acked_ids": acked}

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
            _CURRENT_PROFILE_ETAG[profile_scope] = etag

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

    def _to_engagement(data: Any) -> EngagementContext:
        if isinstance(data, EngagementContext):
            return data
        if not isinstance(data, dict):
            data = {}
        return EngagementContext(
            industry=str(data.get("industry") or ""),
            product=str(data.get("product") or ""),
            exclusivity=str(data.get("exclusivity") or "unknown"),
        )

    @app.post("/api/v1/engagements/conflict-assessment")
    async def conflict_assessment(request: Request) -> dict[str, Any]:
        caller = _require_auth(request)
        _enforce_rate_limit(caller)
        payload = await json_object(request, allow_empty=True)
        candidate_raw = payload.get("candidate")
        if candidate_raw is None and any(k in payload for k in ("industry", "product")):
            candidate_raw = payload
        candidate = _to_engagement(candidate_raw)
        active_raw = payload.get("active")
        if active_raw is None:
            active_raw = payload.get("active_engagements") or payload.get("engagements") or []
        if not isinstance(active_raw, list):
            active_raw = []
        active = [_to_engagement(item) for item in active_raw]
        budget_hours = float(payload.get("budget_hours", payload.get("budgetHours", 0)) or 0)
        active_hours_raw = payload.get("active_hours", payload.get("activeHours", []))
        if not isinstance(active_hours_raw, list):
            active_hours_raw = []
        active_hours = [float(h) for h in active_hours_raw]
        conflict = assess_non_legal_conflict(candidate, active)
        capacity = assess_capacity(budget_hours, active_hours)
        return {
            "verdict": conflict["verdict"],
            "notice": conflict["notice"],
            "conflict": conflict,
            "conflict_assessment": conflict,
            "capacity": capacity,
            **capacity,
        }

    @app.get("/api/v1/intel/salary")
    async def intel_salary(
        request: Request,
        salaries: list[str] | None = Query(default=None),
        _caller: str = Depends(_require_auth),
    ) -> dict[str, Any]:
        caller = _caller
        _enforce_rate_limit(caller)
        collected_salaries: list[float] = []
        if salaries:
            for entry in salaries:
                for part in str(entry).split(","):
                    part = part.strip()
                    if not part:
                        continue
                    try:
                        collected_salaries.append(float(part))
                    except ValueError:
                        continue
        if not collected_salaries:
            feed = tenant_store.get_feed(caller)
            for item in feed:
                if not isinstance(item, dict):
                    continue
                val = item.get("salary_mid")
                if val is None:
                    val = item.get("salary")
                try:
                    if val is not None:
                        collected_salaries.append(float(val))
                except (TypeError, ValueError):
                    continue
        result = salary_quantiles(collected_salaries)
        return {**result, "salary_quantiles": result}

    @app.get("/api/v1/intel/conversion")
    async def intel_conversion_get(
        request: Request,
        stages: list[str] | None = Query(default=None),
        _caller: str = Depends(_require_auth),
    ) -> dict[str, Any]:
        caller = _caller
        _enforce_rate_limit(caller)
        parsed: list[str] = []
        if stages:
            for entry in stages:
                for part in str(entry).split(","):
                    part = part.strip()
                    if part:
                        parsed.append(part)
        if not parsed:
            feed = tenant_store.get_feed(caller)
            for item in feed:
                if isinstance(item, dict):
                    val = item.get("stage") or item.get("status")
                    if val:
                        parsed.append(str(val))
        result = conversion_funnel(parsed)
        return {**result, "conversion_funnel": result}

    @app.post("/api/v1/intel/conversion")
    async def intel_conversion_post(request: Request) -> dict[str, Any]:
        caller = _require_auth(request)
        _enforce_rate_limit(caller)
        payload = await json_object(request, allow_empty=True)
        stages = payload.get("stages")
        if not isinstance(stages, list):
            stages = []
        stages = [str(s) for s in stages]
        result = conversion_funnel(stages)
        return {**result, "conversion_funnel": result}

    @app.post("/api/v1/intel/skill-roi")
    async def intel_skill_roi(request: Request) -> dict[str, Any]:
        caller = _require_auth(request)
        _enforce_rate_limit(caller)
        payload = await json_object(request, allow_empty=True)
        user_skills = payload.get("user_skills")
        if user_skills is None:
            user_skills = payload.get("userSkills") or payload.get("skills") or []
        if not isinstance(user_skills, list):
            user_skills = []
        jobs = payload.get("jobs")
        if jobs is None:
            jobs = payload.get("listings") or []
        if not isinstance(jobs, list):
            jobs = []
        candidate_skill = payload.get("candidate_skill")
        if candidate_skill is None:
            candidate_skill = payload.get("candidateSkill") or payload.get("skill") or ""
        result = compute_skill_roi(user_skills, jobs, str(candidate_skill))
        return result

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
