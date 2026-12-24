#!/usr/bin/env python3
"""Three-engine job-description parser with majority-vote reconciliation.

Engines:
  * ``gliner``      - GLiNER v2.1 (optional; ONNX/transformers when installed)
  * ``ojd_daps``    - ojd_daps_skills (optional; may run in a separate venv)
  * ``esco_matcher``- deterministic ESCO/O*NET-style phrase matcher

Only the ``requirements`` and ``preferred`` sections are parsed. Each engine
returns skill spans. Reconciler votes across engines and emits the structured
fields written to Parquet and consumed by Android.
"""

from __future__ import annotations

import argparse
import atexit
import hashlib
import json
import os
import re
import select
import sqlite3
import subprocess
import sys
import time
from dataclasses import dataclass, field
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Any, Iterable

import jd_cleaner

ROOT = Path(__file__).resolve().parents[1]
ALIASES_PATH = ROOT / "data" / "skill_aliases.json"

ENGINE_PHRASE = "esco_matcher"
ENGINE_GLINER = "gliner"
ENGINE_OJD = "ojd_daps"
ALL_ENGINES = [ENGINE_GLINER, ENGINE_OJD, ENGINE_PHRASE]

# Smoke text used to verify ojd_daps actually extracts skills (non-zero spans).
OJD_SMOKE_TEXT = "5+ years of Python, SQL, Power BI, and stakeholder management in asset management"
_ojd_error_reported = False

# High-signal industry/domain terms written to domain_tags_json. Matched with
# case-insensitive word boundaries against title + overview + requirements.
DOMAIN_TAG_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    ("Asset Management", re.compile(r"\basset\s+management\b", re.IGNORECASE)),
    ("Investment Management", re.compile(r"\binvestment\s+management\b", re.IGNORECASE)),
    ("Banking", re.compile(r"\bbanking\b", re.IGNORECASE)),
    ("FinTech", re.compile(r"\bfin\s?tech\b|\bfinancial\s+technology\b", re.IGNORECASE)),
    ("Capital Markets", re.compile(r"\bcapital\s+markets\b", re.IGNORECASE)),
    ("Insurance", re.compile(r"\binsurance\b", re.IGNORECASE)),
    ("Healthcare", re.compile(r"\bhealth\s?care\b", re.IGNORECASE)),
    ("Pharma", re.compile(r"\bpharma(?:ceuticals?)?\b", re.IGNORECASE)),
    ("Aviation", re.compile(r"\baviation\b|\bairlines?\b|\baerospace\b", re.IGNORECASE)),
    ("Energy", re.compile(r"\benergy\b", re.IGNORECASE)),
    ("Oil & Gas", re.compile(r"\boil\s*(?:&|and)\s*gas\b", re.IGNORECASE)),
    ("Renewables", re.compile(r"\brenewables?\b", re.IGNORECASE)),
    ("Media", re.compile(r"\bmedia\b", re.IGNORECASE)),
    ("Advertising", re.compile(r"\badvertis(?:ing|er)\b|\badtech\b", re.IGNORECASE)),
    ("E-commerce", re.compile(r"\be-?commerce\b", re.IGNORECASE)),
    ("Retail", re.compile(r"\bretail\b", re.IGNORECASE)),
    ("SaaS", re.compile(r"\bsaas\b", re.IGNORECASE)),
    ("Cloud", re.compile(r"\bcloud\b", re.IGNORECASE)),
    ("Cybersecurity", re.compile(r"\bcyber\s?security\b|\binformation\s+security\b", re.IGNORECASE)),
    ("Telecom", re.compile(r"\btelecom(?:munications?)?\b", re.IGNORECASE)),
    ("Logistics", re.compile(r"\blogistics\b", re.IGNORECASE)),
    ("Supply Chain", re.compile(r"\bsupply\s+chain\b", re.IGNORECASE)),
    ("Real Estate", re.compile(r"\breal\s+estate\b", re.IGNORECASE)),
    ("Construction", re.compile(r"\bconstruction\b", re.IGNORECASE)),
    ("Consulting", re.compile(r"\bconsulting\b", re.IGNORECASE)),
    ("Government", re.compile(r"\bgovernment\b", re.IGNORECASE)),
    ("Education", re.compile(r"\beducation\b", re.IGNORECASE)),
    ("AI / ML", re.compile(r"\bai\s*(?:/|&|and)\s*ml\b|\b(?:artificial\s+intelligence|machine\s+learning)\b|\bai\b", re.IGNORECASE)),
]


def extract_domain_tags(title: str = "", overview: str = "", requirements: str = "") -> set[str]:
    """Return industry/domain tags found in the title, overview and requirements."""
    haystack = "\n".join([title or "", overview or "", requirements or ""])
    if not haystack.strip():
        return set()
    return {tag for tag, pattern in DOMAIN_TAG_PATTERNS if pattern.search(haystack)}

# Bump when parser logic or vote thresholds change so cached parses are rebuilt.
PARSER_VERSION = "3eng-2026-12-22"
# GLiNER v2/v2.1 checkpoints are Apache-2.0. Older v0/v1 checkpoints are
# CC BY-NC 4.0, so refuse them and fall back to the licensed default.
DEFAULT_GLINER_MODEL = "urchade/gliner_medium-v2.1"
_V2_GLINER_MODEL_RE = re.compile(r"(?:^|[-_/])v2(?:\.[0-9]+)?(?:$|[-_/])", re.IGNORECASE)


def _configured_max_neural_jobs() -> int:
    """Per-run cap on jobs that run neural engines (0 = unlimited)."""
    raw = (os.environ.get("JD_MAX_NEURAL_JOBS") or "").strip()
    if not raw:
        return 0
    try:
        return max(int(raw), 0)
    except ValueError:
        return 0


def _configured_gliner_model() -> tuple[str, str | None]:
    """Return the licensed GLiNER model name and any rejected override."""
    requested = (os.environ.get("JD_GLINER_MODEL") or "").strip() or DEFAULT_GLINER_MODEL
    if not _V2_GLINER_MODEL_RE.search(requested):
        return DEFAULT_GLINER_MODEL, requested
    return requested, None

JD_INDEX_FIELDS = [
    "parse_status",
    "parse_confidence",
    "min_years_exp",
    "work_mode",
    "visa_sponsorship",
    "required_skills_json",
    "preferred_skills_json",
    "domain_tags_json",
    "freshness_days",
]

JD_DESCRIPTION_FIELDS = [
    "sections_json",
    "requirements_detail_json",
    "is_truncated",
    "description_hash",
]


@dataclass
class SkillSpan:
    canonical: str
    raw: str
    engine: str
    start: int = 0
    end: int = 0
    type: str = "skill"


@dataclass
class ExtractedSkill:
    canonical: str
    raw: str
    confidence: float
    votes: int
    type: str = "skill"
    engines: tuple[str, ...] = ()


@dataclass
class Engine:
    name: str
    available: bool = True

    def extract(self, text: str) -> list[SkillSpan]:  # pragma: no cover - interface
        return []


def _norm_key(value: str) -> str:
    return re.sub(r"\s+", " ", (value or "").strip().lower())


