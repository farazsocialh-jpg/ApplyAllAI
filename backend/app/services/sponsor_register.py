"""Optional UK sponsor register lookup.

The Home Office publishes a register of employers licensed to sponsor workers.
A hit says the **employer holds a licence**. It does not say **this vacancy
sponsors**, so a hit never sets ``sponsorship`` to ``PROVIDED``. It only sets
``employer_sponsorship_licence``, which the client shows next to the vacancy's
own statement.

The register is optional. Without a loaded file the licence is ``UNKNOWN`` for
every employer; no value is guessed.

Point ``UK_SPONSOR_REGISTER_PATH`` at the downloaded register (CSV with the
organisation name in the first column, or a plain text file with one employer
name per line). The CSV parser reads quoted multi-line organisation names; the
register's own route columns are ignored.
"""

from __future__ import annotations

import csv
import io
import os
import re
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Iterable

REGISTER_SOURCE_URL = (
    "https://www.gov.uk/government/publications/register-of-licensed-sponsors-workers"
)

#: Legal suffixes dropped before name comparison, so "Acme Ltd" matches "Acme".
_LEGAL_SUFFIXES = (
    "limited",
    "ltd",
    "plc",
    "llp",
    "inc",
    "incorporated",
    "gmbh",
    "ag",
    "sa",
    "bv",
    "nv",
    "srl",
    "spa",
    "oy",
    "ab",
    "as",
    "co",
    "corp",
    "corporation",
    "company",
)

_HEADER_WORDS = ("organisation name", "organization name", "employer name")


def normalise_employer(name: str | None) -> str:
    """Lowercase, strip punctuation and legal suffixes for comparison."""
    text = str(name or "").lower()
    text = text.replace("&", " and ")
    text = re.sub(r"[^a-z0-9\s]", " ", text)
    tokens = [token for token in text.split() if token]
    while tokens and tokens[-1] in _LEGAL_SUFFIXES:
        tokens.pop()
    return " ".join(tokens)


def _now_iso() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


class SponsorRegister:
    """A loaded snapshot of licensed employer names."""

    def __init__(self, employers: Iterable[str], *, observed_at: str | None = None) -> None:
        self._names = {normalise_employer(name) for name in employers}
        self._names.discard("")
        self.observed_at = observed_at or _now_iso()

    def __len__(self) -> int:
        return len(self._names)

    @classmethod
    def from_text(cls, text: str, *, observed_at: str | None = None) -> "SponsorRegister":
        """Parse a CSV register or a one-name-per-line text file."""
        stripped = text.lstrip()
        names: list[str] = []
        if stripped and (stripped.startswith("Organisation") or "," in stripped.splitlines()[0]):
            for row in csv.reader(io.StringIO(text)):
                if not row:
                    continue
                first = str(row[0]).strip()
                if not first or first.lower().startswith(_HEADER_WORDS):
                    continue
                names.append(first)
        else:
            names = [line.strip() for line in text.splitlines() if line.strip()]
        return cls(names, observed_at=observed_at)

    @classmethod
    def from_path(cls, path: str | Path) -> "SponsorRegister | None":
        """Load a register file; a missing or unreadable file returns ``None``."""
        try:
            text = Path(path).read_text(encoding="utf-8", errors="replace")
        except OSError:
            return None
        register = cls.from_text(text)
        return register if len(register) else None

    def licence_for(self, employer: str | None) -> tuple[str, list[dict[str, Any]]]:
        """Return ``(LICENSED | NOT_LISTED, evidence)`` for one employer name.

        ``NOT_LISTED`` means "absent from this register snapshot", not "cannot
        sponsor". ``UNKNOWN`` is returned by the caller when no register is
        loaded at all.
        """
        name = normalise_employer(employer)
        if not name:
            return "NOT_LISTED", []
        if name in self._names:
            return "LICENSED", [
                {
                    "source": "uk_sponsor_register",
                    "source_url": REGISTER_SOURCE_URL,
                    "observed_at": self.observed_at,
                    "confidence": 1.0,
                    "method": "SOURCE",
                    "quote": f"{employer} is on the UK register of licensed sponsors",
                    "location": "employer_name",
                }
            ]
        return "NOT_LISTED", []


def register_from_env() -> SponsorRegister | None:
    """Load the register when ``UK_SPONSOR_REGISTER_PATH`` is set."""
    path = os.environ.get("UK_SPONSOR_REGISTER_PATH", "").strip()
    if not path:
        return None
    return SponsorRegister.from_path(path)
