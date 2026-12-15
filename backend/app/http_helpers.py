"""Pure-stdlib HTTP/security helpers shared by the API and the scanners.

Nothing in this module imports FastAPI, httpx, or any ML/document library, so it
can be imported in every environment (including the test environment where only
pydantic and pytest are installed).  In particular this module never logs or
returns raw CV text, e-mail addresses, phone numbers or names.
"""

from __future__ import annotations

import hashlib
import ipaddress
import json
import os
import re
import socket
import threading
import time
import uuid
from collections import deque
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any, Callable, Iterable, Mapping
from urllib.parse import urlparse, urlunparse

# ---------------------------------------------------------------------------
# Correlation IDs and PII-safe logging
# ---------------------------------------------------------------------------

_CORRELATION_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,128}$")

# Only these keys may ever be emitted by the structured logger.  Anything else
# (raw_text, email, phone, name, filename, ...) is dropped before formatting.
_LOG_ALLOWLIST = frozenset(
    {
        "correlation_id",
        "method",
        "path",
        "status_code",
        "duration_ms",
        "engine",
        "scanned",
        "page_count",
        "llm_structured",
        "warning_count",
        "job_count",
        "board",
        "connector",
        "idempotency_replayed",
        "error_code",
    }
)


def new_correlation_id() -> str:
    """Return an opaque, non-PII request identifier."""
    return uuid.uuid4().hex


def valid_correlation_id(value: str | None) -> bool:
    return bool(value) and bool(_CORRELATION_RE.fullmatch(value))  # type: ignore[arg-type]


def safe_log_fields(**fields: Any) -> dict[str, Any]:
    """Filter arbitrary kwargs down to a PII-free, serialisable subset.

    Values that look like free text are rejected even when their key happens to
    be allow-listed (defence in depth against accidental PII in logs).
    """
    cleaned: dict[str, Any] = {}
    for key, value in fields.items():
        if key not in _LOG_ALLOWLIST:
            continue
        if isinstance(value, (str, bytes)):
            text = value if isinstance(value, str) else value.decode("utf-8", "ignore")
            if len(text) > 128 or "@" in text or "\n" in text:
                continue
            cleaned[key] = text
        elif isinstance(value, (int, float, bool)) or value is None:
            cleaned[key] = value
    return cleaned


def redact_url(url: str) -> str:
    """Strip userinfo and query/fragment so URLs can appear safely in logs."""
    try:
        parts = urlparse(url)
    except ValueError:
        return "<invalid-url>"
    netloc = parts.hostname or ""
    if parts.port:
        netloc = f"{netloc}:{parts.port}"
    return urlunparse((parts.scheme, netloc, parts.path, "", "", ""))


# ---------------------------------------------------------------------------
# ETag / optimistic concurrency
# ---------------------------------------------------------------------------

_ETAG_RE = re.compile(r'^W/"([^"]*)"$|^"([^"]*)"$')


def compute_etag(payload: bytes | str) -> str:
    """Strong ETag for a response body or a version token."""
    if isinstance(payload, str):
        payload = payload.encode("utf-8")
    return '"' + hashlib.sha256(payload).hexdigest() + '"'


def etag_weak_match(header: str | None, etag: str) -> bool:
    """Compare If-None-Match / If-Match values, tolerating weak validators."""
    if not header:
        return False
    candidate = _ETAG_RE.fullmatch(etag.strip())
    current = candidate.group(1) if candidate and candidate.group(1) is not None else (candidate.group(2) if candidate else etag)
    for token in header.split(","):
        token = token.strip()
        if token == "*":
            return True
        match = _ETAG_RE.fullmatch(token)
        value = match.group(1) if match and match.group(1) is not None else (match.group(2) if match else token)
        if value == current:
            return True
    return False


def check_optimistic_concurrency(if_match: str | None, current_etag: str) -> bool:
    """Return True when a write may proceed under the given If-Match header."""
    return etag_weak_match(if_match, current_etag)


# ---------------------------------------------------------------------------
# Idempotency-Key store
# ---------------------------------------------------------------------------


@dataclass
class IdempotencyRecord:
    etag: str
    status_code: int
    body: Any
    created_at: float = field(default_factory=time.monotonic)


