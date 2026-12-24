#!/usr/bin/env python3
"""Generate or check SkillAliasTable.kt from data/skill_aliases.json.

Usage:
  python3 scripts/generate_skill_alias_table.py          # write the Kotlin file
  python3 scripts/generate_skill_alias_table.py --check  # fail if it differs
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "data" / "skill_aliases.json"
TARGET = (
    ROOT
    / "core"
    / "src"
    / "main"
    / "kotlin"
    / "com"
    / "jobradar"
    / "core"
    / "match"
    / "SkillAliasTable.kt"
)

HEADER = """package com.jobradar.core.match

/**
 * Shared alias dictionary generated from `data/skill_aliases.json`.
 * Keys are canonical skill labels; values are the aliases that map to them.
 * Kept as Kotlin data so :core needs no JSON dependency or asset loader.
 * Do not edit by hand. Regenerate with `python3 scripts/generate_skill_alias_table.py`.
 */
internal object SkillAliasTable {
    val groups: List<Pair<String, List<String>>> = listOf(
"""

FOOTER = """    )
}
"""


def _kstr(value: str) -> str:
    escaped = (
        value.replace("\\", "\\\\")
        .replace('"', '\\"')
        .replace("$", "\\$")
    )
    return f'"{escaped}"'


def render(source: Path) -> str:
    data = json.loads(source.read_text(encoding="utf-8"))
    lines = [HEADER]
    for name, spec in data.get("skills", {}).items():
        aliases = ", ".join(_kstr(alias) for alias in spec.get("aliases", []))
        lines.append(f"        {_kstr(name)} to listOf({aliases}),\n")
    lines.append(FOOTER)
    return "".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--check",
        action="store_true",
        help="Exit 1 when SkillAliasTable.kt is out of date",
    )
    args = parser.parse_args(argv)
    expected = render(SOURCE)
    if args.check:
        current = TARGET.read_text(encoding="utf-8") if TARGET.exists() else ""
        if current != expected:
            print(
                f"{TARGET.relative_to(ROOT)} is out of date. "
                "Run: python3 scripts/generate_skill_alias_table.py",
                file=sys.stderr,
            )
            return 1
        print(f"{TARGET.relative_to(ROOT)} matches data/skill_aliases.json")
        return 0
    TARGET.parent.mkdir(parents=True, exist_ok=True)
    TARGET.write_text(expected, encoding="utf-8")
    print(f"Wrote {TARGET.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
