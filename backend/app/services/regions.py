"""Region labels and their explicit ISO 3166-1 alpha-2 country sets.

The data lives in ``regions.txt`` next to this module and is the single source
of region truth. A region lists a country only when that country is named in
the file: no label implies "all of EMEA" or "all of Europe".

The Android client does not expand labels. The backend declares
``remote_scope`` and ``remote_countries`` on each listing, and the client reads
those values (see ``docs/CORE_DATA_CONTRACTS.md``).
"""

from __future__ import annotations

import re
from functools import lru_cache
from pathlib import Path

REGIONS_PATH = Path(__file__).with_name("regions.txt")

_CODE_RE = re.compile(r"^[A-Z]{2}$")
_LINE_RE = re.compile(r"^\s*([A-Z][A-Z0-9_]*)\s*=\s*(.+?)\s*$")

#: Whole-word labels and common spellings that name a region from the file.
REGION_ALIASES: dict[str, str] = {
    "eu": "EU",
    "european union": "EU",
    "eea": "EEA",
    "europe": "EUROPE",
    "north america": "NORTH_AMERICA",
    "north-america": "NORTH_AMERICA",
    "latam": "LATAM",
    "latin america": "LATAM",
    "apac": "APAC",
    "asia pacific": "APAC",
    "asia-pacific": "APAC",
    "middle east": "MIDDLE_EAST",
    "africa": "AFRICA",
    "emea": "EMEA",
}


class RegionDataError(ValueError):
    """The region data file is malformed or internally inconsistent."""


def load_regions(path: Path | str | None = None) -> dict[str, frozenset[str]]:
    """Parse ``regions.txt`` into ``{name: frozenset(codes)}``.

    A line may reference an earlier region with ``@NAME``. Unknown references,
    duplicate definitions and malformed codes raise :class:`RegionDataError`,
    so a typo cannot silently shrink a region.
    """
    source = Path(path) if path is not None else REGIONS_PATH
    regions: dict[str, frozenset[str]] = {}
    for number, raw in enumerate(source.read_text(encoding="utf-8").splitlines(), start=1):
        line = raw.split("#", 1)[0].strip()
        if not line:
            continue
        match = _LINE_RE.match(line)
        if match is None:
            raise RegionDataError(f"{source.name}:{number}: expected NAME = CODE,CODE")
        name, values = match.group(1), match.group(2)
        if name in regions:
            raise RegionDataError(f"{source.name}:{number}: duplicate region {name}")
        codes: set[str] = set()
        for token in (item.strip() for item in values.split(",")):
            if not token:
                continue
            if token.startswith("@"):
                reference = token[1:].strip()
                if reference not in regions:
                    raise RegionDataError(
                        f"{source.name}:{number}: unknown region reference {reference}"
                    )
                codes.update(regions[reference])
            elif _CODE_RE.match(token):
                codes.add(token)
            else:
                raise RegionDataError(f"{source.name}:{number}: invalid country code {token!r}")
        regions[name] = frozenset(codes)
    if not regions:
        raise RegionDataError(f"{source.name}: no regions defined")
    return regions


@lru_cache(maxsize=1)
def regions() -> dict[str, frozenset[str]]:
    """The parsed region table (cached for the process)."""
    return load_regions()


def region_names() -> tuple[str, ...]:
    return tuple(sorted(regions()))


def expand_region(label: str | None) -> frozenset[str] | None:
    """Return the country set for a label, or ``None`` when it is not a region."""
    text = str(label or "").strip()
    if not text:
        return None
    canonical = text.upper().replace(" ", "_").replace("-", "_")
    table = regions()
    if canonical in table:
        return table[canonical]
    alias = REGION_ALIASES.get(text.lower())
    if alias is not None:
        return table[alias]
    return None


def region_name_for(label: str | None) -> str | None:
    """Return the canonical file name of a label, or ``None``."""
    text = str(label or "").strip()
    if not text:
        return None
    canonical = text.upper().replace(" ", "_").replace("-", "_")
    if canonical in regions():
        return canonical
    return REGION_ALIASES.get(text.lower())


def regions_in_text(text: str | None) -> list[tuple[str, frozenset[str]]]:
    """Find whole-word region labels in free text, longest label first.

    Returns ``[(canonical name, country set)]`` in the order the labels appear.
    """
    lowered = str(text or "").lower()
    if not lowered:
        return []
    found: list[tuple[int, str, str]] = []
    candidates: dict[str, str] = {name.lower().replace("_", " "): name for name in regions()}
    candidates.update(REGION_ALIASES)
    for label in sorted(candidates, key=len, reverse=True):
        pattern = r"(?<![a-z])" + re.escape(label) + r"(?![a-z])"
        match = re.search(pattern, lowered)
        if match is not None:
            found.append((match.start(), candidates[label], label))
    found.sort(key=lambda item: (item[0], -len(item[2])))
    ordered: list[tuple[str, frozenset[str]]] = []
    seen: set[str] = set()
    for _position, name, _label in found:
        if name in seen:
            continue
        seen.add(name)
        ordered.append((name, regions()[name]))
    return ordered