class SkillAliases:
    """Canonical skill map loaded from the shared alias JSON."""

    def __init__(self, path: Path | None = None):
        self.path = path or ALIASES_PATH
        self.alias_to_canonical: dict[str, str] = {}
        self.types: dict[str, str] = {}
        self.canonical_aliases: dict[str, list[str]] = {}
        self.content_hash = "missing"
        self._load()

    def _load(self) -> None:
        try:
            raw_bytes = self.path.read_bytes()
            self.content_hash = hashlib.sha256(raw_bytes).hexdigest()[:12]
            data = json.loads(raw_bytes.decode("utf-8"))
        except Exception:
            data = {"skills": {}}
        for canonical, meta in (data.get("skills") or {}).items():
            cname = str(canonical).strip()
            if not cname:
                continue
            kind = str((meta or {}).get("type") or "skill")
            aliases = list((meta or {}).get("aliases") or [])
            aliases = [a for a in aliases if str(a).strip()]
            if not aliases:
                aliases = [cname]
            if cname not in aliases:
                aliases.append(cname)
            self.types[cname] = kind
            self.canonical_aliases[cname] = aliases
            for alias in aliases:
                self.alias_to_canonical[_norm_key(str(alias))] = cname

    def canonical(self, value: str) -> str:
        raw = _norm_key(value)
        if not raw:
            return ""
        if raw in self.alias_to_canonical:
            return self.alias_to_canonical[raw]
        # Try without punctuation (except +/# which are part of language names).
        simplified = re.sub(r"[^a-z0-9+# ]+", " ", raw)
        simplified = re.sub(r"\s+", " ", simplified).strip()
        if simplified in self.alias_to_canonical:
            return self.alias_to_canonical[simplified]
        for alias, canonical in self.alias_to_canonical.items():
            if len(alias) >= 3 and alias == simplified:
                return canonical
        return value.strip()

    def skill_type(self, canonical: str) -> str:
        return self.types.get(canonical, "skill")


ALIASES = SkillAliases()


def _compile_alias_pattern(aliases: Iterable[str]) -> re.Pattern[str]:
    variants = sorted({a for a in aliases if a.strip()}, key=lambda s: (-len(s), s.lower()))
    parts = []
    for alias in variants:
        escaped = re.escape(alias)
        escaped = escaped.replace(r"\ ", r"[\s\-]+")
        parts.append(escaped)
    return re.compile(r"(?<![A-Za-z0-9+#])(" + "|".join(parts) + r")(?![A-Za-z0-9+#])", re.IGNORECASE)


class PhraseMatcherEngine(Engine):
    """Deterministic ESCO/O*NET-style phrase matcher over the alias lexicon."""

    def __init__(self, aliases: SkillAliases | None = None):
        super().__init__(name=ENGINE_PHRASE, available=True)
        self.aliases = aliases or ALIASES
        self.pattern = _compile_alias_pattern(self.aliases.alias_to_canonical.keys())

    def extract(self, text: str) -> list[SkillSpan]:
        if not text:
            return []
        spans: list[SkillSpan] = []
        for match in self.pattern.finditer(text):
            raw = match.group(1)
            canonical = self.aliases.canonical(raw)
            if not canonical:
                continue
            spans.append(
                SkillSpan(
                    canonical=canonical,
                    raw=raw.strip(),
                    engine=self.name,
                    start=match.start(),
                    end=match.end(),
                    type=self.aliases.skill_type(canonical),
                )
            )
        return spans


class GlinerEngine(Engine):
    """Optional GLiNER v2.1 adapter. Returns no spans when unavailable."""

    LABELS = ["skill", "tool", "programming language", "framework", "platform", "domain"]

    def __init__(self, aliases: SkillAliases | None = None):
        super().__init__(name=ENGINE_GLINER, available=False)
        self.aliases = aliases or ALIASES
        self.model = None
        model_name, rejected = _configured_gliner_model()
        self.model_name = model_name
        if rejected:
            print(
                f"JD parser: rejected GLiNER model {rejected!r} (not v2/v2.1); using {model_name}",
                file=sys.stderr,
                flush=True,
            )
        try:  # pragma: no cover - optional heavy dependency
            from gliner import GLiNER  # type: ignore

            self.model = GLiNER.from_pretrained(model_name)
            if os.environ.get("JD_GLINER_ONNX"):
                self.model = self.model.to("cpu")
                try:
                    self.model = self.model.optimize_for_inference()
                except Exception:
                    pass
            self.available = True
        except Exception as exc:
            self.model = None
            self.available = False
            print(
                f"JD parser: GLiNER unavailable ({model_name}): {exc}",
                file=sys.stderr,
                flush=True,
            )

    def extract(self, text: str) -> list[SkillSpan]:  # pragma: no cover - needs model
        if not self.available or self.model is None or not text:
            return []
        spans: list[SkillSpan] = []
        seen: set[tuple[str, int, int]] = set()
        # GLiNER truncates input at ~384 tokens, so chunk long sections with
        # overlap and merge the resulting spans (offsets remapped to the full text).
        # Keep each chunk under ~1100 chars / ~180 words so technical terms,
        # slashes and bullets cannot push it past the 384-token window.
        word_matches = list(re.finditer(r"\S+", text))
        if not word_matches:
            chunks = [(0, text)]
        else:
            chunks = []
            max_words = 180
            overlap = 25
            char_cap = 1100
            i = 0
            n = len(word_matches)
            while i < n:
                j = i
                chars = 0
                while (
                    j < n
                    and (j - i) < max_words
                    and chars + (word_matches[j].end() - word_matches[j].start()) + 1 <= char_cap
                ):
                    chars += (word_matches[j].end() - word_matches[j].start()) + 1
                    j += 1
                if j == i:  # single oversized token: take it alone
                    j = i + 1
                start_char = word_matches[i].start()
                end_char = word_matches[j - 1].end()
                chunks.append((start_char, text[start_char:end_char]))
                if j >= n:
                    break
                # overlap keeps boundary skills from being split across chunks
                nxt = j - overlap
                if nxt <= i:
                    nxt = i + 1
                i = nxt
        for offset, chunk_text in chunks:
            if not chunk_text:
                continue
            try:
                entities = self.model.predict_entities(chunk_text, self.LABELS, threshold=0.5)
            except Exception:
                continue
            for entity in entities or []:
                raw = str(entity.get("text") or "").strip()
                if not raw:
                    continue
                canonical = self.aliases.canonical(raw)
                if not canonical:
                    continue
                label = str(entity.get("label") or "skill").lower()
                kind = "domain" if "domain" in label else "skill"
                e_start = int(entity.get("start") or 0) + offset
                e_end = int(entity.get("end") or 0) + offset
                key = (canonical, e_start, e_end)
                if key in seen:
                    continue
                seen.add(key)
                spans.append(
                    SkillSpan(
                        canonical=canonical,
                        raw=raw,
                        engine=self.name,
                        start=e_start,
                        end=e_end,
                        type=kind,
                    )
                )
        return spans


def _load_ojd_extractor():
    """Load the ojd_daps_skills extractor when the optional package exists.

    Returns ``None`` (rather than a non-callable module) when the package or
    its spaCy NER model is unavailable, so callers can tell that ojd did not
    actually load instead of silently producing zero spans.
    """
    try:  # pragma: no cover - optional dependency
        from ojd_daps_skills.extract_skills.extract_skills import SkillsExtractor  # type: ignore

        return SkillsExtractor(taxonomy_name=os.environ.get("JD_OJD_TAXONOMY", "esco"))
    except Exception as exc:
        global _ojd_error_reported
        if not _ojd_error_reported:
            _ojd_error_reported = True
            print(f"JD parser: ojd_daps extractor failed to load: {exc}", file=sys.stderr, flush=True)
        return None


