"""Structured source execution runtime for the ApplyAllAI ingestion pipeline.

Every source fetch reports a structured result instead of silently returning an
empty list on failure.  Failures, empty responses, disabled sources and
missing configuration are explicit, observable states.

This module has no third-party imports at module import time (httpx is
imported lazily where needed) so unit tests can import it anywhere.
"""

from __future__ import annotations

import json
import os
import random
import time
from dataclasses import dataclass, field, asdict
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable, Iterable


# Explicit source execution statuses.
SUCCESS = "SUCCESS"
SUCCESS_WITH_WARNINGS = "SUCCESS_WITH_WARNINGS"
EMPTY_VALID = "EMPTY_VALID"
FAILED = "FAILED"
BLOCKED_EXTERNAL = "BLOCKED_EXTERNAL"
DISABLED = "DISABLED"
SKIPPED_CONFIGURATION = "SKIPPED_CONFIGURATION"
SKIPPED_RATE_LIMIT = "SKIPPED_RATE_LIMIT"

ALL_STATUSES = {
    SUCCESS,
    SUCCESS_WITH_WARNINGS,
    EMPTY_VALID,
    FAILED,
    BLOCKED_EXTERNAL,
    DISABLED,
    SKIPPED_CONFIGURATION,
    SKIPPED_RATE_LIMIT,
}

# Statuses that represent a hard source failure for health evaluation.
FAILURE_STATUSES = {FAILED, BLOCKED_EXTERNAL}
# Statuses that are not failures but produced no records.
NON_ERROR_NO_DATA_STATUSES = {
    EMPTY_VALID,
    DISABLED,
    SKIPPED_CONFIGURATION,
    SKIPPED_RATE_LIMIT,
}

_EXECUTIONS: list[dict[str, Any]] = []
_LAST_SUCCESS: dict[str, str] = {}


def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()


def reset_executions() -> None:
    """Reset in-process execution state (used by tests)."""
    _EXECUTIONS.clear()
    _LAST_SUCCESS.clear()


def set_last_success(source_id: str, ts: str | None) -> None:
    if ts:
        _LAST_SUCCESS[source_id] = ts


def get_executions() -> list[dict[str, Any]]:
    return [dict(item) for item in _EXECUTIONS]


def _status_code_of(exc: BaseException) -> int | None:
    for attr in ("status_code",):
        value = getattr(exc, attr, None)
        if isinstance(value, int):
            return value
    response = getattr(exc, "response", None)
    if response is not None:
        value = getattr(response, "status_code", None)
        if isinstance(value, int):
            return value
    return None


def classify_http_status(status_code: int | None) -> tuple[str, str, bool]:
    """Map an HTTP status code to (status, error_type, retry_eligible)."""
    if status_code is None:
        return FAILED, "unknown", True
    if 200 <= status_code < 300:
        return SUCCESS, "", False
    if status_code in (301, 302, 303, 307, 308):
        return FAILED, "http_redirect", False
    if status_code == 400:
        return FAILED, "http_400_bad_request", False
    if status_code in (401, 403):
        return BLOCKED_EXTERNAL, f"http_{status_code}_access_denied", False
    if status_code == 404:
        return FAILED, "http_404_not_found", False
    if status_code == 429:
        return SKIPPED_RATE_LIMIT, "http_429_rate_limited", True
    if status_code >= 500:
        return FAILED, f"http_{status_code}_server_error", True
    return FAILED, f"http_{status_code}", False


def classify_exception(exc: BaseException, http_status: int | None = None) -> tuple[str, str, str, bool]:
    """Return (status, error_type, error_message, retry_eligible)."""
    status_code = http_status if http_status is not None else _status_code_of(exc)
    name = type(exc).__name__
    message = str(exc)[:500]
    if status_code is not None and status_code >= 400:
        status, error_type, retry = classify_http_status(status_code)
        return status, error_type, f"{name}: {message}", retry
    lower = f"{name} {message}".lower()
    if "timeout" in lower or "timed out" in lower:
        return FAILED, "timeout", f"{name}: {message}", True
    if "json" in lower or isinstance(exc, ValueError):
        return FAILED, "invalid_json", f"{name}: {message}", False
    if "connect" in lower or "network" in lower or "temporary" in lower:
        return FAILED, "network_error", f"{name}: {message}", True
    return FAILED, "exception", f"{name}: {message}", True


