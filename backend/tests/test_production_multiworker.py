"""Multi-worker stores: idempotency and rate limits shared through Redis."""

from __future__ import annotations

import os
import uuid

import pytest

from backend.app.auth import LoginThrottle
from backend.app.http_helpers import RedisIdempotencyStore, RedisSlidingWindowRateLimiter


class _FakeRedis:
    def __init__(self) -> None:
        self.kv: dict[str, str] = {}
        self.ttls: dict[str, int] = {}

    def get(self, key: str):
        return self.kv.get(key)

    def set(self, key: str, value: str, nx: bool = False, ex: int | None = None):
        if nx and key in self.kv:
            return False
        self.kv[key] = value
        if ex is not None:
            self.ttls[key] = int(ex)
        return True

    def delete(self, key: str):
        self.kv.pop(key, None)
        self.ttls.pop(key, None)

    def incr(self, key: str) -> int:
        value = int(self.kv.get(key, "0")) + 1
        self.kv[key] = str(value)
        return value

    def expire(self, key: str, ttl: int) -> bool:
        self.ttls[key] = int(ttl)
        return True

    def ttl(self, key: str) -> int:
        return self.ttls.get(key, -1)


def test_idempotency_shared_across_workers():
    shared = _FakeRedis()
    worker1 = RedisIdempotencyStore(shared)
    worker2 = RedisIdempotencyStore(shared)

    assert worker1.reserve("outbox", "key-1") is True
    assert worker2.reserve("outbox", "key-1") is False

    worker1.put("outbox", "key-1", etag='"e1"', status_code=200, body={"ok": True})
    replayed = worker2.get("outbox", "key-1")

    assert replayed is not None
    assert replayed.status_code == 200
    assert replayed.body == {"ok": True}


def test_release_only_clears_an_inflight_key():
    shared = _FakeRedis()
    store = RedisIdempotencyStore(shared)

    store.reserve("outbox", "key-2")
    store.release("outbox", "key-2")
    assert store.get("outbox", "key-2") is None
    assert store.reserve("outbox", "key-2") is True


def test_rate_limiter_shared_across_workers():
    shared = _FakeRedis()
    worker1 = RedisSlidingWindowRateLimiter(shared)
    worker2 = RedisSlidingWindowRateLimiter(shared)

    assert worker1.check("tenant-a", limit=2, window_seconds=60)[0] is True
    assert worker2.check("tenant-a", limit=2, window_seconds=60)[0] is True
    allowed, _retry_after = worker1.check("tenant-a", limit=2, window_seconds=60)
    assert allowed is False


def test_login_lockout_shared_across_workers():
    shared = _FakeRedis()
    worker1 = LoginThrottle(max_failures=3, redis_client=shared)
    worker2 = LoginThrottle(max_failures=3, redis_client=shared)

    for _ in range(3):
        worker1.record_failure("User@Example.com")

    assert worker2.is_locked("user@example.com") is True
    assert worker2.retry_after("user@example.com") > 0

    worker2.record_success("user@example.com")
    assert worker1.is_locked("user@example.com") is False


def test_login_throttle_falls_back_when_redis_fails():
    class _BrokenRedis:
        def get(self, key: str):
            raise ConnectionError("redis down")

    throttle = LoginThrottle(max_failures=2, redis_client=_BrokenRedis())
    assert throttle.backend == "redis"
    assert throttle.is_locked("user@example.com") is False
    assert throttle.degraded is True
    assert throttle.backend == "memory"
    throttle.record_failure("user@example.com")
    throttle.record_failure("user@example.com")
    assert throttle.is_locked("user@example.com") is True