def _ojd_extract_items(extractor, text: str) -> list[Any]:
    """Run one of the ojd extractor APIs and return its raw item list."""
    if extractor is None or not text:
        return []
    is_extractor = hasattr(extractor, "extract_skills")
    if is_extractor:
        try:
            result = extractor.extract_skills([text])
        except TypeError:
            result = extractor.extract_skills(text)
    else:
        result = extractor(text)
    if isinstance(result, dict):
        result = result.get("skills") or result.get("matches") or result.get("results") or []
    if isinstance(result, list) and len(result) == 1 and isinstance(result[0], (list, tuple)):
        result = result[0]
    if isinstance(result, list) and len(result) == 1 and isinstance(result[0], dict):
        # A single-advert wrapper dict such as {"skills": [...]}.
        only = result[0]
        if any(k in only for k in ("skills", "matches", "results")):
            result = only.get("skills") or only.get("matches") or only.get("results") or []
    return list(result or [])


def _ojd_raw_items(items: Iterable[Any]) -> list[str]:
    """Flatten ojd extractor output into raw skill strings.

    ojd_daps_skills returns spaCy ``Doc`` objects whose extracted skills live
    in the ``_.skill_spans`` extension, not plain strings/dicts. Handle those
    (and any span-like object exposing ``.text``) so the adapter no longer
    drops every span.
    """
    expanded: list[Any] = []
    for item in items or []:
        spans = None
        try:
            if hasattr(item, "_") and hasattr(item._, "skill_spans"):
                spans = item._.skill_spans
        except Exception:
            spans = None
        if spans is None and hasattr(item, "skill_spans"):
            try:
                spans = getattr(item, "skill_spans")
            except Exception:
                spans = None
        if spans is not None:
            try:
                expanded.extend(list(spans or []))
            except Exception:
                expanded.append(item)
            # Also surface mapped skill names when the extractor was run with
            # mapping enabled.
            try:
                if hasattr(item, "_") and hasattr(item._, "mapped_skills"):
                    for mapped in (item._.mapped_skills or []):
                        if isinstance(mapped, dict):
                            name = mapped.get("ojo_skill") or mapped.get("skill")
                            if name:
                                expanded.append(str(name))
            except Exception:
                pass
            continue
        # Mapped-skill dicts returned directly.
        try:
            if hasattr(item, "_") and hasattr(item._, "mapped_skills"):
                for mapped in (item._.mapped_skills or []):
                    if isinstance(mapped, dict):
                        name = mapped.get("ojo_skill") or mapped.get("skill")
                        if name:
                            expanded.append(str(name))
                continue
        except Exception:
            pass
        expanded.append(item)

    raws: list[str] = []
    for item in expanded:
        raw = ""
        if isinstance(item, str):
            raw = item
        elif hasattr(item, "text"):
            try:
                raw = str(getattr(item, "text"))
            except Exception:
                raw = ""
        elif isinstance(item, dict):
            raw = str(
                item.get("skill")
                or item.get("matched_skill")
                or item.get("raw")
                or item.get("text")
                or item.get("prediction")
                or item.get("ojo_skill")
                or item.get("esco_skill")
                or item.get("preferred_label")
                or item.get("ojd_skill")
                or ""
            )
        elif isinstance(item, (list, tuple)):
            candidate = ""
            for part in item:
                if isinstance(part, str) and part.strip():
                    candidate = part.strip()
                    break
                if isinstance(part, (list, tuple)):
                    for sub in part:
                        if isinstance(sub, str) and sub.strip():
                            candidate = sub.strip()
                            break
                    if candidate:
                        break
            raw = candidate or (str(item[0]) if item else "")
        raw = raw.strip()
        if raw:
            raws.append(raw)
    # De-duplicate while preserving order.
    seen: set[str] = set()
    deduped: list[str] = []
    for raw in raws:
        if raw.lower() in seen:
            continue
        seen.add(raw.lower())
        deduped.append(raw)
    return deduped


def _ojd_worker_main() -> int:  # pragma: no cover - runs in separate venv
    """Persistent JSONL worker used when ojd lives in its own virtualenv."""
    # The ojd package writes progress (e.g. "Downloading taxonomy embeddings")
    # to stdout on import/init. The parent reads pure JSONL from stdout, so
    # route all incidental output to stderr and keep the real stdout for the
    # protocol responses only.
    real_stdout = sys.stdout
    sys.stdout = sys.stderr
    try:
        extractor = _load_ojd_extractor()
        if extractor is None:
            sys.stderr.write("ojd_daps_skills is not installed in this interpreter\n")
            sys.stderr.flush()
            return 2
        for line in sys.stdin:
            line = line.strip()
            if not line:
                continue
            try:
                payload = json.loads(line)
                text = str(payload.get("text") or "")
                raws = _ojd_raw_items(_ojd_extract_items(extractor, text))
                response = {"spans": [{"raw": raw, "type": "skill"} for raw in raws]}
            except Exception as exc:
                global _ojd_error_reported
                if not _ojd_error_reported:
                    _ojd_error_reported = True
                    print(f"JD parser: ojd_daps worker error: {exc}", file=sys.stderr, flush=True)
                response = {"spans": [], "error": str(exc)}
            real_stdout.write(json.dumps(response, ensure_ascii=False) + "\n")
            real_stdout.flush()
        return 0
    finally:
        sys.stdout = real_stdout