@dataclass
class SourceResult:
    """Structured result for one source execution."""

    source_id: str
    category: str = ""
    country: str | None = None
    region: str | None = None
    status: str = EMPTY_VALID
    started_at: str = field(default_factory=now_iso)
    finished_at: str | None = None
    duration_ms: int = 0
    http_status: int | None = None
    records_discovered: int = 0
    records_accepted: int = 0
    records_rejected: int = 0
    duplicates: int = 0
    skipped: int = 0
    error_type: str | None = None
    error_message: str | None = None
    last_success_at: str | None = None
    retry_eligible: bool = False
    warnings: list[str] = field(default_factory=list)
    metadata: dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


class SourceRun:
    """Collector used inside a fetch function to emit one structured result."""

    def __init__(
        self,
        source_id: str,
        *,
        category: str = "",
        country: str | None = None,
        region: str | None = None,
        metadata: dict[str, Any] | None = None,
    ) -> None:
        self.source_id = source_id
        self.category = category
        self.country = country
        self.region = region
        self.metadata = metadata or {}
        self._started = time.monotonic()
        self._started_iso = now_iso()
        self._http_status: int | None = None
        self._error_type: str | None = None
        self._error_message: str | None = None
        self._status: str | None = None
        self._retry_eligible = False
        self._warnings: list[str] = []
        self._skipped = 0
        self._rejected = 0
        self._discovered: int | None = None
        self._duplicates = 0
        self._recorded = False

    def http(self, status_code: int | None) -> "SourceRun":
        self._http_status = status_code
        return self

    def warning(self, message: str) -> "SourceRun":
        self._warnings.append(message)
        return self

    def skip(self, count: int = 1) -> "SourceRun":
        self._skipped += count
        return self

    def reject(self, count: int = 1) -> "SourceRun":
        self._rejected += count
        return self

    def duplicate(self, count: int = 1) -> "SourceRun":
        self._duplicates += count
        return self

    def discovered(self, count: int) -> "SourceRun":
        self._discovered = count
        return self

    def configure_missing(self, message: str = "missing credentials") -> "SourceRun":
        self._status = SKIPPED_CONFIGURATION
        self._error_type = "missing_configuration"
        self._error_message = message
        return self

    def disabled(self, message: str = "disabled") -> "SourceRun":
        self._status = DISABLED
        self._error_message = message
        return self

    def blocked(self, message: str, *, retry_eligible: bool = False) -> "SourceRun":
        self._status = BLOCKED_EXTERNAL
        self._error_type = "http_403_access_denied"
        self._error_message = message[:500]
        self._retry_eligible = retry_eligible
        return self

    def fail(self, exc: BaseException | str, *, http_status: int | None = None) -> "SourceRun":
        if isinstance(exc, BaseException):
            status, error_type, message, retry = classify_exception(exc, http_status)
        else:
            status = FAILED
            error_type = "error"
            message = exc[:500]
            retry = False
        self._status = status
        self._error_type = error_type
        self._error_message = message
        self._retry_eligible = retry
        if http_status is not None:
            self._http_status = http_status
        return self

    def _derive_status(self, accepted: int) -> str:
        if self._status:
            return self._status
        if self._http_status is not None and not (200 <= self._http_status < 300):
            status, error_type, retry = classify_http_status(self._http_status)
            self._error_type = self._error_type or error_type
            self._retry_eligible = retry
            return status
        if accepted == 0:
            return EMPTY_VALID
        if self._warnings or self._rejected or self._skipped:
            return SUCCESS_WITH_WARNINGS
        return SUCCESS

    def finish(
        self,
        records: Iterable[dict[str, Any]] | None = None,
        *,
        status: str | None = None,
        discovered: int | None = None,
        last_success_at: str | None = None,
    ) -> list[dict[str, Any]]:
        items = list(records or [])
        if status is not None:
            self._status = status
        if discovered is not None:
            self._discovered = discovered
        accepted = len(items)
        derived = self._derive_status(accepted)
        if derived != SUCCESS and derived != SUCCESS_WITH_WARNINGS and accepted:
            # Partial data from a failed/warned source is still surfaced, but the
            # source status stays explicit.
            pass
        finished = now_iso()
        duration_ms = int((time.monotonic() - self._started) * 1000)
        last_success = last_success_at or _LAST_SUCCESS.get(self.source_id)
        if derived in (SUCCESS, SUCCESS_WITH_WARNINGS, EMPTY_VALID):
            last_success = finished
            _LAST_SUCCESS[self.source_id] = finished
        result = SourceResult(
            source_id=self.source_id,
            category=self.category,
            country=self.country,
            region=self.region,
            status=derived,
            started_at=self._started_iso,
            finished_at=finished,
            duration_ms=duration_ms,
            http_status=self._http_status,
            records_discovered=self._discovered if self._discovered is not None else accepted,
            records_accepted=accepted,
            records_rejected=self._rejected,
            duplicates=self._duplicates,
            skipped=self._skipped,
            error_type=self._error_type,
            error_message=self._error_message,
            last_success_at=last_success,
            retry_eligible=self._retry_eligible,
            warnings=list(self._warnings),
            metadata=dict(self.metadata),
        )
        record_result(result)
        self._recorded = True
        return items


