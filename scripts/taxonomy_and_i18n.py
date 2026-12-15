"""Load and validate career families and language dictionaries."""

from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def load_career_families(path: Path | None = None) -> dict:
    p = path or ROOT / "data" / "career_families.json"
    return json.loads(p.read_text(encoding="utf-8"))


def load_language_dictionaries(path: Path | None = None) -> dict:
    p = path or ROOT / "data" / "language_dictionaries.json"
    return json.loads(p.read_text(encoding="utf-8"))


def validate() -> tuple[bool, list[str]]:
    errors: list[str] = []
    cf = load_career_families()
    ld = load_language_dictionaries()
    if cf.get("count") != 30:
        errors.append(f"career families count {cf.get('count')} != 30")
    if len(cf.get("families", [])) != 30:
        errors.append(f"career families list {len(cf.get('families', []))} != 30")
    if ld.get("count", 0) < 20:
        errors.append(f"language dictionaries count {ld.get('count')} < 20")
    if len(ld.get("languages", {})) < 20:
        errors.append(f"languages {len(ld.get('languages', {}))} < 20")
    return (len(errors) == 0, errors)


if __name__ == "__main__":
    ok, errs = validate()
    print("OK" if ok else "FAIL")
    for e in errs:
        print(" -", e)