class OjdDapsEngine(Engine):
    """Optional ojd_daps_skills adapter.

    Uses the package in-process when installed. Otherwise, if
    ``JD_OJD_PYTHON`` points at a separate venv interpreter, talks to a
    persistent worker process so heavy ojd dependencies stay isolated.
    """

    def __init__(self, aliases: SkillAliases | None = None):
        super().__init__(name=ENGINE_OJD, available=False)
        self.aliases = aliases or ALIASES
        self._extractor = None
        self._proc = None
        try:  # pragma: no cover - optional dependency
            self._extractor = _load_ojd_extractor()
            if self._extractor is not None:
                # Smoke test in-process too: a missing NER model loads fine but
                # returns 0 spans for every job, so mark it unavailable instead
                # of looping silently.
                smoke_ready = False
                try:
                    smoke_ready = bool(
                        _ojd_raw_items(_ojd_extract_items(self._extractor, OJD_SMOKE_TEXT))
                    )
                except Exception as exc:
                    print(
                        f"JD parser: ojd_daps smoke test failed: {exc}",
                        file=sys.stderr,
                        flush=True,
                    )
                if smoke_ready:
                    self.available = True
                    return
                self._extractor = None
                print(
                    "JD parser: ojd_daps smoke test returned 0 spans; marking unavailable",
                    file=sys.stderr,
                    flush=True,
                )
        except Exception:
            self._extractor = None
        ojd_python = os.environ.get("JD_OJD_PYTHON")
        if ojd_python and Path(ojd_python).exists():
            try:  # pragma: no cover - needs separate venv
                self._proc = subprocess.Popen(
                    [ojd_python, str(Path(__file__).resolve()), "--ojd-worker"],
                    stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    text=True,
                    bufsize=1,
                    cwd=str(ROOT),
                )
                # Handshake so a broken worker does not look available.
                ready = False
                raw_line = ""
                data: Any = {}
                if self._proc.stdin and self._proc.stdout:
                    self._proc.stdin.write(json.dumps({"text": ""}) + "\n")
                    self._proc.stdin.flush()
                    if select.select([self._proc.stdout], [], [], 300)[0]:
                        raw_line = self._proc.stdout.readline().strip()
                        if raw_line:
                            try:
                                data = json.loads(raw_line)
                            except Exception:
                                data = {}
                        ready = (
                            isinstance(data, dict)
                            and "spans" in data
                            and not data.get("error")
                        )
                # Smoke test: ojd must extract non-zero skills on a known text,
                # otherwise it is silently useless (e.g. missing NER model).
                if ready:
                    smoke_ready = False
                    smoke_line = ""
                    smoke_data: Any = {}
                    try:
                        if self._proc.stdin and self._proc.stdout:
                            self._proc.stdin.write(
                                json.dumps({"text": OJD_SMOKE_TEXT}) + "\n"
                            )
                            self._proc.stdin.flush()
                            if select.select([self._proc.stdout], [], [], 300)[0]:
                                smoke_line = self._proc.stdout.readline().strip()
                                if smoke_line:
                                    try:
                                        smoke_data = json.loads(smoke_line)
                                    except Exception:
                                        smoke_data = {}
                            smoke_spans = (
                                smoke_data.get("spans")
                                if isinstance(smoke_data, dict)
                                else None
                            )
                            smoke_ready = (
                                isinstance(smoke_spans, list)
                                and len(smoke_spans) > 0
                                and not (
                                    isinstance(smoke_data, dict)
                                    and smoke_data.get("error")
                                )
                            )
                    except Exception as exc:
                        smoke_ready = False
                        print(
                            f"JD parser: ojd_daps smoke test failed: {exc}",
                            file=sys.stderr,
                            flush=True,
                        )
                    if not smoke_ready:
                        ready = False
                        details = [
                            "JD parser: ojd_daps smoke test returned 0 spans; marking unavailable"
                        ]
                        if smoke_line:
                            details.append(f"smoke response: {smoke_line[:500]}")
                        if isinstance(smoke_data, dict) and smoke_data.get("error"):
                            details.append(f"smoke error: {smoke_data.get('error')}")
                        print("\n".join(details), file=sys.stderr, flush=True)
                if ready:
                    atexit.register(self.close)
                    self.available = True
                else:
                    proc = self._proc
                    self.close()
                    err_tail = ""
                    try:
                        if proc is not None and proc.stderr is not None:
                            if select.select([proc.stderr], [], [], 2)[0]:
                                err_tail = proc.stderr.read()[-2000:].strip()
                            proc.stderr.close()
                    except Exception:
                        pass
                    details = ["JD parser: ojd_daps worker failed handshake"]
                    if raw_line:
                        details.append(f"worker response: {raw_line[:500]}")
                    if isinstance(data, dict) and data.get("error"):
                        details.append(f"worker error: {data.get('error')}")
                    if err_tail:
                        details.append("worker stderr:\n" + err_tail)
                    print("\n".join(details), file=sys.stderr, flush=True)
            except Exception as exc:
                self.close()
                self.available = False
                print(
                    f"JD parser: ojd_daps unavailable: {exc}",
                    file=sys.stderr,
                    flush=True,
                )
        else:
            print(
                "JD parser: ojd_daps unavailable (package not installed and JD_OJD_PYTHON not set)",
                file=sys.stderr,
                flush=True,
            )

    def close(self) -> None:  # pragma: no cover - cleanup
        proc = getattr(self, "_proc", None)
        if proc is None:
            return
        self._proc = None
        try:
            if proc.stdin:
                proc.stdin.close()
            proc.terminate()
        except Exception:
            pass

    def _extract_raw(self, text: str) -> list[str]:
        if self._extractor is not None:
            return _ojd_raw_items(_ojd_extract_items(self._extractor, text))
        proc = self._proc
        if proc is None or proc.stdin is None or proc.stdout is None:
            return []
        try:
            proc.stdin.write(json.dumps({"text": text}, ensure_ascii=False) + "\n")
            proc.stdin.flush()
            line = proc.stdout.readline()
            if not line:
                self.close()
                self.available = False
                return []
            data = json.loads(line)
            if isinstance(data, dict):
                err = data.get("error")
                if err:
                    global _ojd_error_reported
                    if not _ojd_error_reported:
                        _ojd_error_reported = True
                        print(
                            f"JD parser: ojd_daps worker error: {err}",
                            file=sys.stderr, flush=True,
                        )
            return [str(span.get("raw") or "") for span in data.get("spans") or [] if span.get("raw")]
        except Exception:
            self.close()
            self.available = False
            return []

    def extract(self, text: str) -> list[SkillSpan]:  # pragma: no cover - needs dependency
        if not self.available or not text:
            return []
        spans: list[SkillSpan] = []
        for raw in self._extract_raw(text):
            raw = raw.strip()
            if not raw:
                continue
            canonical = self.aliases.canonical(raw)
            if not canonical:
                continue
            pos = text.lower().find(raw.lower())
            spans.append(
                SkillSpan(
                    canonical=canonical,
                    raw=raw,
                    engine=self.name,
                    start=max(pos, 0),
                    end=max(pos, 0) + len(raw),
                    type=self.aliases.skill_type(canonical),
                )
            )
        return spans


def _external_spans(items: Iterable[Any], engine: str, text: str, aliases: SkillAliases = ALIASES) -> list[SkillSpan]:
    """Normalize precomputed spans from a separate-venv engine JSON output."""
    spans: list[SkillSpan] = []
    lower_text = (text or "").lower()
    for item in items or []:
        if isinstance(item, str):
            raw = item.strip()
            kind = "skill"
        elif isinstance(item, dict):
            raw = str(item.get("raw") or item.get("text") or item.get("skill") or item.get("matched_skill") or "").strip()
            kind = str(item.get("type") or item.get("label") or "skill").lower()
        else:
            continue
        if not raw:
            continue
        canonical = aliases.canonical(str(item.get("canonical") if isinstance(item, dict) and item.get("canonical") else raw))
        if not canonical:
            continue
        pos = lower_text.find(raw.lower())
        spans.append(
            SkillSpan(
                canonical=canonical,
                raw=raw,
                engine=engine,
                start=max(pos, 0),
                end=max(pos, 0) + len(raw),
                type="domain" if "domain" in kind else aliases.skill_type(canonical),
            )
        )
    return spans


def _vote(
    section_text: str,
    engine_spans: dict[str, list[SkillSpan]],
    aliases: SkillAliases = ALIASES,
) -> list[ExtractedSkill]:
    """Apply the 2-of-3 / PhraseMatcher / verbatim rules to skill spans."""
    grouped: dict[str, dict[str, Any]] = {}
    lower_section = (section_text or "").lower()
    for engine, spans in engine_spans.items():
        for span in spans:
            canonical = aliases.canonical(span.canonical or span.raw)
            if not canonical:
                continue
            entry = grouped.setdefault(
                canonical,
                {"raw": span.raw, "engines": set(), "type": span.type or aliases.skill_type(canonical)},
            )
            if engine not in entry["engines"]:
                entry["engines"].add(engine)
                # Prefer the longest raw span as the display evidence.
                if len(span.raw or "") > len(entry["raw"] or ""):
                    entry["raw"] = span.raw

    out: list[ExtractedSkill] = []
    for canonical, entry in grouped.items():
        engines: set[str] = entry["engines"]
        votes = len(engines)
        raw = str(entry["raw"] or canonical)
        if votes >= 3:
            confidence = 1.0
        elif votes == 2:
            confidence = 0.85
        elif ENGINE_PHRASE in engines:
            # Known hard tool/acronym from the phrase matcher.
            confidence = 0.70
        else:
            # Single GLiNER or ojd_daps hit: keep only if the exact span is
            # printed verbatim in this section.
            if raw and raw.lower() in lower_section:
                confidence = 0.55
            else:
                continue
        out.append(
            ExtractedSkill(
                canonical=canonical,
                raw=raw,
                confidence=confidence,
                votes=votes,
                type=entry["type"] or aliases.skill_type(canonical),
                engines=tuple(sorted(engines)),
            )
        )
    out.sort(key=lambda item: (-item.votes, -item.confidence, item.canonical.lower()))
    return out


