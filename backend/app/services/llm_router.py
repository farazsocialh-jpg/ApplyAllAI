"""Tiered LLM routing with PII stripping and zero-retention enforcement.

Spec v2.4 splits model traffic by data class:

* **Public JD work** (extraction, keyword expansion, scoring rationale on a
  public job description) may use free-tier APIs.
* **Private work** (CV rewriting, cover letters, anything containing the user's
  PII) must go to a contractual zero-data-retention paid provider or the local
  vLLM, never to a free tier.

The router refuses the unsafe combination instead of relying on caller
discipline.  PII is replaced with stable tokens before a paid call and
re-hydrated locally afterwards, so the provider never sees the raw values.

Pure stdlib at import time; no provider SDK is imported here.
"""

from __future__ import annotations

import hashlib
import os
import re
from dataclasses import dataclass, field
from enum import Enum
from typing import Any

from .upload_security import detect_injection, wrap_untrusted


class TaskClass(str, Enum):
    """Data classes that decide which provider tier may be used."""

    PUBLIC_JD = "public_jd"
    PRIVATE_CV = "private_cv"
    PRIVATE_COVER_LETTER = "private_cover_letter"

    @property
    def is_private(self) -> bool:
        return self is not TaskClass.PUBLIC_JD


@dataclass(frozen=True)
class Provider:
    name: str
    model: str
    zero_retention: bool
    free_tier: bool
    local: bool = False
    base_url: str = ""

    def as_dict(self) -> dict[str, Any]:
        return {
            "name": self.name,
            "model": self.model,
            "zero_retention": self.zero_retention,
            "free_tier": self.free_tier,
            "local": self.local,
        }


#: Safe defaults.  Free tiers are public-JD only; paid providers must be
#: contractual ZDR; the local vLLM is always acceptable for private text.
DEFAULT_PROVIDERS: tuple[Provider, ...] = (
    Provider("free-tier", "public-jd-mini", zero_retention=False, free_tier=True),
    Provider("zdr-paid", "zdr-large", zero_retention=True, free_tier=False),
    Provider(
        "local-vllm",
        os.environ.get("VLLM_MODEL", "Qwen/Qwen3-8B-Instruct"),
        zero_retention=True,
        free_tier=False,
        local=True,
        base_url=os.environ.get("VLLM_BASE_URL", ""),
    ),
)

_PII_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("email", re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b")),
    ("phone", re.compile(r"(?<!\w)(?:\+\d{1,3}[\s.-]?)?(?:\(\d{2,4}\)[\s.-]?)?\d{3}[\s.-]?\d{3,4}[\s.-]?\d{3,4}(?!\w)")),
    ("linkedin", re.compile(r"https?://(?:[a-z]{2,3}\.)?linkedin\.com/[^\s)>\]]+", re.IGNORECASE)),
    ("iban", re.compile(r"\b[A-Z]{2}\d{2}[A-Z0-9]{10,30}\b")),
    ("postal", re.compile(r"\b\d{1,5}\s+[A-Z][A-Za-z]+(?:\s+[A-Z][A-Za-z]+)*\s(?:Street|St|Road|Rd|Avenue|Ave|Lane|Ln|Boulevard|Blvd)\b")),
)


def detect_pii(text: str) -> list[str]:
    """Kinds of PII present in ``text`` (never the values themselves)."""
    found: list[str] = []
    for kind, pattern in _PII_PATTERNS:
        if pattern.search(text or ""):
            found.append(kind)
    return found


class RoutingError(RuntimeError):
    """No provider is acceptable for this task/data combination."""


@dataclass
class Route:
    task: TaskClass
    provider: Provider
    stripped_text: str
    vault: "PIIVault"
    pii_kinds: list[str]
    injection: list[dict[str, str]] = field(default_factory=list)

    @property
    def requires_pii_stripping(self) -> bool:
        return bool(self.pii_kinds)

    def as_dict(self) -> dict[str, Any]:
        return {
            "task": self.task.value,
            "provider": self.provider.as_dict(),
            "pii_kinds": list(self.pii_kinds),
            "requires_pii_stripping": self.requires_pii_stripping,
            "injection_findings": list(self.injection),
        }


class PIIVault:
    """Reversible token map for one request; never persisted or logged."""

    def __init__(self) -> None:
        self._map: dict[str, str] = {}
        self._counters: dict[str, int] = {}

    def strip(self, text: str) -> str:
        masked = text or ""
        for kind, pattern in _PII_PATTERNS:
            def _replace(match: re.Match[str], _kind: str = kind) -> str:
                value = match.group(0)
                for token, original in self._map.items():
                    if original == value:
                        return token
                index = self._counters.get(_kind, 0) + 1
                self._counters[_kind] = index
                token = f"[[PII:{_kind.upper()}:{index}]]"
                self._map[token] = value
                return token

            masked = pattern.sub(_replace, masked)
        return masked

    def rehydrate(self, text: str) -> str:
        restored = text or ""
        for token, value in self._map.items():
            restored = restored.replace(token, value)
        return restored

    @property
    def token_count(self) -> int:
        return len(self._map)

    def digest(self) -> str:
        """Stable hash of the token map, for audit logs without the values."""
        joined = "|".join(sorted(self._map))
        return hashlib.sha256(joined.encode("utf-8")).hexdigest()[:16]


class LLMRouter:
    """Selects a provider for a task and prepares a safe payload."""

    def __init__(self, providers: tuple[Provider, ...] | None = None) -> None:
        self.providers = tuple(providers or DEFAULT_PROVIDERS)

    def _pick(self, *, task: TaskClass, pii: list[str]) -> Provider:
        private = task.is_private or bool(pii)
        if private:
            for provider in self.providers:
                if provider.zero_retention and provider.local:
                    return provider
            for provider in self.providers:
                if provider.zero_retention:
                    return provider
            raise RoutingError(
                "no zero-retention provider configured for private CV/CL work"
            )
        for provider in self.providers:
            if provider.free_tier:
                return provider
        for provider in self.providers:
            if provider.zero_retention:
                return provider
        raise RoutingError("no provider configured for public JD work")

    def route(
        self,
        task: TaskClass | str,
        text: str,
        *,
        source: str | None = None,
        untrusted: bool = False,
    ) -> Route:
        task_class = task if isinstance(task, TaskClass) else TaskClass(str(task))
        pii = detect_pii(text)
        if task_class.is_private and untrusted:
            raise RoutingError("private CV/cover-letter task cannot use untrusted-source mode")
        vault = PIIVault()
        payload = vault.strip(text)
        if untrusted:
            payload = wrap_untrusted(payload, source=source or "scraped")
        provider = self._pick(task=task_class, pii=pii)
        if provider.free_tier and (pii or task_class.is_private):
            raise RoutingError("free-tier provider may not receive PII")
        return Route(
            task=task_class,
            provider=provider,
            stripped_text=payload,
            vault=vault,
            pii_kinds=pii,
            injection=detect_injection(text) if untrusted else [],
        )

    def describe(self) -> list[dict[str, Any]]:
        return [p.as_dict() for p in self.providers]


def build_router() -> LLMRouter:
    """Router with the configured vLLM endpoint, else provider defaults."""
    providers = list(DEFAULT_PROVIDERS)
    base_url = os.environ.get("VLLM_BASE_URL", "").strip()
    if base_url:
        providers = [
            Provider(
                p.name,
                p.model,
                p.zero_retention,
                p.free_tier,
                p.local,
                base_url if p.local else p.base_url,
            )
            for p in providers
        ]
    return LLMRouter(tuple(providers))
