"""Country and labour-market registry helpers.

Loads ``data/country_registry.json`` and provides lookup helpers used by
collection, classification and coverage reporting. The registry is the
single source of truth for country metadata and coverage status.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
REGISTRY_PATH = ROOT / "data" / "country_registry.json"


def load_registry(path: Path = REGISTRY_PATH) -> dict[str, Any]:
    with path.open(encoding="utf-8") as f:
        return json.load(f)


def countries(registry: dict[str, Any] | None = None) -> list[dict[str, Any]]:
    reg = registry if registry is not None else load_registry()
    return list(reg.get("countries", []))


def by_code(code: str, registry: dict[str, Any] | None = None) -> dict[str, Any] | None:
    code = (code or "").strip().upper()
    for c in countries(registry):
        if c.get("country_code") == code:
            return c
    return None


def by_region(region: str, registry: dict[str, Any] | None = None) -> list[dict[str, Any]]:
    return [c for c in countries(registry) if c.get("region") == region]


def coverage_counts(registry: dict[str, Any] | None = None) -> dict[str, int]:
    from collections import Counter
    return dict(Counter(c.get("coverage_status", "NOT_DISCOVERED") for c in countries(registry)))


if __name__ == "__main__":
    reg = load_registry()
    print("countries:", len(countries(reg)))
    print("regions:", len(set(c["region"] for c in countries(reg))))
    print("coverage:", coverage_counts(reg))