class ThreeEngineJDParser:
    """Runs all available engines over requirement sections and reconciles."""

    def __init__(
        self,
        aliases: SkillAliases | None = None,
        engines: list[Engine] | None = None,
        use_optional_engines: bool = True,
    ):
        self.aliases = aliases or ALIASES
        if engines is not None:
            self.engines = engines
        else:
            self.engines = [PhraseMatcherEngine(self.aliases)]
            if use_optional_engines:
                self.engines.extend([GlinerEngine(self.aliases), OjdDapsEngine(self.aliases)])
        self.phrase_engine = next(
            (engine for engine in self.engines if engine.name == ENGINE_PHRASE),
            PhraseMatcherEngine(self.aliases),
        )
        if self.phrase_engine not in self.engines:
            self.engines.append(self.phrase_engine)
        self.engine_span_counts: dict[str, int] = {name: 0 for name in ALL_ENGINES}
        self.engine_accepted_counts: dict[str, int] = {name: 0 for name in ALL_ENGINES}
        self.max_neural_jobs = _configured_max_neural_jobs()
        self.neural_jobs_run = 0

    @property
    def engines_run(self) -> list[str]:
        enabled = [engine.name for engine in self.engines if engine.available]
        return [name for name in ALL_ENGINES if name in enabled]

    @property
    def neural_available(self) -> bool:
        return any(
            engine.available and engine.name in (ENGINE_GLINER, ENGINE_OJD)
            for engine in self.engines
        )

    def neural_budget_remaining(self) -> bool:
        if not self.neural_available:
            return False
        return self.max_neural_jobs <= 0 or self.neural_jobs_run < self.max_neural_jobs

    def _begin_parse_engines(self) -> list[str]:
        """Pick the engines for one job and consume neural budget when used."""
        if self.neural_budget_remaining():
            self.neural_jobs_run += 1
            enabled = [engine.name for engine in self.engines if engine.available]
            return [name for name in ALL_ENGINES if name in enabled]
        return [ENGINE_PHRASE] if self.phrase_engine.available else []

    def _extract_section(
        self,
        section_text: str,
        external: dict[str, list[Any]] | None = None,
        active_engines: list[str] | None = None,
    ) -> list[ExtractedSkill]:
        if not section_text:
            return []
        allowed = set(active_engines) if active_engines is not None else None
        engine_spans: dict[str, list[SkillSpan]] = {}
        for engine in self.engines:
            if not engine.available:
                continue
            if allowed is not None and engine.name not in allowed:
                continue
            try:
                spans = engine.extract(section_text)
            except Exception:
                spans = []
            if spans:
                engine_spans[engine.name] = spans
                self.engine_span_counts[engine.name] = self.engine_span_counts.get(engine.name, 0) + len(spans)
        for engine_name, items in (external or {}).items():
            if allowed is not None and engine_name not in allowed:
                continue
            if items:
                ext_spans = _external_spans(items, engine_name, section_text, self.aliases)
                engine_spans[engine_name] = ext_spans
                self.engine_span_counts[engine_name] = self.engine_span_counts.get(engine_name, 0) + len(ext_spans)
        if not engine_spans:
            # External JSON can supply GLiNER/ojd when local packages are absent.
            phrase_spans = self.phrase_engine.extract(section_text)
            engine_spans.setdefault(self.phrase_engine.name, phrase_spans)
            self.engine_span_counts[self.phrase_engine.name] = (
                self.engine_span_counts.get(self.phrase_engine.name, 0) + len(phrase_spans)
            )
        voted = _vote(section_text, engine_spans, self.aliases)
        for item in voted:
            for engine_name in item.engines:
                self.engine_accepted_counts[engine_name] = self.engine_accepted_counts.get(engine_name, 0) + 1
        return voted

    def parse(
        self,
        raw_description: str,
        *,
        title: str = "",
        company: str = "",
        apply_url: str = "",
        source_name: str | None = None,
        remote: bool | None = None,
        existing_work_mode: str | None = None,
        posted_at: str | None = None,
        sections: dict[str, Any] | None = None,
        clean_text: str | None = None,
        description_hash: str | None = None,
        is_truncated: bool | None = None,
        external_engines: dict[str, dict[str, list[Any]]] | None = None,
        now: date | datetime | None = None,
    ) -> dict[str, Any]:
        cleaned = jd_cleaner.clean_description(raw_description)
        text = clean_text if clean_text is not None else cleaned["text"]
        sec = sections if sections is not None else cleaned["sections"]
        desc_hash = description_hash or cleaned["description_hash"] or hashlib.sha256(text.encode("utf-8")).hexdigest()
        truncated = bool(is_truncated if is_truncated is not None else cleaned["is_truncated"])

        required_lines = list(sec.get("requirements") or [])
        preferred_lines = list(sec.get("preferred") or [])
        # Unheaded postings have no explicit sections. Treat the overview as
        # implicit requirements so the parser still produces usable data.
        if not required_lines and not preferred_lines:
            overview = str(sec.get("overview") or "")
            required_lines = [line.strip() for line in overview.split("\n") if line.strip()]
        required_text = "\n".join(required_lines)
        preferred_text = "\n".join(preferred_lines)

        ext_required = (external_engines or {}).get("required") or {}
        ext_preferred = (external_engines or {}).get("preferred") or {}
        active_engines = self._begin_parse_engines()
        required = self._extract_section(required_text, ext_required, active_engines)
        preferred = self._extract_section(preferred_text, ext_preferred, active_engines)

        # Preferred-only skills must not be promoted to required.
        required_names = {item.canonical for item in required}
        preferred = [item for item in preferred if item.canonical not in required_names]

        # If requirements is missing but preferred is present, still try the
        # overview as a fallback for required extraction.
        if not required and not required_text and preferred:
            overview = str(sec.get("overview") or "")
            if overview:
                required = self._extract_section(overview, ext_required, active_engines)
                required_names = {item.canonical for item in required}
                preferred = [item for item in preferred if item.canonical not in required_names]

        all_detail = required + preferred
        # Pass through the strongest reconciled vote score (0.55 / 0.70 /
        # 0.85 / 1.0). Averaging mixed votes capped rows below the real score.
        parse_confidence = max((item.confidence for item in all_detail), default=0.0)

        if len(text) > 200 and not required:
            parse_status = "unparsed"
        elif not required and not preferred:
            parse_status = "partial" if text else "unparsed"
        elif truncated or not (sec.get("requirements") or sec.get("responsibilities")):
            parse_status = "partial"
        elif parse_confidence < 0.65:
            parse_status = "partial"
        else:
            parse_status = "parsed"

        min_years = _extract_min_years(required_text, text)
        education = _extract_education(required_text)
        certifications = _extract_certifications(required_text + "\n" + preferred_text)
        work_mode = _detect_work_mode(text, remote, existing_work_mode)
        visa = _detect_visa_sponsorship(text)
        domain_tags = sorted(
            {
                item.canonical
                for item in all_detail
                if item.type == "domain" or self.aliases.skill_type(item.canonical) == "domain"
            }
            | extract_domain_tags(title, str(sec.get("overview") or ""), required_text),
            key=str.lower,
        )

        freshness_days = _freshness_days(posted_at, now)
        detail = [
            {
                "canonical": item.canonical,
                "raw": item.raw,
                "confidence": item.confidence,
                "votes": item.votes,
                "type": item.type,
                "engines": list(item.engines),
                "requirement": group,
            }
            for group, items in (("required", required), ("preferred", preferred))
            for item in items
        ]

        result: dict[str, Any] = {
            "description_hash": desc_hash,
            "parse_status": parse_status,
            "parse_confidence": parse_confidence,
            "parser_engines_run": active_engines,
            "requirements_required": [item.__dict__ for item in required],
            "requirements_preferred": [item.__dict__ for item in preferred],
            "min_years_exp": min_years,
            "education_required": education,
            "certifications": certifications,
            "work_mode": work_mode,
            "visa_sponsorship": visa,
            "sections": sec,
            "sections_json": json.dumps(sec, ensure_ascii=False, separators=(",", ":")),
            "requirements_detail_json": json.dumps(detail, ensure_ascii=False, separators=(",", ":")),
            "required_skills_json": json.dumps([item.canonical for item in required], ensure_ascii=False),
            "preferred_skills_json": json.dumps([item.canonical for item in preferred], ensure_ascii=False),
            "domain_tags_json": json.dumps(domain_tags, ensure_ascii=False),
            "freshness_days": freshness_days,
            "is_truncated": truncated,
            "source_name": jd_cleaner.derive_source_name(apply_url, source_name),
        }
        return result


