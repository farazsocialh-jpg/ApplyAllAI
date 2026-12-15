"""Multi-worker stores: idempotency and rate limits shared through Redis."""

from __future__ import annotations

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
    assert throttle.is_locked("user@example.com") is False
    throttle.record_failure("user@example.com")
    throttle.record_failure("user@example.com")
    assert throttle.is_locked("user@example.com") is True