class IdempotencyStore:
    """Small thread-safe in-memory store; swap for Redis in a multi-worker deploy."""

    def __init__(self, ttl_seconds: float = 24 * 3600, max_entries: int = 10_000) -> None:
        self._ttl = ttl_seconds
        self._max = max_entries
        self._data: dict[tuple[str, str], IdempotencyRecord] = {}
        self._inflight: set[tuple[str, str]] = set()
        self._lock = threading.Lock()

    @staticmethod
    def key(scope: str, idempotency_key: str) -> tuple[str, str]:
        if not idempotency_key or len(idempotency_key) > 255:
            raise ValueError("invalid Idempotency-Key")
        if not re.fullmatch(r"[A-Za-z0-9_.:-]+", idempotency_key):
            raise ValueError("invalid Idempotency-Key")
        return scope, idempotency_key

    def get(self, scope: str, idempotency_key: str) -> IdempotencyRecord | None:
        key = self.key(scope, idempotency_key)
        with self._lock:
            record = self._data.get(key)
            if record is None:
                return None
            if time.monotonic() - record.created_at > self._ttl:
                self._data.pop(key, None)
                return None
            return record

    def reserve(self, scope: str, idempotency_key: str) -> bool:
        """Claim an in-flight key. False means a concurrent request owns it."""
        key = self.key(scope, idempotency_key)
        with self._lock:
            if key in self._inflight or key in self._data:
                return False
            self._inflight.add(key)
            return True

    def put(self, scope: str, idempotency_key: str, *, etag: str, status_code: int, body: Any) -> IdempotencyRecord:
        key = self.key(scope, idempotency_key)
        with self._lock:
            self._inflight.discard(key)
            if len(self._data) >= self._max:
                oldest = min(self._data, key=lambda k: self._data[k].created_at)
                self._data.pop(oldest, None)
            record = IdempotencyRecord(etag=etag, status_code=status_code, body=body)
            self._data[key] = record
            return record

    def release(self, scope: str, idempotency_key: str) -> None:
        key = self.key(scope, idempotency_key)
        with self._lock:
            self._inflight.discard(key)


class RedisIdempotencyStore:
    """Idempotency store shared by every worker through Redis.

    Falls back to the in-process :class:`IdempotencyStore` when Redis is not
    configured, which is correct for a single worker.  ``reserve`` claims the
    key atomically (``SET NX``) so two workers cannot replay the same request.
    """

    INFLIGHT = "__INFLIGHT__"

    def __init__(self, client: Any | None = None, ttl_seconds: int = 24 * 3600) -> None:
        self._client = client
        self._ttl = ttl_seconds
        self._local = IdempotencyStore(ttl_seconds=float(ttl_seconds))
        self.degraded = False

    @property
    def backend(self) -> str:
        """`redis` only while shared storage is actually usable."""
        return "redis" if self._client is not None and not self.degraded else "memory"

    def _mark_degraded(self) -> None:
        self.degraded = True
        self._client = None

    @staticmethod
    def _rkey(scope: str, idempotency_key: str) -> str:
        scope_key, key = IdempotencyStore.key(scope, idempotency_key)
        return f"idem:{scope_key}:{key}"

    def get(self, scope: str, idempotency_key: str) -> IdempotencyRecord | None:
        if self._client is None:
            return self._local.get(scope, idempotency_key)
        try:
            raw = self._client.get(self._rkey(scope, idempotency_key))
        except Exception:  # noqa: BLE001 - outage falls back to per-process state
            self._mark_degraded()
            return self._local.get(scope, idempotency_key)
        if not raw or raw == self.INFLIGHT:
            return None
        data = json.loads(raw)
        return IdempotencyRecord(
            etag=data["etag"],
            status_code=int(data["status_code"]),
            body=data["body"],
        )

    def reserve(self, scope: str, idempotency_key: str) -> bool:
        if self._client is None:
            return self._local.reserve(scope, idempotency_key)
        try:
            return bool(
                self._client.set(self._rkey(scope, idempotency_key), self.INFLIGHT, nx=True, ex=60)
            )
        except Exception:  # noqa: BLE001
            self._mark_degraded()
            return self._local.reserve(scope, idempotency_key)

    def put(
        self,
        scope: str,
        idempotency_key: str,
        *,
        etag: str,
        status_code: int,
        body: Any,
    ) -> IdempotencyRecord:
        if self._client is None:
            return self._local.put(
                scope, idempotency_key, etag=etag, status_code=status_code, body=body
            )
        payload = json.dumps({"etag": etag, "status_code": status_code, "body": body})
        try:
            self._client.set(self._rkey(scope, idempotency_key), payload, ex=self._ttl)
        except Exception:  # noqa: BLE001
            self._mark_degraded()
            return self._local.put(
                scope, idempotency_key, etag=etag, status_code=status_code, body=body
            )
        return IdempotencyRecord(etag=etag, status_code=status_code, body=body)

    def release(self, scope: str, idempotency_key: str) -> None:
        if self._client is None:
            self._local.release(scope, idempotency_key)
            return
        rkey = self._rkey(scope, idempotency_key)
        try:
            if self._client.get(rkey) == self.INFLIGHT:
                self._client.delete(rkey)
        except Exception:  # noqa: BLE001
            self._mark_degraded()
            self._local.release(scope, idempotency_key)