def _extract_min_years(required_text: str, full_text: str) -> int | None:
    text = "\n".join([required_text or "", full_text or ""])
    values: list[int] = []
    for match in re.finditer(r"(?i)(\d{1,2})\s*\+?\s*(?:to\s*\d{1,2}\s*)?years?", text):
        value = int(match.group(1))
        if 1 <= value <= 40:
            values.append(value)
    return min(values) if values else None


def _extract_education(text: str) -> str | None:
    lower = (text or "").lower()
    if re.search(r"\bph\.?\s?d\b|\bdoctorate\b", lower):
        return "PhD"
    if re.search(r"\bmaster'?s?\b|\bmba\b|\bmsc\b|\bma\b", lower):
        return "Master's"
    if re.search(r"\bbachelor'?s?\b|\bdegree\b|\bbsc\b|\bba\b", lower):
        return "Bachelor's"
    return None


def _extract_certifications(text: str) -> list[str]:
    known = [
        "AWS Certified", "Azure Certified", "Google Cloud Certified", "PMP", "PRINCE2",
        "CFA", "CPA", "ACCA", "CIMA", "FRM", "CISSP", "CISA", "CISM", "ITIL",
        "SAP Certified", "Snowflake Certified", "Databricks Certified", "Scrum Master",
    ]
    lower = (text or "").lower()
    found = [cert for cert in known if cert.lower() in lower]
    if re.search(r"\bcertif(?:ied|ication|ications)\b", lower) and not found:
        found.append("Professional certification")
    return found


def _detect_work_mode(text: str, remote: bool | None, existing: str | None) -> str:
    lower = (text or "").lower()
    if re.search(r"\bhybrid\b", lower):
        return "hybrid"
    if re.search(
        r"\b(fully remote|remote position|remote role|work from home|remote work|remote-first|telecommute)\b",
        lower,
    ):
        return "remote"
    if re.search(r"\b(on[- ]?site|onsite|in[- ]office|in person)\b", lower):
        return "on_site"
    if existing:
        value = existing.strip().lower().replace("-", "_").replace(" ", "_")
        if value in {"remote", "hybrid", "on_site", "onsite"}:
            return "on_site" if value == "onsite" else value
    if remote:
        return "remote"
    if re.search(r"\bremote\b", lower):
        return "remote"
    return "unknown"


def _detect_visa_sponsorship(text: str) -> str:
    lower = (text or "").lower()
    no_patterns = [
        r"no\s+(?:visa\s+)?sponsorship", r"not\s+provide\s+(?:visa\s+)?sponsorship",
        r"unable\s+to\s+sponsor", r"cannot\s+sponsor", r"can\s+not\s+sponsor",
        r"will\s+not\s+sponsor", r"does\s+not\s+offer\s+(?:visa\s+)?sponsorship",
        r"without\s+(?:visa\s+)?sponsorship", r"sponsorship\s+(?:is\s+)?not\s+available",
        r"sponsorship\s*[:=-]\s*no\b", r"must\s+have\s+(?:existing\s+)?work\s+authori[sz]ation",
    ]
    if any(re.search(pattern, lower) for pattern in no_patterns):
        return "no"
    yes_patterns = [
        r"visa\s+sponsorship", r"sponsor(?:ship)?\s+(?:is\s+)?(?:available|provided|offered)",
        r"will\s+sponsor", r"can\s+sponsor", r"sponsorship\s*[:=-]\s*yes\b",
        r"provide\s+(?:visa\s+)?sponsorship", r"offer\s+(?:visa\s+)?sponsorship",
    ]
    if any(re.search(pattern, lower) for pattern in yes_patterns):
        return "yes"
    return "unknown"


def _parse_date(value: Any) -> date | None:
    if isinstance(value, datetime):
        return value.date()
    if isinstance(value, date):
        return value
    if not value:
        return None
    text = str(value).strip()
    if not text:
        return None
    for parser in (
        lambda s: datetime.fromisoformat(s.replace("Z", "+00:00")).date(),
        lambda s: datetime.strptime(s[:10], "%Y-%m-%d").date(),
    ):
        try:
            return parser(text)
        except Exception:
            continue
    return None


def _freshness_days(posted_at: Any, now: date | datetime | None = None) -> int:
    posted = _parse_date(posted_at)
    if posted is None:
        return 0
    today = now.date() if isinstance(now, datetime) else (now or datetime.now(timezone.utc).date())
    return max((today - posted).days, 0)


def cache_key(
    description_hash: str,
    parser: ThreeEngineJDParser,
    engines_run: list[str] | None = None,
) -> str:
    """Scope a description hash to parser version, lexicon, model and engines.

    Old phrase-only entries must not be reused after engines, models or the
    skill alias file change.
    """
    engines = "+".join(engines_run if engines_run is not None else parser.engines_run) or ENGINE_PHRASE
    aliases_hash = getattr(parser.aliases, "content_hash", "missing")
    gliner_model, _ = _configured_gliner_model()
    ojd_taxonomy = (os.environ.get("JD_OJD_TAXONOMY") or "esco").strip() or "esco"
    return (
        f"{description_hash}|v{PARSER_VERSION}|a{aliases_hash}|"
        f"e{engines}|g{gliner_model}|t{ojd_taxonomy}"
    )


def parse_record(
    record: dict[str, Any],
    parser: ThreeEngineJDParser | None = None,
    *,
    cache: dict[str, dict[str, Any]] | None = None,
    now: date | datetime | None = None,
    external_engines: dict[str, dict[str, list[Any]]] | None = None,
) -> dict[str, Any]:
    """Return the JD fields for one record, reusing a description-hash cache."""
    parser = parser or ThreeEngineJDParser(use_optional_engines=False)
    raw = record.get("description_text") or record.get("description") or ""
    cleaned = jd_cleaner.clean_description(raw)
    desc_hash = cleaned["description_hash"]
    source_name = jd_cleaner.derive_source_name(
        record.get("apply_url") or record.get("job_url") or record.get("url") or record.get("source_url"),
        record.get("source_name") or record.get("source"),
    )
    def _reuse(cached_entry: dict[str, Any]) -> dict[str, Any]:
        out = dict(cached_entry)
        out["description_hash"] = desc_hash
        out["source_name"] = source_name
        # Freshness is relative to today, even for a cached parse.
        if record.get("posted_at"):
            out["freshness_days"] = _freshness_days(record.get("posted_at"), now)
        return out

    # First try a cache entry from the full available engine set.
    full_key = cache_key(desc_hash, parser)
    cached = (cache or {}).get(full_key)
    if cached:
        return _reuse(cached)

    # If the neural budget is spent (or neural engines are unavailable), a
    # phrase-only cache entry is good enough for this run. Otherwise re-parse
    # so phrase-only entries get upgraded to the full engine set.
    if not parser.neural_budget_remaining():
        phrase_cached = (cache or {}).get(cache_key(desc_hash, parser, [ENGINE_PHRASE]))
        if phrase_cached:
            return _reuse(phrase_cached)

    parsed = parser.parse(
        raw,
        title=str(record.get("title") or ""),
        company=str(record.get("company") or ""),
        apply_url=str(
            record.get("apply_url") or record.get("job_url") or record.get("url") or record.get("source_url") or ""
        ),
        source_name=source_name,
        remote=record.get("remote"),
        existing_work_mode=record.get("work_mode"),
        posted_at=record.get("posted_at"),
        sections=cleaned["sections"],
        clean_text=cleaned["text"],
        description_hash=desc_hash,
        is_truncated=cleaned["is_truncated"],
        external_engines=external_engines,
        now=now,
    )
    if cache is not None:
        actual_key = cache_key(desc_hash, parser, parsed.get("parser_engines_run") or [])
        cache[actual_key] = {
            k: v for k, v in parsed.items()
            if k not in {
                "source_name", "freshness_days", "sections",
                "requirements_required", "requirements_preferred",
            }
        }
    return parsed


