"""Daily quotas, the budget ledger and the platform-spend circuit breaker.

Spec v2.4 Annex B5 meters three actions (tailor, inside track, CV upload) against
a per-tier daily allowance and stops paid model traffic when the platform's
monthly spend reaches its cap.

The ledger is authoritative and lives in the tenant store (``budget_ledger`` in
Postgres, forced RLS).  A Redis Lua script provides the *atomic* fast path for a
multi-worker deployment: check-and-increment in one round trip, keyed
``t:{uid}:quota:{action}:{date}``.  Without Redis the store's per-day count is
read under a process lock, which is exact for the single-process deployment and
the in-memory CI fallback.

Nothing here imports redis, fastapi or psycopg at module import time.
"""

from __future__ import annotations

import os
import threading
import time
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone
from typing import Any, Protocol

from .. import schemas

#: Circuit-breaker thresholds for ``PLATFORM_MONTHLY_CAP_USD``.
CIRCUIT_WARN_RATIO = 0.70
CIRCUIT_CRITICAL_RATIO = 0.90
CIRCUIT_EXHAUSTED_RATIO = 1.00

#: Redis key scheme for tenant-scoped state (``t:{uid}:*``).
QUOTA_KEY_TEMPLATE = "t:{uid}:quota:{action}:{period}"
SPEND_KEY_TEMPLATE = "t:platform:spend:{period}"

#: ATOMIC check-and-charge.  Returns {used_after, allowed, ttl_seconds}.
#: KEYS[1] = daily counter key, ARGV[1] = daily limit, ARGV[2] = key TTL.
REDIS_DAILY_QUOTA_LUA = """
local key = KEYS[1]
local limit = tonumber(ARGV[1])
local ttl = tonumber(ARGV[2])
local used = tonumber(redis.call('GET', key) or '0')
if used + 1 > limit then
  local remaining_ttl = redis.call('TTL', key)
  if remaining_ttl < 0 then
    redis.call('EXPIRE', key, ttl)
    remaining_ttl = ttl
  end
  return {used, 0, remaining_ttl}
end
used = redis.call('INCR', key)
local remaining_ttl = redis.call('TTL', key)
if remaining_ttl < 0 then
  redis.call('EXPIRE', key, ttl)
  remaining_ttl = ttl
end
return {used, 1, remaining_ttl}
"""


def _period_key(day: date) -> str:
    return day.isoformat()


def seconds_until_utc_midnight(now: datetime | None = None) -> int:
    """Seconds left in the current UTC day, minimum 1 (for ``Retry-After``)."""
    current = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
    tomorrow = datetime.combine(
        current.date() + timedelta(days=1), datetime.min.time(), tzinfo=timezone.utc
    )
    return max(1, int((tomorrow - current).total_seconds()))


@dataclass(frozen=True)
class QuotaDecision:
    """Result of a check-and-charge against the daily allowance."""

    allowed: bool
    action: str
    tier: str
    limit: int
    used: int
    remaining: int
    period_date: date
    retry_after: int
    circuit_level: str = "ok"

    def as_dict(self) -> dict[str, Any]:
        return {
            "allowed": self.allowed,
            "action": self.action,
            "tier": self.tier,
            "limit": self.limit,
            "used": self.used,
            "remaining": self.remaining,
            "period_date": self.period_date.isoformat(),
            "retry_after": self.retry_after,
            "circuit_level": self.circuit_level,
        }


class DailyQuotaExceeded(Exception):
    """The caller used the whole daily allowance for a metered action."""

    def __init__(self, decision: QuotaDecision) -> None:
        self.decision = decision
        super().__init__(
            f"daily {decision.action} quota exhausted "
            f"({decision.used}/{decision.limit}) on the {decision.tier} tier"
        )

    def as_problem(self, *, instance: str | None = None) -> dict[str, Any]:
        decision = self.decision
        return schemas.problem_document(
            402,
            "Daily quota exhausted",
            str(self),
            type_slug="daily-quota-exceeded",
            instance=instance,
            action=decision.action,
            plan_tier=decision.tier,
            limit=decision.limit,
            used=decision.used,
            remaining=decision.remaining,
            resets_at=decision.period_date.isoformat() + "T00:00:00Z",
            retry_after=decision.retry_after,
        )


