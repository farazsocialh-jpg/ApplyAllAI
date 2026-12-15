"""Central source registry helpers.

A source entry describes one collection target. Raw discovered candidates and
verified boards are kept separate (see data/discovered_boards.json and
data/verified_boards.json).
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
REGISTRY_PATH = ROOT / "data" / "source_registry.json"


def load_registry(path: Path = REGISTRY_PATH) -> dict[str, Any]:
    with path.open(encoding="utf-8") as f:
        return json.load(f)


def sources(registry: dict[str, Any] | None = None) -> list[dict[str, Any]]:
    reg = registry if registry is not None else load_registry()
    return list(reg.get("sources", []))


def by_id(source_id: str, registry: dict[str, Any] | None = None) -> dict[str, Any] | None:
    for s in sources(registry):
        if s.get("source_id") == source_id:
            return s
    return None


def active(registry: dict[str, Any] | None = None) -> list[dict[str, Any]]:
    return [s for s in sources(registry) if s.get("active", True)]


if __name__ == "__main__":
    reg = load_registry()
    print("sources:", len(sources(reg)))
    print("active:", len(active(reg)))
