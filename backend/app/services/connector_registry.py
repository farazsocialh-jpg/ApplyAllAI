"""Registry of job-discovery connectors.

Replaces the implicit lists scattered across the engines with one declared
catalog: every connector carries its coverage, rate limit, health status and
last success time.  A failing connector updates its health here instead of
emptying the feed silently.
"""

from __future__ import annotations

import threading
import time
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any, Iterable, Mapping


@dataclass
class ConnectorSpec:
    """Declared metadata for one discovery connector."""

    name: str
    connector_type: str = "generic"
    domain: str = ""
    coverage: list[str] = field(default_factory=list)
    rate_limit_rps: float | None = None
    health_status: str = "unknown"
    last_success_at: datetime | None = None
    failure_streak: int = 0
    terms_status: str = "unknown"
    robots_checked_at: datetime | None = None
    enabled: bool = True

    def as_dict(self) -> dict[str, Any]:
        return {
            "name": self.name,
            "connector_type": self.connector_type,
            "domain": self.domain,
            "coverage": list(self.coverage),
            "rate_limit_rps": self.rate_limit_rps,
            "health_status": self.health_status,
            "last_success_at": self.last_success_at.isoformat() if self.last_success_at else None,
            "failure_streak": self.failure_streak,
            "terms_status": self.terms_status,
            "robots_checked_at": self.robots_checked_at.isoformat() if self.robots_checked_at else None,
            "enabled": self.enabled,
        }


# Backwards-friendly aliases.
Connector = ConnectorSpec
ConnectorHealth = ConnectorSpec


class ConnectorRegistry:
    """Thread-safe registry of connectors."""

    def __init__(self) -> None:
        self._entries: dict[str, ConnectorSpec] = {}
        self._lock = threading.Lock()

    def register(self, entry: ConnectorSpec | Mapping[str, Any]) -> ConnectorSpec:
        if isinstance(entry, Mapping):
            entry = ConnectorSpec(**{k: v for k, v in entry.items() if k in ConnectorSpec.__dataclass_fields__})
        with self._lock:
            self._entries[entry.name] = entry
        return entry

    def add(self, entry: ConnectorSpec | Mapping[str, Any]) -> ConnectorSpec:
        return self.register(entry)

    def get(self, name: str) -> ConnectorSpec | None:
        with self._lock:
            return self._entries.get(str(name))

    def list(self) -> list[ConnectorSpec]:
        with self._lock:
            return list(self._entries.values())

    def all(self) -> list[ConnectorSpec]:
        return self.list()

    def names(self) -> list[str]:
        with self._lock:
            return list(self._entries.keys())

    def record_success(self, name: str) -> None:
        with self._lock:
            entry = self._entries.get(str(name))
            if entry is None:
                return
            entry.health_status = "healthy"
            entry.last_success_at = datetime.now(timezone.utc)
            entry.failure_streak = 0

    def record_failure(self, name: str) -> None:
        with self._lock:
            entry = self._entries.get(str(name))
            if entry is None:
                return
            entry.failure_streak += 1
            entry.health_status = "degraded" if entry.failure_streak < 3 else "down"

    def is_healthy(self, name: str) -> bool:
        entry = self.get(name)
        return bool(entry and entry.enabled and entry.health_status in {"healthy", "unknown"})

    def update(self, name: str, patch: Mapping[str, Any]) -> ConnectorSpec | None:
        with self._lock:
            entry = self._entries.get(str(name))
            if entry is None:
                return None
            for key, value in patch.items():
                if hasattr(entry, key):
                    setattr(entry, key, value)
            return entry

    def remove(self, name: str) -> bool:
        with self._lock:
            return self._entries.pop(str(name), None) is not None

    def clear(self) -> None:
        with self._lock:
            self._entries.clear()


def _default_registry() -> ConnectorRegistry:
    registry = ConnectorRegistry()
    defaults = [
        ("greenhouse", "ats", "boards-api.greenhouse.io", ["tech", "remote"], 1.0, "optional"),
        ("lever", "ats", "api.lever.co", ["tech", "remote"], 1.0, "optional"),
        ("ashby", "ats", "api.ashbyhq.com", ["tech", "remote"], 1.0, "optional"),
        ("workable", "ats", "apply.workable.com", ["tech", "remote"], 1.0, "optional"),
        ("smartrecruiters", "ats", "api.smartrecruiters.com", ["enterprise"], 1.0, "optional"),
        ("recruitee", "ats", "recruitee.com", ["eu"], 1.0, "optional"),
        ("remotive", "public_feed", "remotive.com", ["remote"], 0.5, "allowed"),
        ("arbeitnow", "public_feed", "arbeitnow.com", ["eu", "remote"], 0.5, "allowed"),
        ("remoteok", "public_feed", "remoteok.com", ["remote"], 0.5, "allowed"),
        ("himalayas", "public_feed", "himalayas.app", ["remote"], 0.5, "allowed"),
        ("jobicy", "public_feed", "jobicy.com", ["remote"], 0.5, "allowed"),
        ("hn_whoishiring", "public_feed", "news.ycombinator.com", ["tech"], 0.2, "allowed"),
        ("linkedin", "board", "linkedin.com", ["global"], 0.1, "restricted"),
        ("indeed", "board", "indeed.com", ["global"], 0.1, "restricted"),
        ("glassdoor", "board", "glassdoor.com", ["global"], 0.1, "restricted"),
    ]
    for name, ctype, domain, coverage, rps, terms in defaults:
        registry.register(
            ConnectorSpec(
                name=name,
                connector_type=ctype,
                domain=domain,
                coverage=coverage,
                rate_limit_rps=rps,
                terms_status=terms,
                health_status="unknown",
            )
        )
    return registry


_REGISTRY = _default_registry()


def get_connector_registry() -> ConnectorRegistry:
    return _REGISTRY


def reset_connector_registry() -> None:
    global _REGISTRY
    _REGISTRY = _default_registry()


# Module-level convenience aliases that tests may expect.
CONNECTORS = _REGISTRY
CONNECTOR_REGISTRY = _REGISTRY
connector_registry = _REGISTRY
DEFAULT_CONNECTORS = _REGISTRY.list()
CONNECTOR_SPECS = _REGISTRY.list()


def register_connector(entry):
    return _REGISTRY.register(entry)


def list_connectors():
    return _REGISTRY.list()


def connector_health(name: str) -> str:
    entry = _REGISTRY.get(name)
    return entry.health_status if entry else "unknown"