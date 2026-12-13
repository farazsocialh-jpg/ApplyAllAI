"""Anonymous, global company-source discovery store.

Only the public career-page fields needed to fetch job listings are retained.
Any personal/CV fields are stripped on ingest so the endpoint can never become a
PII sink.
"""

from __future__ import annotations

import threading
from datetime import datetime, timezone
from typing import Any, Iterable

ALLOWED_FIELDS = {
    "domain",
    "careers_url",
    "ats_provider",
    "ats_slug",
    "country",
    "language",
    "confidence",
    "discovered_at",
}

PII_FIELD_HINTS = {
    "email",
    "name",
    "phone",
    "cv",
    "resume",
    "candidate",
    "user_id",
    "profile",
    "salary",
}


class CompanySourceStore:
    def __init__(self) -> None:
        self._rows: dict[str, dict[str, Any]] = {}
        self._lock = threading.Lock()

    @staticmethod
    def _clean(item: Any) -> dict[str, Any] | None:
        if not isinstance(item, dict):
            return None
        cleaned: dict[str, Any] = {}
        for key, value in item.items():
            if key not in ALLOWED_FIELDS:
                continue
            if any(hint in key.lower() for hint in PII_FIELD_HINTS):
                continue
            cleaned[key] = value
        if "domain" not in cleaned or not str(cleaned.get("domain") or "").strip():
            return None
        cleaned["domain"] = str(cleaned["domain"]).strip().lower()
        if "discovered_at" not in cleaned or not cleaned.get("discovered_at"):
            cleaned["discovered_at"] = datetime.now(timezone.utc).isoformat()
        return cleaned

    def upsert(self, items: Iterable[Any]) -> int:
        count = 0
        with self._lock:
            for item in items:
                cleaned = self._clean(item)
                if cleaned is None:
                    continue
                domain = cleaned["domain"]
                existing = self._rows.get(domain)
                if existing is None or float(cleaned.get("confidence") or 0) >= float(
                    existing.get("confidence") or 0
                ):
                    self._rows[domain] = {**existing, **cleaned} if existing else cleaned
                count += 1
        return count

    def list(self) -> list[dict[str, Any]]:
        with self._lock:
            return [dict(row) for row in self._rows.values()]

    def get(self, domain: str) -> dict[str, Any] | None:
        with self._lock:
            row = self._rows.get(str(domain or "").strip().lower())
            return dict(row) if row else None

    def clear(self) -> None:
        with self._lock:
            self._rows.clear()


company_source_store = CompanySourceStore()
"""Module-level singleton used by the API route."""


def upsert_company_sources(items: Iterable[Any]) -> int:
    return company_source_store.upsert(items)
