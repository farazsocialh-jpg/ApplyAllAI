"""Shared HTTP + cache helpers for the search engines.

No third-party import happens at module import time, so the engines stay
testable in a minimal environment.
"""

from __future__ import annotations

import hashlib
import json
import os
import threading
import time
from typing import Any, Callable, Mapping

DEFAULT_SEARCH_TTL = 8 * 3600  # inside the 6-12h band
PRO_SEARCH_TTL = 12 * 3600


def stable_key(*parts: Any) -> str:
    raw = "|".join("" if part is None else str(part).strip().lower() for part in parts)
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def http_get_json(
    url: str,
    *,
    headers: Mapping[str, str] | None = None,
    timeout: float = 20.0,
) -> Any:
    import httpx  # lazy

    response = httpx.get(
        url,
        headers={"Accept": "application/json", "User-Agent": "applyallai-search/1.0", **dict(headers or {})},
        timeout=timeout,
        follow_redirects=True,
    )
    response.raise_for_status()
    return response.json()


def http_get_text(
    url: str,
    *,
    headers: Mapping[str, str] | None = None,
    timeout: float = 20.0,
) -> str:
    import httpx  # lazy

    response = httpx.get(
        url,
        headers={"User-Agent": "applyallai-search/1.0", **dict(headers or {})},
        timeout=timeout,
        follow_redirects=True,
    )
    response.raise_for_status()
    return response.text


class TTLCache:
    """Thread-safe in-process TTL cache used when Redis is not configured."""

    backend = "memory"

    def __init__(self, *, default_ttl: int = DEFAULT_SEARCH_TTL) -> None:
        self.default_ttl = int(default_ttl)
        self._rows: dict[str, tuple[float, Any]] = {}
        self._lock = threading.Lock()

    def get(self, key: str) -> Any | None:
        now = time.time()
        with self._lock:
            row = self._rows.get(key)
            if row is None:
                return None
            expires, value = row
            if expires < now:
                self._rows.pop(key, None)
                return None
            return value

    def set(self, key: str, value: Any, ttl: int | None = None) -> None:
        expires = time.time() + int(ttl if ttl is not None else self.default_ttl)
        with self._lock:
            self._rows[key] = (expires, value)

    def delete(self, key: str) -> None:
        with self._lock:
            self._rows.pop(key, None)

    def clear(self) -> None:
        with self._lock:
            self._rows.clear()


class RedisCache:
    """Redis-backed cache with the same tiny interface as :class:`TTLCache`."""

    backend = "redis"

    def __init__(self, client: Any, *, prefix: str = "jobsearch:", default_ttl: int = DEFAULT_SEARCH_TTL) -> None:
        self._client = client
        self._prefix = prefix
        self.default_ttl = int(default_ttl)

    def get(self, key: str) -> Any | None:
        try:
            raw = self._client.get(self._prefix + key)
        except Exception:  # noqa: BLE001 - cache outage must not break search
            return None
        if raw is None:
            return None
        if isinstance(raw, bytes):
            raw = raw.decode("utf-8", "replace")
        try:
            return json.loads(raw)
        except ValueError:
            return None

    def set(self, key: str, value: Any, ttl: int | None = None) -> None:
        try:
            self._client.setex(
                self._prefix + key,
                int(ttl if ttl is not None else self.default_ttl),
                json.dumps(value, default=str),
            )
        except Exception:  # noqa: BLE001
            pass

    def delete(self, key: str) -> None:
        try:
            self._client.delete(self._prefix + key)
        except Exception:  # noqa: BLE001
            pass

    def clear(self) -> None:  # pragma: no cover - destructive
        try:
            for key in self._client.scan_iter(self._prefix + "*"):
                self._client.delete(key)
        except Exception:  # noqa: BLE001
            pass


def build_cache(*, default_ttl: int = DEFAULT_SEARCH_TTL) -> TTLCache | RedisCache:
    url = os.environ.get("REDIS_URL", "").strip()
    if url:
        try:
            import redis  # type: ignore[import-not-found]  # lazy, optional

            client = redis.Redis.from_url(url, decode_responses=True, socket_timeout=2)
            client.ping()
            return RedisCache(client, default_ttl=default_ttl)
        except Exception:  # noqa: BLE001 - unreachable Redis falls back to memory
            pass
    return TTLCache(default_ttl=default_ttl)


_CACHE: TTLCache | RedisCache | None = None
_CACHE_LOCK = threading.Lock()


def get_search_cache() -> TTLCache | RedisCache:
    global _CACHE
    if _CACHE is None:
        with _CACHE_LOCK:
            if _CACHE is None:
                _CACHE = build_cache()
    return _CACHE


def reset_search_cache() -> None:
    global _CACHE
    with _CACHE_LOCK:
        _CACHE = None