def _json_payload(
    record: dict[str, Any],
    parser: ThreeEngineJDParser | None = None,
    cache: dict[str, dict[str, Any]] | None = None,
    now: date | datetime | None = None,
) -> dict[str, Any]:
    """Flatten parse_record output to the Parquet/edge-shard field names."""
    parsed = parse_record(record, parser=parser, cache=cache, now=now)
    out = dict(record)
    out.update(
        {
            "description_hash": parsed["description_hash"],
            "parse_status": parsed["parse_status"],
            "parse_confidence": parsed["parse_confidence"],
            "min_years_exp": parsed["min_years_exp"],
            "education_required": parsed["education_required"],
            "certifications": parsed["certifications"],
            "work_mode": parsed["work_mode"],
            "visa_sponsorship": parsed["visa_sponsorship"],
            "sections_json": parsed["sections_json"],
            "requirements_detail_json": parsed["requirements_detail_json"],
            "required_skills_json": parsed["required_skills_json"],
            "preferred_skills_json": parsed["preferred_skills_json"],
            "domain_tags_json": parsed["domain_tags_json"],
            "freshness_days": parsed["freshness_days"],
            "is_truncated": parsed["is_truncated"],
            "source_name": parsed["source_name"],
            "parser_engines_run": parsed["parser_engines_run"],
        }
    )
    return out


CACHE_DROP_KEYS = ("sections", "requirements_required", "requirements_preferred")


def _compact_cache_entry(entry: Any) -> Any:
    if not isinstance(entry, dict):
        return entry
    for key in CACHE_DROP_KEYS:
        entry.pop(key, None)
    return entry


def _iter_json_object_items(path: Path, chunk_chars: int = 1 << 20):
    """Yield (key, value) pairs from a top-level JSON object without loading it all."""
    decoder = json.JSONDecoder()
    with path.open("r", encoding="utf-8") as fh:
        buf = ""
        pos = 0
        eof = False

        def ensure(min_chars: int = 1) -> None:
            nonlocal buf, pos, eof
            while len(buf) - pos < min_chars and not eof:
                if pos > chunk_chars:
                    buf = buf[pos:]
                    pos = 0
                chunk = fh.read(chunk_chars)
                if chunk:
                    buf += chunk
                else:
                    eof = True

        def skip_ws() -> None:
            nonlocal pos
            while True:
                ensure(1)
                while pos < len(buf) and buf[pos] in " \t\r\n":
                    pos += 1
                if pos < len(buf) or eof:
                    return

        def decode_next() -> Any:
            nonlocal buf, pos, eof
            while True:
                ensure(1)
                try:
                    obj, end = decoder.raw_decode(buf, pos)
                    pos = end
                    return obj
                except json.JSONDecodeError:
                    if eof:
                        raise
                    buf = buf[pos:]
                    pos = 0
                    chunk = fh.read(chunk_chars)
                    if chunk:
                        buf += chunk
                    else:
                        eof = True

        skip_ws()
        ensure(1)
        if pos >= len(buf):
            return
        if buf[pos] != "{":
            raise ValueError("cache file is not a JSON object")
        pos += 1
        while True:
            skip_ws()
            ensure(1)
            if pos >= len(buf):
                return
            ch = buf[pos]
            if ch == "}":
                return
            if ch == ",":
                pos += 1
                continue
            key = decode_next()
            if not isinstance(key, str):
                raise ValueError("cache key is not a string")
            skip_ws()
            ensure(1)
            if pos >= len(buf) or buf[pos] != ":":
                raise ValueError("cache entry has no value")
            pos += 1
            skip_ws()
            value = decode_next()
            yield key, value


_CACHE_COMMIT_EVERY = 1000
_CACHE_SCHEMA = (
    "CREATE TABLE IF NOT EXISTS jd_cache ("
    "key TEXT PRIMARY KEY, "
    "value TEXT NOT NULL, "
    "updated_at REAL NOT NULL)"
)


def _glob_escape(text: str) -> str:
    return text.replace("[", "[[]").replace("*", "[*]").replace("?", "[?]")


def _open_cache_conn(path: Path | None) -> sqlite3.Connection:
    conn = sqlite3.connect(str(path) if path else ":memory:", timeout=30.0)
    conn.execute("PRAGMA journal_mode=TRUNCATE")
    conn.execute("PRAGMA synchronous=NORMAL")
    conn.execute("PRAGMA cache_size=-16000")
    conn.execute(_CACHE_SCHEMA)
    conn.commit()
    return conn


def _insert_cache_rows(conn: sqlite3.Connection, items, *, compact: bool, log=None) -> int:
    imported = 0
    now = time.time()
    for key, entry in items:
        if not isinstance(entry, dict):
            continue
        if compact:
            entry = _compact_cache_entry(entry)
        payload = json.dumps(entry, ensure_ascii=False, default=str, separators=(",", ":"))
        conn.execute(
            "INSERT INTO jd_cache(key, value, updated_at) VALUES (?, ?, ?) "
            "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
            (key, payload, now),
        )
        imported += 1
        if log is not None and imported % 20000 == 0:
            log(f"JD cache importing: entries={imported}")
    return imported


def _looks_like_json_object(path: Path) -> bool:
    try:
        with path.open("rb") as fh:
            head = fh.read(64).lstrip()
        return head.startswith(b"{")
    except Exception:
        return False


def _import_json_cache(src: Path, dest: Path, *, compact: bool, log=None) -> bool:
    """Import a legacy JSON cache into a SQLite file at dest, then remove src."""
    tmp = dest.with_name(dest.name + ".migrating")
    conn = None
    try:
        if tmp.exists():
            tmp.unlink()
        dest.parent.mkdir(parents=True, exist_ok=True)
        conn = _open_cache_conn(tmp)
        imported = _insert_cache_rows(
            conn, _iter_json_object_items(src), compact=compact, log=log
        )
        conn.commit()
        conn.close()
        conn = None
        same_file = src.resolve() == dest.resolve()
        os.replace(tmp, dest)
        if not same_file:
            src.unlink()
        if log is not None:
            log(f"JD cache migrated: entries={imported} source={src.name}")
        return True
    except Exception as exc:
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
        try:
            if tmp.exists():
                tmp.unlink()
        except Exception:
            pass
        if log is not None:
            log(f"JD cache migration failed: {exc}")
        return False