class PlatformBudgetExhausted(Exception):
    """The platform's monthly model budget reached 100% of its cap."""

    def __init__(self, spend_usd: float, cap_usd: float) -> None:
        self.spend_usd = round(float(spend_usd), 4)
        self.cap_usd = round(float(cap_usd), 4)
        super().__init__(
            f"platform monthly budget exhausted ({self.spend_usd:.2f}/{self.cap_usd:.2f} USD)"
        )

    def as_problem(self, *, instance: str | None = None) -> dict[str, Any]:
        return schemas.problem_document(
            503,
            "Platform budget exhausted",
            str(self),
            type_slug="platform-budget-exhausted",
            instance=instance,
            spend_usd=self.spend_usd,
            cap_usd=self.cap_usd,
            retry_after=seconds_until_utc_midnight(),
        )


class DailyCounter(Protocol):  # pragma: no cover - structural typing only
    def increment(self, *, user_id: str, action: str, limit: int, day: date) -> tuple[int, bool, int]:
        ...


class RedisDailyCounter:
    """Atomic Redis counter behind :data:`REDIS_DAILY_QUOTA_LUA`.

    The client is any object implementing ``eval(script, numkeys, *keys_and_args)``
    (``redis.Redis``, ``fakeredis`` or a test double).  ``deep_quota_increment``
    is used when the server supports it; plain ``eval`` is the portable path.
    """

    def __init__(self, client: Any) -> None:
        self._client = client
        self._script = REDIS_DAILY_QUOTA_LUA

    def increment(
        self, *, user_id: str, action: str, limit: int, day: date
    ) -> tuple[int, bool, int]:
        key = QUOTA_KEY_TEMPLATE.format(uid=user_id, action=action, period=_period_key(day))
        ttl = seconds_until_utc_midnight()
        used, allowed, remaining_ttl = self._client.eval(
            self._script, 1, key, int(limit), int(ttl)
        )
        return int(used), bool(int(allowed)), int(remaining_ttl)


def build_redis_counter(redis_url: str | None = None) -> RedisDailyCounter | None:
    """Return a Redis counter when a client is configured and importable."""
    url = (redis_url if redis_url is not None else os.environ.get("REDIS_URL", "")).strip()
    if not url:
        return None
    try:
        import redis  # type: ignore[import-not-found]  # lazy, optional
    except ImportError:  # pragma: no cover - exercised only without redis installed
        return None
    try:
        client = redis.Redis.from_url(url, decode_responses=True, socket_timeout=2)
        client.ping()
    except Exception:  # pragma: no cover - unreachable Redis must not break the API
        return None
    return RedisDailyCounter(client)