def build_idempotency_store() -> RedisIdempotencyStore:
    """Idempotency store backed by Redis when ``REDIS_URL`` is set."""
    return RedisIdempotencyStore(_redis_from_env())


# ---------------------------------------------------------------------------
# In-memory sliding-window rate limiter
# ---------------------------------------------------------------------------


class SlidingWindowRateLimiter:
    """Thread-safe per-key sliding-window limiter for a single process.

    Swap for Redis in a multi-worker deployment.  ``check`` returns
    ``(allowed, retry_after_seconds)`` and never logs caller identifiers.
    """

    def __init__(self, clock: Callable[[], float] | None = None) -> None:
        self._clock = clock or time.monotonic
        self._events: dict[str, deque[float]] = {}
        self._lock = threading.Lock()

    def check(self, key: str, *, limit: int, window_seconds: float) -> tuple[bool, float]:
        if limit <= 0:
            return True, 0.0
        now = self._clock()
        with self._lock:
            events = self._events.setdefault(key, deque())
            cutoff = now - window_seconds
            while events and events[0] <= cutoff:
                events.popleft()
            if len(events) >= limit:
                return False, max(0.0, events[0] + window_seconds - now)
            events.append(now)
            return True, 0.0

    def reset(self) -> None:
        with self._lock:
            self._events.clear()


def _redis_from_env() -> Any | None:
    """A Redis client when ``REDIS_URL`` is set and importable, else None."""
    url = os.environ.get("REDIS_URL", "").strip()
    if not url:
        return None
    try:
        import redis  # type: ignore[import-not-found]  # lazy, optional

        return redis.Redis.from_url(url, decode_responses=True)
    except Exception:  # noqa: BLE001 - Redis is optional
        return None