def _require_redis():
    url = os.environ.get("REDIS_URL", "").strip()
    required = os.environ.get("REQUIRE_REDIS", "").strip().lower() in {"1", "true", "yes"}
    if not url:
        if required:
            pytest.fail("REQUIRE_REDIS=1 but REDIS_URL is unset")
        pytest.skip("REDIS_URL required for real Redis integration tests")
    redis_mod = pytest.importorskip("redis")
    try:
        client = redis_mod.Redis.from_url(url, decode_responses=True)
        client.ping()
    except Exception as exc:  # noqa: BLE001
        if required:
            pytest.fail(f"REQUIRE_REDIS=1 but Redis is unreachable: {exc}")
        pytest.skip(f"Redis unavailable: {exc}")
    return redis_mod, url


def test_real_redis_shared_idempotency_rate_limit_and_login_throttle():
    redis_mod, url = _require_redis()
    client1 = redis_mod.Redis.from_url(url, decode_responses=True)
    client2 = redis_mod.Redis.from_url(url, decode_responses=True)
    suffix = uuid.uuid4().hex

    worker1 = RedisIdempotencyStore(client1)
    worker2 = RedisIdempotencyStore(client2)
    assert worker1.backend == "redis" and worker2.backend == "redis"
    key = f"idem-{suffix}"
    assert worker1.reserve("outbox", key) is True
    assert worker2.reserve("outbox", key) is False
    worker1.put("outbox", key, etag='"e1"', status_code=200, body={"ok": True})
    replayed = worker2.get("outbox", key)
    assert replayed is not None and replayed.body == {"ok": True}
    assert worker1.degraded is False and worker2.degraded is False

    limiter1 = RedisSlidingWindowRateLimiter(client1)
    limiter2 = RedisSlidingWindowRateLimiter(client2)
    rate_key = f"rate-{suffix}"
    assert limiter1.check(rate_key, limit=2, window_seconds=60)[0] is True
    assert limiter2.check(rate_key, limit=2, window_seconds=60)[0] is True
    assert limiter1.check(rate_key, limit=2, window_seconds=60)[0] is False
    assert limiter1.backend == "redis" and limiter2.backend == "redis"

    throttle1 = LoginThrottle(max_failures=2, redis_client=client1)
    throttle2 = LoginThrottle(max_failures=2, redis_client=client2)
    email = f"worker-{suffix}@example.com"
    throttle1.record_failure(email)
    throttle1.record_failure(email)
    assert throttle2.is_locked(email) is True
    assert throttle2.retry_after(email) > 0
    throttle2.record_success(email)
    assert throttle1.is_locked(email) is False
    assert throttle1.backend == "redis" and throttle2.backend == "redis"


def test_real_redis_outage_degrades_explicitly_without_claiming_multiworker():
    redis_mod = pytest.importorskip("redis")
    broken = redis_mod.Redis.from_url(
        "redis://127.0.0.1:1/0",
        decode_responses=True,
        socket_connect_timeout=0.2,
        socket_timeout=0.2,
    )

    idem = RedisIdempotencyStore(broken)
    assert idem.backend == "redis"
    key = f"outage-{uuid.uuid4().hex}"
    assert idem.reserve("outbox", key) is True
    assert idem.reserve("outbox", key) is False
    assert idem.degraded is True
    assert idem.backend == "memory"
    idem.put("outbox", key, etag='"e"', status_code=200, body={"local": True})
    assert idem.get("outbox", key).body == {"local": True}

    limiter = RedisSlidingWindowRateLimiter(broken)
    assert limiter.backend == "redis"
    assert limiter.check("outage-key", limit=1, window_seconds=60)[0] is True
    assert limiter.degraded is True
    assert limiter.backend == "memory"
    assert limiter.check("outage-key", limit=1, window_seconds=60)[0] is False

    throttle = LoginThrottle(max_failures=2, redis_client=broken)
    assert throttle.backend == "redis"
    assert throttle.is_locked("outage@example.com") is False
    assert throttle.degraded is True
    assert throttle.backend == "memory"
    throttle.record_failure("outage@example.com")
    throttle.record_failure("outage@example.com")
    assert throttle.is_locked("outage@example.com") is True