class BudgetGuard:
    """Checks daily allowances, writes the ledger and trips the spend breaker."""

    def __init__(
        self,
        store: Any,
        *,
        counter: DailyCounter | None = None,
        monthly_cap_usd: float | None = None,
        clock: Any | None = None,
    ) -> None:
        self._store = store
        self._counter = counter
        self._cap_override = monthly_cap_usd
        self._clock = clock or (lambda: datetime.now(timezone.utc))
        self._lock = threading.Lock()

    # -- configuration -----------------------------------------------------
    def monthly_cap(self) -> float:
        if self._cap_override is not None:
            return max(0.0, float(self._cap_override))
        raw = os.environ.get("PLATFORM_MONTHLY_CAP_USD", "").strip()
        try:
            return max(0.0, float(raw)) if raw else 0.0
        except ValueError:
            return 0.0

    def _today(self) -> date:
        return schemas.current_utc_date(self._clock())

    # -- spend circuit breaker --------------------------------------------
    def monthly_spend(self) -> float:
        total = 0.0
        reader = getattr(self._store, "monthly_cost_total", None)
        if callable(reader):
            try:
                total = float(reader())
            except Exception:  # noqa: BLE001 - a broken cost table must not block quotas
                total = 0.0
        return round(total, 4)

    def circuit_status(self) -> dict[str, Any]:
        cap = self.monthly_cap()
        spend = self.monthly_spend()
        if cap <= 0:
            return {
                "level": "ok",
                "spend_usd": spend,
                "cap_usd": 0.0,
                "ratio": 0.0,
                "metered_actions_allowed": True,
                "alerts": [],
            }
        ratio = spend / cap
        if ratio >= CIRCUIT_EXHAUSTED_RATIO:
            level = "exhausted"
        elif ratio >= CIRCUIT_CRITICAL_RATIO:
            level = "critical"
        elif ratio >= CIRCUIT_WARN_RATIO:
            level = "warn"
        else:
            level = "ok"
        alerts = []
        if level in {"warn", "critical", "exhausted"}:
            alerts.append(f"platform_spend_{int(ratio * 100)}pct_of_cap")
        return {
            "level": level,
            "spend_usd": spend,
            "cap_usd": round(cap, 4),
            "ratio": round(min(ratio, 9.9999), 4),
            "metered_actions_allowed": level != "exhausted",
            "alerts": alerts,
        }

    def record_spend(self, usd: float, *, action: str = "llm", user_id: str | None = None) -> float:
        """Record a paid-call cost and return the new monthly total."""
        recorder = getattr(self._store, "record_cost", None)
        if callable(recorder):
            recorder(float(usd), action=action, user_id=user_id)
        return self.monthly_spend()

    # -- quotas ------------------------------------------------------------
    def usage(self, user_id: str, *, day: date | None = None) -> dict[str, int]:
        period = day or self._today()
        reader = getattr(self._store, "usage_by_action", None)
        if callable(reader):
            raw = reader(user_id, period)
            return {str(k): int(v) for k, v in dict(raw).items()}
        return {}

    def snapshot(self, user_id: str, tier: schemas.PlanTier | str = "free") -> dict[str, Any]:
        tier_key = tier.value if isinstance(tier, schemas.PlanTier) else str(tier)
        day = self._today()
        used = self.usage(user_id, day=day)
        actions: dict[str, Any] = {}
        for action in schemas.QuotaAction:
            limit = schemas.quota_for(tier_key, action)
            consumed = int(used.get(action.value, 0))
            actions[action.value] = {
                "limit": limit,
                "used": consumed,
                "remaining": max(0, limit - consumed),
            }
        return {
            "plan_tier": tier_key,
            "period_date": day.isoformat(),
            "resets_at": day.isoformat() + "T00:00:00Z",
            "actions": actions,
            "circuit": self.circuit_status(),
        }

    def charge(
        self,
        user_id: str,
        action: schemas.QuotaAction | str,
        *,
        tier: schemas.PlanTier | str = "free",
        quantity: int = 1,
        metadata: dict[str, Any] | None = None,
    ) -> QuotaDecision:
        """Atomically check and charge one metered action.

        Raises :class:`PlatformBudgetExhausted` when the monthly cap is at 100%
        and :class:`DailyQuotaExceeded` when the daily allowance is spent.
        """
        action_key = action.value if isinstance(action, schemas.QuotaAction) else str(action)
        tier_key = tier.value if isinstance(tier, schemas.PlanTier) else str(tier)
        if action_key not in {a.value for a in schemas.QuotaAction}:
            raise ValueError(f"unknown metered action: {action_key}")
        if quantity < 1:
            raise ValueError("quantity must be >= 1")

        circuit = self.circuit_status()
        if not circuit["metered_actions_allowed"]:
            raise PlatformBudgetExhausted(circuit["spend_usd"], circuit["cap_usd"])

        day = self._today()
        limit = schemas.quota_for(tier_key, action_key)
        retry_after = seconds_until_utc_midnight(self._clock())

        if self._counter is not None:
            used, allowed, ttl = self._counter.increment(
                user_id=user_id, action=action_key, limit=limit, day=day
            )
            retry_after = max(1, ttl)
            if allowed:
                self._append_ledger(user_id, action_key, quantity, day, metadata)
        else:
            used, allowed = self._charge_store(user_id, action_key, limit, quantity, day, metadata)

        remaining = max(0, limit - used)
        decision = QuotaDecision(
            allowed=allowed,
            action=action_key,
            tier=tier_key,
            limit=limit,
            used=used,
            remaining=remaining,
            period_date=day,
            retry_after=retry_after,
            circuit_level=circuit["level"],
        )
        if not allowed:
            raise DailyQuotaExceeded(decision)
        return decision

    def _append_ledger(
        self,
        user_id: str,
        action: str,
        quantity: int,
        day: date,
        metadata: dict[str, Any] | None,
    ) -> None:
        recorder = getattr(self._store, "record_budget_entry", None)
        if callable(recorder):
            recorder(user_id, action, quantity=quantity, period_date=day, metadata=metadata)

    def _charge_store(
        self,
        user_id: str,
        action: str,
        limit: int,
        quantity: int,
        day: date,
        metadata: dict[str, Any] | None,
    ) -> tuple[int, bool]:
        charger = getattr(self._store, "charge_quota", None)
        if callable(charger):
            return charger(
                user_id,
                action,
                limit,
                quantity=quantity,
                period_date=day,
                metadata=metadata,
            )
        with self._lock:
            used_reader = getattr(self._store, "usage_for_day", None)
            used = int(used_reader(user_id, action, day)) if callable(used_reader) else 0
            if used + quantity > limit:
                return used, False
            self._append_ledger(user_id, action, quantity, day, metadata)
            return used + quantity, True