def record_result(result: SourceResult | dict[str, Any]) -> None:
    data = result.to_dict() if isinstance(result, SourceResult) else dict(result)
    _EXECUTIONS.append(data)


def _parse_retry_after(value: str | None) -> float | None:
    if not value:
        return None
    try:
        return max(0.0, float(value))
    except (TypeError, ValueError):
        return None


async def request_with_retry(
    client: Any,
    method: str,
    url: str,
    *,
    max_attempts: int | None = None,
    base_delay: float | None = None,
    max_delay: float | None = None,
    rate_limit_seconds: float = 0.0,
    **kwargs: Any,
) -> Any:
    """Perform an HTTP request with bounded, jittered retries.

    Retries only transient failures (timeouts, 429, 5xx).  Permanent 4xx
    failures (400/401/403/404) are returned immediately without retry.  A
    ``Retry-After`` header is honoured.  The last response or exception is
    returned/raised when attempts are exhausted.
    """
    if max_attempts is None:
        max_attempts = int(os.environ.get("SOURCE_HTTP_MAX_ATTEMPTS", "3"))
    if base_delay is None:
        base_delay = float(os.environ.get("SOURCE_HTTP_BASE_DELAY", "0.5"))
    if max_delay is None:
        max_delay = float(os.environ.get("SOURCE_HTTP_MAX_DELAY", "8"))
    max_attempts = max(1, max_attempts)

    last_exc: BaseException | None = None
    last_response: Any = None
    for attempt in range(1, max_attempts + 1):
        if rate_limit_seconds and rate_limit_seconds > 0:
            # Simple pacing between attempts for rate-limited sources.
            if attempt > 1:
                pass
        try:
            if hasattr(client, "request"):
                response = await client.request(method, url, **kwargs)
            else:
                response = await client.get(url, **kwargs)
        except BaseException as exc:  # noqa: BLE001 - classified by caller
            last_exc = exc
            if attempt >= max_attempts:
                raise
            delay = min(max_delay, base_delay * (2 ** (attempt - 1))) + random.uniform(0, base_delay)
            time.sleep(delay)
            continue
        last_response = response
        status_code = getattr(response, "status_code", 0) or 0
        if status_code in (429,) or status_code >= 500:
            if attempt >= max_attempts:
                return response
            retry_after = _parse_retry_after(getattr(response, "headers", {}).get("Retry-After"))
            delay = retry_after if retry_after is not None else min(
                max_delay, base_delay * (2 ** (attempt - 1))
            )
            delay += random.uniform(0, base_delay)
            time.sleep(min(delay, max_delay))
            continue
        return response
    if last_response is not None:
        return last_response
    if last_exc is not None:
        raise last_exc
    raise RuntimeError("request_with_retry made no attempt")