class RedisSlidingWindowRateLimiter:
    """Per-key fixed-window limiter shared by every worker through Redis.

    ``check`` keeps the ``(allowed, retry_after_seconds)`` contract of
    :class:`SlidingWindowRateLimiter`.  Each window is its own key, so no
    cleanup step is needed.  When Redis is unset, unreachable or errors the
    call falls back to the in-process limiter (correct for a single worker).
    """

    def __init__(self, client: Any | None = None) -> None:
        self._client = client
        self._local = SlidingWindowRateLimiter()
        self.degraded = False

    @property
    def backend(self) -> str:
        return "redis" if self._client is not None and not self.degraded else "memory"

    def check(self, key: str, *, limit: int, window_seconds: float) -> tuple[bool, float]:
        if limit <= 0:
            return True, 0.0
        if self._client is None:
            return self._local.check(key, limit=limit, window_seconds=window_seconds)
        try:
            window = max(1, int(window_seconds))
            now = time.time()
            index = int(now // window)
            bucket = f"rl:{key}:{index}"
            count = int(self._client.incr(bucket))
            if count == 1:
                self._client.expire(bucket, window + 1)
            if count <= limit:
                return True, 0.0
            return False, max(0.0, (index + 1) * window - now)
        except Exception:  # noqa: BLE001 - never fail open on a Redis hiccup
            self.degraded = True
            return self._local.check(key, limit=limit, window_seconds=window_seconds)

    def reset(self) -> None:
        self._local.reset()


def build_rate_limiter() -> RedisSlidingWindowRateLimiter:
    """Limiter backed by Redis when ``REDIS_URL`` is set."""
    return RedisSlidingWindowRateLimiter(_redis_from_env())


class SharedKeyValue:
    """Small JSON key/value store on Redis with an in-process fallback.

    Replaces per-process dicts (profile ETags, deletion progress) so every
    worker sees the same value.  A Redis error degrades to the local dict
    instead of failing the request.
    """

    def __init__(self, prefix: str, client: Any | None = None) -> None:
        self._prefix = prefix
        self._client = client
        self._local: dict[str, str] = {}

    def get(self, key: str) -> Any | None:
        storage_key = self._prefix + key
        raw: str | None = None
        if self._client is not None:
            try:
                raw = self._client.get(storage_key)
            except Exception:  # noqa: BLE001 - fall back to local state
                raw = None
        if raw is None:
            raw = self._local.get(storage_key)
        if raw is None:
            return None
        try:
            return json.loads(raw)
        except (TypeError, ValueError):
            return None

    def set(self, key: str, value: Any) -> None:
        storage_key = self._prefix + key
        raw = json.dumps(value)
        self._local[storage_key] = raw
        if self._client is not None:
            try:
                self._client.set(storage_key, raw)
            except Exception:  # noqa: BLE001 - local copy still answers
                pass


def build_shared_kv(prefix: str) -> SharedKeyValue:
    """Shared store backed by Redis when ``REDIS_URL`` is set."""
    return SharedKeyValue(prefix, _redis_from_env())


# ---------------------------------------------------------------------------
# Strict upload validation
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class ValidatedUpload:
    filename: str
    content_type: str
    size: int
    kind: str  # "pdf" or "docx"
    magic: str


class FileValidationError(ValueError):
    """Raised for disallowed MIME types, magic bytes, filenames or sizes."""


# (kind, allowed MIME types, magic byte predicates)
_MIME_BY_KIND = {
    "pdf": frozenset({"application/pdf", "application/x-pdf"}),
    "docx": frozenset(
        {
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/msword",  # legacy .doc is rejected by magic check below
        }
    ),
}


def _looks_like_pdf(data: bytes) -> bool:
    return data[:5] == b"%PDF-" and b"%%EOF" in data[-2048:]


def _looks_like_docx(data: bytes) -> bool:
    # Office Open XML is a ZIP archive whose first member is [Content_Types].xml.
    return data[:4] == b"PK\x03\x04" and b"[Content_Types].xml" in data[:4096] and b"word/document.xml" in data[:8192]


_MAGIC_BY_KIND = {"pdf": _looks_like_pdf, "docx": _looks_like_docx}
_EXT_BY_KIND = {"pdf": ".pdf", "docx": ".docx"}


def validate_upload(
    *,
    filename: str | None,
    content_type: str | None,
    data: bytes,
    max_bytes: int = 10 * 1024 * 1024,
    allowed_kinds: Iterable[str] = ("pdf", "docx"),
) -> ValidatedUpload:
    """Validate a CV upload by extension, declared MIME and magic bytes.

    Validation failures never include file contents in their messages.
    """
    allowed = set(allowed_kinds)
    if not data:
        raise FileValidationError("empty file")
    if len(data) > max_bytes:
        raise FileValidationError("file too large")
    name = (filename or "").strip()
    if not name or len(name) > 255 or "/" in name or "\\" in name or "\x00" in name:
        raise FileValidationError("invalid filename")
    mime = (content_type or "").split(";")[0].strip().lower()
    if not mime:
        raise FileValidationError("missing content type")

    matched: str | None = None
    for kind in allowed:
        ext = _EXT_BY_KIND.get(kind)
        if ext and not name.lower().endswith(ext):
            continue
        if mime not in _MIME_BY_KIND.get(kind, frozenset()):
            continue
        if _MAGIC_BY_KIND.get(kind, lambda _b: False)(data):
            matched = kind
            break
    if matched is None:
        raise FileValidationError("file type does not match its extension or content")
    return ValidatedUpload(filename=name, content_type=mime, size=len(data), kind=matched, magic=_EXT_BY_KIND[matched])


# ---------------------------------------------------------------------------
# SSRF guard
# ---------------------------------------------------------------------------

# Cloud metadata + link-local + special ranges. ipaddress covers the rest.
_BLOCKED_NETWORKS = tuple(
    ipaddress.ip_network(cidr)
    for cidr in (
        "0.0.0.0/8",
        "10.0.0.0/8",
        "100.64.0.0/10",
        "127.0.0.0/8",
        "169.254.0.0/16",
        "172.16.0.0/12",
        "192.0.0.0/24",
        "192.168.0.0/16",
        "198.18.0.0/15",
        "198.51.100.0/24",
        "203.0.113.0/24",
        "224.0.0.0/4",
        "240.0.0.0/4",
        "::1/128",
        "fc00::/7",
        "fe80::/10",
        "ff00::/8",
        "::ffff:0:0/96",
    )
)
_BLOCKED_HOSTNAMES = frozenset({"metadata", "metadata.google.internal", "metadata.goog"})
_ALLOWED_SCHEMES = frozenset({"http", "https"})


class SSRFError(ValueError):
    """Raised when an outbound URL fails the SSRF policy."""


Resolver = Callable[[str, int | None], list[tuple[Any, ...]]]


def _ip_is_blocked(ip: str) -> bool:
    try:
        address = ipaddress.ip_address(ip)
    except ValueError:
        return True
    if isinstance(address, ipaddress.IPv6Address) and address.ipv4_mapped:
        address = address.ipv4_mapped
    return any(address in network for network in _BLOCKED_NETWORKS)


def assert_public_url(
    url: str,
    *,
    resolver: Resolver | None = None,
    allowed_hosts: frozenset[str] | None = None,
    allow_localhost: bool = False,
) -> str:
    """Validate ``url`` against the SSRF policy and return it unchanged.

    Blocks non-HTTP(S) schemes, userinfo, non-default ports, private/reserved IP
    literals, hostnames resolving to private/reserved IPs (including IPv4-mapped
    IPv6), and cloud metadata endpoints.  ``resolver`` is injectable so tests can
    run fully offline.
    """
    try:
        parts = urlparse(url)
    except ValueError as exc:
        raise SSRFError("malformed url") from exc
    if parts.scheme.lower() not in _ALLOWED_SCHEMES:
        raise SSRFError("disallowed scheme")
    if parts.username is not None or parts.password is not None:
        raise SSRFError("userinfo is not allowed")
    host = parts.hostname
    if not host:
        raise SSRFError("missing host")
    host = host.lower().rstrip(".")
    if parts.port not in (None, 80, 443):
        raise SSRFError("disallowed port")
    if allowed_hosts is not None and host not in allowed_hosts:
        raise SSRFError("host not allow-listed")
    if host in _BLOCKED_HOSTNAMES:
        raise SSRFError("blocked metadata host")
    if host in ("localhost", "127.0.0.1", "::1") and not allow_localhost:
        raise SSRFError("localhost is not allowed")

    # Literal IP addresses (including IPv6 brackets stripped by .hostname).
    try:
        literal = ipaddress.ip_address(host)
    except ValueError:
        literal = None
    if literal is not None:
        if _ip_is_blocked(str(literal)) and not allow_localhost:
            raise SSRFError("blocked ip literal")
        return url

    resolve = resolver or socket.getaddrinfo
    try:
        infos: list[tuple[Any, ...]] = resolve(host, parts.port or (443 if parts.scheme.lower() == "https" else 80))
    except (OSError, UnicodeError) as exc:
        raise SSRFError("dns resolution failed") from exc
    if not infos:
        raise SSRFError("dns resolution failed")
    for info in infos:
        sockaddr = info[4]
        ip = sockaddr[0] if isinstance(sockaddr, tuple) else None
        if not ip or _ip_is_blocked(str(ip)):
            if not allow_localhost:
                raise SSRFError("host resolves to a blocked address")
    return url


def assert_public_chain(
    urls: Iterable[str],
    *,
    resolver: Resolver | None = None,
    allowed_hosts: frozenset[str] | None = None,
) -> list[str]:
    """Guard an initial URL plus every redirect target."""
    checked: list[str] = []
    for url in urls:
        assert_public_url(url, resolver=resolver, allowed_hosts=allowed_hosts)
        checked.append(url)
    return checked


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()