class SQLiteJDCache:
    """Disk-backed description-hash cache stored in a single SQLite file.

    Only the small SQLite page buffer stays in RAM, so the cache size does not
    increase the runner RSS. Supports the dict-like calls used by
    ``parse_record`` (``get``, ``__getitem__``, ``__setitem__``, ``len``).
    """

    def __init__(self, path: str | Path | None, *, compact: bool = True, log=None):
        self.path = Path(path) if path else None
        self.compact = compact
        self.log = log
        self._pending = 0
        self._conn: sqlite3.Connection | None = _open_cache_conn(self.path)

    def _require_conn(self) -> sqlite3.Connection:
        if self._conn is None:
            raise RuntimeError("JD cache is closed")
        return self._conn

    def get(self, key: str, default: Any = None) -> Any:
        row = self._require_conn().execute(
            "SELECT value FROM jd_cache WHERE key = ?", (key,)
        ).fetchone()
        if row is None:
            return default
        try:
            return json.loads(row[0])
        except Exception:
            return default

    def __getitem__(self, key: str) -> Any:
        missing = object()
        value = self.get(key, missing)
        if value is missing:
            raise KeyError(key)
        return value

    def __contains__(self, key: str) -> bool:
        row = self._require_conn().execute(
            "SELECT 1 FROM jd_cache WHERE key = ? LIMIT 1", (key,)
        ).fetchone()
        return row is not None

    def __len__(self) -> int:
        return int(
            self._require_conn().execute("SELECT COUNT(*) FROM jd_cache").fetchone()[0]
        )

    def __bool__(self) -> bool:
        return True

    def _prune_phrase_duplicate(self, key: str) -> None:
        # When a full-engine entry is stored, drop the phrase-only entry for
        # the same description so the cache does not keep two copies.
        if "|e" + ENGINE_PHRASE + "|" in key or "|" not in key:
            return
        desc_prefix = key.split("|", 1)[0]
        pattern = f"{_glob_escape(desc_prefix)}|*|e{_glob_escape(ENGINE_PHRASE)}|*"
        self._require_conn().execute("DELETE FROM jd_cache WHERE key GLOB ?", (pattern,))

    def __setitem__(self, key: str, entry: Any) -> None:
        conn = self._require_conn()
        if isinstance(entry, dict):
            entry = {k: v for k, v in entry.items() if k not in CACHE_DROP_KEYS}
        payload = json.dumps(entry, ensure_ascii=False, default=str, separators=(",", ":"))
        conn.execute(
            "INSERT INTO jd_cache(key, value, updated_at) VALUES (?, ?, ?) "
            "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
            (key, payload, time.time()),
        )
        self._prune_phrase_duplicate(key)
        self._pending += 1
        if self._pending >= _CACHE_COMMIT_EVERY:
            self.commit()

    def commit(self) -> None:
        if self._conn is None:
            return
        self._conn.commit()
        self._pending = 0

    def prune_stale(self) -> int:
        """Delete entries from older parser versions that can never be reused."""
        cur = self._require_conn().execute(
            "DELETE FROM jd_cache WHERE key NOT LIKE ?",
            (f"%|v{PARSER_VERSION}|%",),
        )
        deleted = int(cur.rowcount or 0)
        self.commit()
        return deleted

    def close(self) -> None:
        if self._conn is None:
            return
        try:
            self._conn.commit()
        finally:
            self._conn.close()
            self._conn = None
            self._pending = 0

    # The sync pipeline called cache.clear() only to release RAM. Close the
    # handle instead of deleting rows, so the cache file stays intact.
    def clear(self) -> None:
        self.close()

    def __enter__(self) -> "SQLiteJDCache":
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        self.close()


def load_cache(
    path: str | Path | None,
    *,
    compact: bool = False,
    log=None,
) -> SQLiteJDCache:
    if not path:
        return SQLiteJDCache(None, compact=compact, log=log)
    p = Path(path)
    try:
        p.parent.mkdir(parents=True, exist_ok=True)
        if p.exists() and p.is_file() and _looks_like_json_object(p):
            _import_json_cache(p, p, compact=compact, log=log)
        sibling = p.with_suffix(".json") if p.suffix.lower() != ".json" else None
        if (
            sibling is not None
            and not p.exists()
            and sibling.exists()
            and sibling.is_file()
            and _looks_like_json_object(sibling)
        ):
            _import_json_cache(sibling, p, compact=compact, log=log)
    except Exception as exc:
        if log is not None:
            log(f"JD cache migration check failed: {exc}")
    try:
        cache = SQLiteJDCache(p, compact=compact, log=log)
    except Exception as exc:
        if log is not None:
            log(f"JD cache open failed: {exc}; using memory-only cache")
        return SQLiteJDCache(None, compact=compact, log=log)
    try:
        deleted = cache.prune_stale()
        if log is not None:
            log(f"JD cache ready: entries={len(cache)} pruned_stale={deleted}")
    except Exception as exc:
        if log is not None:
            log(f"JD cache prune failed: {exc}")
    return cache


def save_cache(path: str | Path | None, cache: Any) -> None:
    if cache is None:
        return
    if isinstance(cache, SQLiteJDCache):
        cache.commit()
        return
    if not path:
        return
    p = Path(path)
    p.parent.mkdir(parents=True, exist_ok=True)
    target = SQLiteJDCache(p, compact=False)
    try:
        for key, entry in cache.items():
            target[key] = entry
        target.commit()
    finally:
        target.close()


def main(argv: list[str] | None = None) -> int:  # pragma: no cover - CLI helper
    ap = argparse.ArgumentParser(description="Parse job descriptions with the 3-engine reconciler.")
    ap.add_argument("--input", required=True, help="JSONL file of job records")
    ap.add_argument("--output", required=True, help="JSONL file for parsed records")
    ap.add_argument("--cache", default=None, help="Description-hash cache JSON")
    ap.add_argument("--no-optional-engines", action="store_true")
    args = ap.parse_args(argv)
    parser = ThreeEngineJDParser(use_optional_engines=not args.no_optional_engines)
    cache = load_cache(args.cache)
    Path(args.output).parent.mkdir(parents=True, exist_ok=True)
    with Path(args.input).open(encoding="utf-8") as src, Path(args.output).open("w", encoding="utf-8") as dst:
        for line in src:
            line = line.strip()
            if not line:
                continue
            record = json.loads(line)
            dst.write(
                json.dumps(
                    _json_payload(record, parser=parser, cache=cache),
                    default=str,
                    ensure_ascii=False,
                )
                + "\n"
            )
    print(
        f"JD parser: engines_run={parser.engines_run} "
        f"neural_jobs_run={parser.neural_jobs_run}/{parser.max_neural_jobs} "
        f"spans={parser.engine_span_counts} accepted={parser.engine_accepted_counts}",
        file=sys.stderr,
        flush=True,
    )
    save_cache(args.cache, cache)
    close = getattr(cache, "close", None)
    if close is not None:
        close()
    return 0


def _ojd_smoke_test() -> int:  # pragma: no cover - manual/CI smoke test
    """Run ojd_daps on the smoke text and report span count."""
    extractor = _load_ojd_extractor()
    if extractor is None:
        print("ojd_daps unavailable: extractor failed to load", file=sys.stderr, flush=True)
        return 1
    try:
        raws = _ojd_raw_items(_ojd_extract_items(extractor, OJD_SMOKE_TEXT))
    except Exception as exc:
        print(f"ojd_daps smoke test error: {exc}", file=sys.stderr, flush=True)
        return 1
    print(json.dumps({"spans": raws}, ensure_ascii=False))
    if not raws:
        print("ojd_daps smoke test returned 0 spans", file=sys.stderr, flush=True)
        return 1
    return 0


if __name__ == "__main__":  # pragma: no cover
    if "--ojd-worker" in sys.argv:
        raise SystemExit(_ojd_worker_main())
    if "--ojd-smoke-test" in sys.argv:
        raise SystemExit(_ojd_smoke_test())
    raise SystemExit(main())