def build_source_manifest(
    *,
    region: str | None = None,
    country: str | None = None,
    career_family: str | None = None,
    source_filter: str | None = None,
    chunk: int = 0,
    chunks: int = 1,
    records: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    """Build a manifest from the in-process source executions."""
    executions = get_executions()
    summary: dict[str, int] = {}
    for item in executions:
        summary[item["status"]] = summary.get(item["status"], 0) + 1
    country_counts: dict[str, int] = {}
    source_counts: dict[str, int] = {}
    family_counts: dict[str, int] = {}
    for rec in records or []:
        cc = str(rec.get("country") or "UNKNOWN")
        country_counts[cc] = country_counts.get(cc, 0) + 1
        sid = str(rec.get("source_id") or rec.get("source") or "unknown")
        source_counts[sid] = source_counts.get(sid, 0) + 1
        fam = str(rec.get("career_family") or "unknown")
        family_counts[fam] = family_counts.get(fam, 0) + 1
    return {
        "schema_version": "1.0",
        "generated_at": now_iso(),
        "region": region,
        "country_filter": country or None,
        "career_family_filter": career_family or None,
        "source_filter": source_filter or None,
        "chunk": chunk,
        "chunks": chunks,
        "executions": executions,
        "status_counts": summary,
        "sources_attempted": len(executions),
        "sources_succeeded": sum(1 for e in executions if e["status"] in (SUCCESS, SUCCESS_WITH_WARNINGS)),
        "sources_empty_valid": sum(1 for e in executions if e["status"] == EMPTY_VALID),
        "sources_failed": sum(1 for e in executions if e["status"] == FAILED),
        "sources_blocked": sum(1 for e in executions if e["status"] == BLOCKED_EXTERNAL),
        "sources_skipped": sum(
            1
            for e in executions
            if e["status"] in (DISABLED, SKIPPED_CONFIGURATION, SKIPPED_RATE_LIMIT)
        ),
        "records_discovered": sum(e.get("records_discovered", 0) for e in executions),
        "records_accepted": sum(e.get("records_accepted", 0) for e in executions),
        "records_rejected": sum(e.get("records_rejected", 0) for e in executions),
        "duplicates": sum(e.get("duplicates", 0) for e in executions),
        "records_output": len(records or []),
        "source_counts": source_counts,
        "country_counts": country_counts,
        "career_family_counts": family_counts,
    }


def write_manifest(manifest: dict[str, Any], path: str | Path) -> Path:
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_suffix(target.suffix + ".tmp")
    tmp.write_text(json.dumps(manifest, ensure_ascii=False, indent=2, default=str), encoding="utf-8")
    os.replace(tmp, target)
    return target


# ---------- Health policy ----------

DEFAULT_CRITICAL_SOURCES = {"stapply"}
DEFAULT_HEALTH_POLICY = {
    "critical_sources": sorted(DEFAULT_CRITICAL_SOURCES),
    "fail_on_critical": True,
    "fail_on_empty_global": True,
    "allow_partial_non_critical": True,
}


def evaluate_health_policy(
    manifest: dict[str, Any],
    policy: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Evaluate a run manifest against the configurable health policy.

    Returns ``{"outcome": "COMPLETE"|"PARTIAL"|"FAILED", "exit_code": 0|1,
    "reasons": [...], "critical_failures": [...], "non_critical_failures": [...]}``.
    """
    cfg = dict(DEFAULT_HEALTH_POLICY)
    if policy:
        cfg.update(policy)
    critical_ids = set(cfg.get("critical_sources") or [])
    executions = manifest.get("executions") or []
    critical_failures: list[str] = []
    non_critical_failures: list[str] = []
    blocked: list[str] = []
    config_problems: list[str] = []
    for item in executions:
        sid = str(item.get("source_id") or "")
        status = item.get("status")
        if status == FAILED:
            (critical_failures if sid in critical_ids else non_critical_failures).append(sid)
        elif status == BLOCKED_EXTERNAL:
            blocked.append(sid)
        elif status == SKIPPED_CONFIGURATION:
            config_problems.append(sid)
    reasons: list[str] = []
    exit_code = 0
    outcome = "COMPLETE"
    if critical_failures and cfg.get("fail_on_critical", True):
        reasons.append(f"critical source failed: {', '.join(sorted(set(critical_failures)))}")
        outcome = "FAILED"
        exit_code = 1
    if int(manifest.get("records_output") or 0) == 0 and int(manifest.get("sources_attempted") or 0) > 0:
        region = str(manifest.get("region") or "").strip().lower()
        critical_present = any(
            str((item or {}).get("source_id") or "") in critical_ids
            for item in (manifest.get("executions") or [])
        )
        # The empty-ingestion guard applies to the global snapshot (and any run
        # that executes a critical source). Regional shards may legitimately
        # produce zero records when their only sources are skipped or blocked.
        global_run = region == "global_snapshot" or critical_present
        reasons.append("no eligible records were produced by any source")
        if global_run and cfg.get("fail_on_empty_global", True):
            outcome = "FAILED"
            exit_code = 1
    if non_critical_failures or blocked or config_problems:
        reasons.append(
            "non-critical failures: "
            + ", ".join(sorted(set(non_critical_failures + blocked + config_problems)))
            if (non_critical_failures or blocked or config_problems)
            else ""
        )
        if outcome == "COMPLETE":
            outcome = "PARTIAL" if cfg.get("allow_partial_non_critical", True) else "FAILED"
            exit_code = 0 if outcome == "PARTIAL" else 1
    return {
        "outcome": outcome,
        "exit_code": exit_code,
        "reasons": reasons,
        "critical_failures": sorted(set(critical_failures)),
        "non_critical_failures": sorted(set(non_critical_failures)),
        "blocked_external": sorted(set(blocked)),
        "configuration_problems": sorted(set(config_problems)),
    }
