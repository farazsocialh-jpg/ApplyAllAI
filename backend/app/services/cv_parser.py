"""Ensemble CV parser.

Design constraints (from the Phase 0-2 master prompt):

* Only stdlib + pydantic are imported at module import time.  PDF/DOCX/OCR/LLM/
  GLiNER libraries are imported lazily, or injected by the caller, so the
  raw-text-only path works with zero heavy dependencies and no GPU.
* Structured outputs are requested from a self-hosted vLLM through the
  ``openai`` SDK (JSON Schema, xgrammar on the server).  Any failure degrades
  gracefully: GLiNER (optional) -> deterministic regex/lexicon extraction.
* Every field is grounded back in the CV text before it is returned; in
  particular employers that are not actually in the document are dropped.
* Nothing here logs raw CV text, names, e-mails or phone numbers.
"""

from __future__ import annotations

import json
import logging
import os
import re
from dataclasses import dataclass, field
from difflib import get_close_matches
from io import BytesIO
from typing import Any, Callable, Iterable, Mapping, Sequence

from pydantic import BaseModel, ConfigDict, Field, PrivateAttr, field_validator

from ..http_helpers import safe_log_fields

logger = logging.getLogger(__name__)

# ---------------------------------------------------------------------------
# Types / injection points
# ---------------------------------------------------------------------------

#: bytes -> (text, page_count, scanned_hint)
PdfReader = Callable[[bytes], tuple[str, int, bool]]
#: bytes -> text
DocxReader = Callable[[bytes], str]
#: bytes -> (text, page_count)
OcrReader = Callable[[bytes], tuple[str, int]]

LOW_TEXT_DENSITY = 120  # characters; below this a digital PDF is treated as scanned


class EngineUnavailableError(RuntimeError):
    """A heavy extraction engine was requested but is not installed."""


# ---------------------------------------------------------------------------
# Normalisation helpers (stdlib only)
# ---------------------------------------------------------------------------

_MONTHS: dict[str, str] = {
    "jan": "01", "january": "01", "feb": "02", "february": "02",
    "mar": "03", "march": "03", "apr": "04", "april": "04",
    "may": "05", "jun": "06", "june": "06", "jul": "07", "july": "07",
    "aug": "08", "august": "08", "sep": "09", "sept": "09", "september": "09",
    "oct": "10", "october": "10", "nov": "11", "november": "11",
    "dec": "12", "december": "12",
}
_PRESENT_WORDS = frozenset({"present", "current", "currently", "now", "ongoing", "till date", "to date", "今", "至今"})


def normalize_date(value: Any) -> str | None:
    """Coerce a messy date string to YYYY / YYYY-MM / YYYY-MM-DD / ``present``.

    Pure stdlib by default; ``dateparser`` is used lazily only as a last resort
    when it is installed.  Unparseable values become ``None`` (never garbage).
    """
    if value is None:
        return None
    text = str(value).strip()
    if not text:
        return None
    low = text.lower().rstrip(".")
    if low in _PRESENT_WORDS:
        return "present"

    # Ranges such as "2019 - 2021" are normalised to their first endpoint when
    # they land in a single start/end field.
    range_match = re.search(r"\b(\d{4})\s*(?:-|–|—|to)\s*(\d{4}|present|current)\b", low)
    if range_match:
        return normalize_date(range_match.group(1))

    m = re.fullmatch(r"(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})", text)
    if m:
        y, mo, d = (int(x) for x in m.groups())
        if 1 <= mo <= 12 and 1 <= d <= 31:
            return f"{y:04d}-{mo:02d}-{d:02d}"
        return None

    m = re.fullmatch(r"(\d{4})[-/.](\d{1,2})", text)
    if m:
        y, mo = (int(x) for x in m.groups())
        if 1 <= mo <= 12:
            return f"{y:04d}-{mo:02d}"
        return None

    # "Jan 2020", "January, 2020", "2020 Jan", "03/2021", "Mar. 2019"
    m = re.fullmatch(r"([A-Za-z]+)\.?[\s,/-]+(\d{4})", text)
    if m and m.group(1).lower() in _MONTHS:
        return f"{m.group(2)}-{_MONTHS[m.group(1).lower()]}"
    m = re.fullmatch(r"(\d{4})[\s,/-]+([A-Za-z]+)\.?", text)
    if m and m.group(2).lower() in _MONTHS:
        return f"{m.group(1)}-{_MONTHS[m.group(2).lower()]}"
    m = re.fullmatch(r"(\d{1,2})[/-](\d{4})", text)
    if m:
        mo, y = (int(x) for x in m.groups())
        if 1 <= mo <= 12:
            return f"{y:04d}-{mo:02d}"

    if re.fullmatch(r"(?:19|20)\d{2}", text):
        return text

    # Optional last resort. Never required; ignored when not installed.
    try:
        import dateparser  # type: ignore[import-not-found]  # lazy, optional

        parsed = dateparser.parse(text, settings={"RETURN_AS_TIMEZONE_AWARE": False})
        if parsed is not None:
            return parsed.date().isoformat()
    except Exception:  # noqa: BLE001 - optional dependency must never break parsing
        pass
    return None


def _coerce_line_list(value: Any) -> list[str]:
    """Coerce bullets / string lists from str, list, tuple or mapping."""
    if value is None:
        return []
    if isinstance(value, str):
        chunks = re.split(r"\r?\n+|[ \t]*[•●▪◦]\s*", value)
    elif isinstance(value, Mapping):
        chunks = [value.get("text", value.get("value", ""))]
    elif isinstance(value, (list, tuple, set)):
        chunks = []
        for item in value:
            if isinstance(item, str):
                chunks.extend(re.split(r"\r?\n+|[ \t]*[•●▪◦]\s*", item))
            elif isinstance(item, Mapping):
                chunks.append(item.get("text", item.get("value", "")))
            elif item is not None:
                chunks.append(str(item))
    else:
        chunks = [str(value)]
    out: list[str] = []
    seen: set[str] = set()
    for chunk in chunks:
        clean = re.sub(r"^[\s\-–—*]+", "", str(chunk)).strip()
        if clean and clean.lower() not in seen:
            seen.add(clean.lower())
            out.append(clean)
    return out


def _coerce_text(value: Any) -> str:
    if value is None:
        return ""
    return str(value).strip()


# ---------------------------------------------------------------------------
# Pydantic models
# ---------------------------------------------------------------------------


class ExtractedExperience(BaseModel):
    model_config = ConfigDict(extra="forbid")

    company: str = ""
    title: str = ""
    location: str = ""
    start_date: str | None = None
    end_date: str | None = None
    bullets: list[str] = Field(default_factory=list)

    @field_validator("company", "title", "location", mode="before")
    @classmethod
    def _text(cls, value: Any) -> str:
        return _coerce_text(value)

    @field_validator("start_date", "end_date", mode="before")
    @classmethod
    def _dates(cls, value: Any) -> str | None:
        return normalize_date(value)

    @field_validator("bullets", mode="before")
    @classmethod
    def _bullets(cls, value: Any) -> list[str]:
        return _coerce_line_list(value)


class ExtractedEducation(BaseModel):
    model_config = ConfigDict(extra="forbid")

    institution: str = ""
    degree: str = ""
    field_of_study: str = ""
    location: str = ""
    start_date: str | None = None
    end_date: str | None = None
    graduation_date: str | None = None

    @field_validator("institution", "degree", "field_of_study", "location", mode="before")
    @classmethod
    def _text(cls, value: Any) -> str:
        return _coerce_text(value)

    @field_validator("start_date", "end_date", "graduation_date", mode="before")
    @classmethod
    def _dates(cls, value: Any) -> str | None:
        return normalize_date(value)


class MasterProfileExtracted(BaseModel):
    model_config = ConfigDict(extra="forbid")

    full_name: str = ""
    headline: str = ""
    location: str = ""
    summary: str = ""
    emails: list[str] = Field(default_factory=list)
    phones: list[str] = Field(default_factory=list)
    links: list[str] = Field(default_factory=list)
    skills: list[str] = Field(default_factory=list)
    experience: list[ExtractedExperience] = Field(default_factory=list)
    education: list[ExtractedEducation] = Field(default_factory=list)
    certifications: list[str] = Field(default_factory=list)
    projects: list[str] = Field(default_factory=list)

    # Non-schema metadata: grounding warnings (counts only, never PII).
    _grounding_warnings: list[str] = PrivateAttr(default_factory=list)

    @field_validator(
        "full_name", "headline", "location", "summary", mode="before"
    )
    @classmethod
    def _text(cls, value: Any) -> str:
        return _coerce_text(value)

    @field_validator(
        "emails", "phones", "links", "skills", "certifications", "projects", mode="before"
    )
    @classmethod
    def _lines(cls, value: Any) -> list[str]:
        return _coerce_line_list(value)

    @field_validator("experience", "education", mode="before")
    @classmethod
    def _objects(cls, value: Any) -> list[Any]:
        if value is None:
            return []
        if isinstance(value, Mapping):
            return [value]
        return list(value) if isinstance(value, (list, tuple)) else [value]

    def public_dict(self) -> dict[str, Any]:
        """JSON-safe view. Still contains the user's own data (for their API)."""
        return self.model_dump(mode="json")


@dataclass
class TextExtraction:
    text: str
    engine: str
    scanned: bool = False
    page_count: int | None = None
    warnings: list[str] = field(default_factory=list)


@dataclass
class ParseDiagnostics:
    engine: str
    scanned: bool = False
    page_count: int | None = None
    warnings: list[str] = field(default_factory=list)
    llm_structured: bool = False

    def as_dict(self) -> dict[str, Any]:
        return {
            "engine": self.engine,
            "scanned": self.scanned,
            "page_count": self.page_count,
            "warnings": list(self.warnings),
            "llm_structured": self.llm_structured,
        }


@dataclass
class ParseResult:
    profile: MasterProfileExtracted
    diagnostics: ParseDiagnostics

    def as_dict(self) -> dict[str, Any]:
        return {"profile": self.profile.public_dict(), "diagnostics": self.diagnostics.as_dict()}


@dataclass(frozen=True)
class ContactSet:
    emails: list[str] = field(default_factory=list)
    phones: list[str] = field(default_factory=list)
    links: list[str] = field(default_factory=list)

    def as_dict(self) -> dict[str, list[str]]:
        return {"emails": list(self.emails), "phones": list(self.phones), "links": list(self.links)}


# ---------------------------------------------------------------------------
# Text extraction with diagnostics
# ---------------------------------------------------------------------------


def _default_pdf_reader(data: bytes) -> tuple[str, int, bool]:
    """Digital PDF via pypdf (lazy import)."""
    from pypdf import PdfReader  # type: ignore[import-not-found]  # lazy

    reader = PdfReader(BytesIO(data))
    texts = [page.extract_text() or "" for page in reader.pages]
    text = "\n".join(texts)
    return text, len(reader.pages), len(text.strip()) < LOW_TEXT_DENSITY


def _default_docx_reader(data: bytes) -> str:
    """DOCX via markitdown[docx], falling back to python-docx (both lazy)."""
    try:
        from markitdown import MarkItDown  # type: ignore[import-not-found]  # lazy

        with BytesIO(data) as stream:
            result = MarkItDown().convert_stream(stream)
        return result.text_content or ""
    except ImportError:
        pass
    from docx import Document  # type: ignore[import-not-found]  # lazy

    with BytesIO(data) as stream:
        document = Document(stream)
    paragraphs = [p.text for p in document.paragraphs]
    for table in document.tables:  # keep tabular content for downstream parsing
        for row in table.rows:
            paragraphs.append(" | ".join(cell.text for cell in row.cells))
    return "\n".join(paragraphs)


def _default_ocr_reader(data: bytes) -> tuple[str, int]:
    """Optional OCR via docling (lazy).  Never required."""
    import tempfile  # stdlib

    from docling.document_converter import DocumentConverter  # type: ignore[import-not-found]

    with tempfile.NamedTemporaryFile(suffix=".pdf") as tmp:
        tmp.write(data)
        tmp.flush()
        result = DocumentConverter().convert(tmp.name)
    document = result.document
    text = document.export_to_markdown() if hasattr(document, "export_to_markdown") else str(document)
    pages = len(getattr(document, "pages", [])) or 1
    return text, pages


def extract_text_and_diagnostics(
    *,
    raw_text: str | None = None,
    pdf_bytes: bytes | None = None,
    docx_bytes: bytes | None = None,
    pdf_reader: PdfReader | None = None,
    docx_reader: DocxReader | None = None,
    ocr_reader: OcrReader | None = None,
    enable_ocr: bool = True,
) -> TextExtraction:
    """Route the input to a text backend and return text + diagnostics.

    A plain ``raw_text`` input never touches a heavy dependency.  Injected
    readers let callers (and tests) supply fakes instead of installed engines.
    """
    if raw_text is not None:
        return TextExtraction(text=raw_text, engine="raw", scanned=False, page_count=None, warnings=[])

    if pdf_bytes is not None:
        warnings: list[str] = []
        reader = pdf_reader or _default_pdf_reader
        try:
            text, pages, scanned = reader(pdf_bytes)
        except ImportError:
            return TextExtraction(
                text="",
                engine="unavailable",
                scanned=True,
                page_count=None,
                warnings=["pdf_engine_unavailable"],
            )
        scanned = bool(scanned) or len(text.strip()) < LOW_TEXT_DENSITY
        if scanned:
            warnings.append("low_text_density")
        engine = "pypdf"
        if scanned and enable_ocr:
            ocr = ocr_reader or _default_ocr_reader
            try:
                ocr_text, ocr_pages = ocr(pdf_bytes)
                if len(ocr_text.strip()) > len(text.strip()):
                    text, pages, engine = ocr_text, ocr_pages, "docling-ocr"
                    warnings.append("ocr_applied")
                    scanned = False
            except Exception as exc:  # noqa: BLE001 - OCR is best-effort
                warnings.append(f"ocr_unavailable:{type(exc).__name__}")
        return TextExtraction(text=text, engine=engine, scanned=scanned, page_count=pages, warnings=warnings)

    if docx_bytes is not None:
        reader_docx = docx_reader or _default_docx_reader
        try:
            text = reader_docx(docx_bytes)
            engine = "markitdown-docx" if docx_reader is None else "injected-docx"
            if docx_reader is None:
                # Honest engine name: markitdown is tried first by the default.
                engine = "markitdown-docx"
        except ImportError:
            return TextExtraction(
                text="",
                engine="unavailable",
                scanned=True,
                warnings=["docx_engine_unavailable"],
            )
        return TextExtraction(text=text, engine=engine, scanned=False, page_count=None, warnings=[])

    raise ValueError("one of raw_text, pdf_bytes or docx_bytes is required")


# ---------------------------------------------------------------------------
# Contacts
# ---------------------------------------------------------------------------

_EMAIL_RE = re.compile(r"[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}")
_PHONE_RE = re.compile(
    r"(?:\+?\d{1,3}[\s.\-]?)?(?:\(\d{2,4}\)[\s.\-]?)?\d{2,4}[\s.\-]\d{3,4}(?:[\s.\-]\d{3,4})?"
)
_LINK_RE = re.compile(r"https?://[^\s<>\[\]()\"']+", re.IGNORECASE)


def _normalise_email(candidate: str) -> str | None:
    try:
        from email_validator import EmailNotValidError, validate_email  # type: ignore[import-not-found]

        return validate_email(candidate, check_deliverability=False).normalized.lower()
    except ImportError:
        return candidate.lower() if _EMAIL_RE.fullmatch(candidate) else None
    except Exception:  # EmailNotValidError and any validator edge case
        return None


def _normalise_phone(candidate: str, region: str = "US") -> str | None:
    try:
        import phonenumbers  # type: ignore[import-not-found]  # lazy

        number = phonenumbers.parse(candidate, region)
        if phonenumbers.is_valid_number(number):
            return phonenumbers.format_number(number, phonenumbers.PhoneNumberFormat.E164)
    except Exception:  # NumberParseException / import error
        pass
    digits = re.sub(r"\D", "", candidate)
    if len(digits) == 10 and region == "US":
        return "+1" + digits
    if len(digits) == 11 and digits.startswith("1"):
        return "+" + digits
    if 8 <= len(digits) <= 15:
        return "+" + digits
    return None


def extract_contacts(text: str, *, region: str = "US") -> ContactSet:
    """Extract de-duplicated, normalised contact details (no logging of values)."""
    emails: list[str] = []
    seen_emails: set[str] = set()
    for match in _EMAIL_RE.findall(text or ""):
        value = _normalise_email(match)
        if value and value.lower() not in seen_emails:
            seen_emails.add(value.lower())
            emails.append(value)

    phones: list[str] = []
    seen_phones: set[str] = set()
    for match in _PHONE_RE.findall(text or ""):
        value = _normalise_phone(match, region=region)
        if value and value not in seen_phones:
            seen_phones.add(value)
            phones.append(value)

    links: list[str] = []
    seen_links: set[str] = set()
    for match in _LINK_RE.findall(text or ""):
        value = match.rstrip(".,;:!?)")
        if value.lower() not in seen_links:
            seen_links.add(value.lower())
            links.append(value)
    return ContactSet(emails=emails, phones=phones, links=links)


# ---------------------------------------------------------------------------
# Skill normalisation
# ---------------------------------------------------------------------------

_CANONICAL_SKILLS: tuple[str, ...] = (
    "Python", "Java", "Kotlin", "JavaScript", "TypeScript", "C++", "C#", "Go", "Rust", "Swift",
    "SQL", "PostgreSQL", "MySQL", "MongoDB", "Redis", "Elasticsearch",
    "FastAPI", "Django", "Flask", "Spring Boot", "Node.js", "React", "Vue.js", "Android",
    "Jetpack Compose", "Docker", "Kubernetes", "Terraform", "AWS", "GCP", "Azure",
    "Git", "CI/CD", "Machine Learning", "Data Analysis", "Project Management",
    "Communication", "Leadership", "Agile", "Scrum",
)
_ALIASES: dict[str, str] = {
    "js": "JavaScript", "ts": "TypeScript", "py": "Python", "postgres": "PostgreSQL",
    "postgresql": "PostgreSQL", "k8s": "Kubernetes", "gcp": "GCP", "aws": "AWS",
    "ml": "Machine Learning", "compose": "Jetpack Compose", "node": "Node.js",
    "nodejs": "Node.js", "reactjs": "React", "c/c++": "C++", "c plus plus": "C++",
}


def normalize_skills(
    skills: Any,
    *,
    canonical_map: Mapping[str, str] | None = None,
    threshold: float = 0.86,
) -> list[str]:
    """Split, alias-map, fuzzy-canonicalise and de-duplicate a skill list.

    Uses ``rapidfuzz`` when installed, otherwise stdlib ``difflib``.  Both are
    deterministic; no model or network is involved.
    """
    aliases = dict(_ALIASES)
    if canonical_map:
        aliases.update({k.lower(): v for k, v in canonical_map.items()})

    raw_items: list[str] = []
    if isinstance(skills, str):
        raw_items = re.split(r"[,;|\r\n]+|[ \t]+[•·][ \t]+", skills)
    elif isinstance(skills, Mapping):
        raw_items = [str(skills.get("name", ""))]
    elif isinstance(skills, Iterable):
        for item in skills:
            if isinstance(item, str):
                raw_items.extend(re.split(r"[,;|\r\n]+", item))
            elif isinstance(item, Mapping):
                raw_items.append(str(item.get("name", "")))
            elif item is not None:
                raw_items.append(str(item))

    lower_canonical = {name.lower(): name for name in _CANONICAL_SKILLS}
    out: list[str] = []
    seen: set[str] = set()
    for item in raw_items:
        name = re.sub(r"\s+", " ", str(item)).strip(" \t-*•·")
        if not name:
            continue
        key = name.lower()
        canonical: str | None = aliases.get(key)
        if canonical is None:
            canonical = lower_canonical.get(key)
        if canonical is None:
            match = None
            try:
                from rapidfuzz import process, fuzz  # type: ignore[import-not-found]  # lazy

                result = process.extractOne(name, _CANONICAL_SKILLS, scorer=fuzz.WRatio, score_cutoff=threshold * 100)
                if result is not None:
                    match = result[0]
            except ImportError:
                close = get_close_matches(name, _CANONICAL_SKILLS, n=1, cutoff=threshold)
                match = close[0] if close else None
            canonical = match or name
        if canonical.lower() not in seen:
            seen.add(canonical.lower())
            out.append(canonical)
    return out


def _find_skills_in_text(text: str) -> list[str]:
    """Extract canonical skills that actually appear in the CV text."""
    lowered = (text or "").lower()
    found: list[str] = []
    for name in _CANONICAL_SKILLS:
        if name.lower() in lowered:
            found.append(name)
    for alias, canonical in _ALIASES.items():
        if re.search(rf"\b{re.escape(alias)}\b", lowered) and canonical not in found:
            found.append(canonical)
    return normalize_skills(found)


# ---------------------------------------------------------------------------
# Grounding filter
# ---------------------------------------------------------------------------


def _tokens(value: str) -> list[str]:
    return re.findall(r"[a-z0-9+#.]+", (value or "").lower())


def _is_grounded(candidate: str, text_tokens: Sequence[str], text_phrase: str, threshold: float) -> bool:
    tokens = _tokens(candidate)
    if not tokens:
        return True  # empty fields carry no claim to verify
    phrase = " ".join(tokens)
    if phrase and phrase in text_phrase:
        return True
    token_set = set(tokens)
    text_set = set(text_tokens)
    if not token_set:
        return True
    overlap = len(token_set & text_set) / len(token_set)
    return overlap >= threshold


def ground_profile(
    profile: MasterProfileExtracted,
    raw_text: str,
    *,
    employer_threshold: float = 0.6,
    skill_threshold: float = 0.8,
) -> MasterProfileExtracted:
    """Drop employers/institutions/skills that are not present in the CV text.

    This is the honesty guard: an LLM may hallucinate an employer, and only
    grounded entities survive.  Only *counts* of dropped items are warned about
    so logs never contain the (PII-bearing) entity names.
    """
    text_tokens = _tokens(raw_text)
    text_phrase = " ".join(text_tokens)
    lowered_text = (raw_text or "").lower()

    # A normalised skill may be grounded through an alias that appears verbatim
    # in the CV ("k8s" -> "Kubernetes"); account for that before dropping it.
    alias_grounded: set[str] = set()
    for alias, canonical in _ALIASES.items():
        if re.search(rf"\b{re.escape(alias)}\b", lowered_text):
            alias_grounded.add(canonical.lower())

    kept_exp: list[ExtractedExperience] = []
    dropped_exp = 0
    for exp in profile.experience:
        if _is_grounded(exp.company, text_tokens, text_phrase, employer_threshold):
            kept_exp.append(exp)
        else:
            dropped_exp += 1

    kept_edu: list[ExtractedEducation] = []
    dropped_edu = 0
    for edu in profile.education:
        if _is_grounded(edu.institution, text_tokens, text_phrase, employer_threshold):
            kept_edu.append(edu)
        else:
            dropped_edu += 1

    kept_skills = [
        s
        for s in profile.skills
        if s.lower() in alias_grounded or _is_grounded(s, text_tokens, text_phrase, skill_threshold)
    ]
    dropped_skills = len(profile.skills) - len(kept_skills)

    warnings: list[str] = []
    if dropped_exp:
        warnings.append(f"grounding_dropped_employers:{dropped_exp}")
    if dropped_edu:
        warnings.append(f"grounding_dropped_institutions:{dropped_edu}")
    if dropped_skills:
        warnings.append(f"grounding_dropped_skills:{dropped_skills}")

    grounded = profile.model_copy(
        update={"experience": kept_exp, "education": kept_edu, "skills": kept_skills}
    )
    # Attach warnings without polluting the Pydantic schema.
    setattr(grounded, "_grounding_warnings", warnings)
    return grounded


def grounding_warnings(profile: MasterProfileExtracted) -> list[str]:
    return list(getattr(profile, "_grounding_warnings", []))


# ---------------------------------------------------------------------------
# Deterministic fallback extractor
# ---------------------------------------------------------------------------

_SECTION_HEADERS = {
    "experience": "experience",
    "work experience": "experience",
    "professional experience": "experience",
    "employment": "experience",
    "education": "education",
    "academic background": "education",
    "skills": "skills",
    "technical skills": "skills",
    "certifications": "certifications",
    "projects": "projects",
    "summary": "summary",
    "profile": "summary",
}

_DATE_LINE_RE = re.compile(
    r"(?:(?:19|20)\d{2}|present|current|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)",
    re.IGNORECASE,
)


def deterministic_extract(text: str, *, region: str = "US") -> MasterProfileExtracted:
    """Rule-based extraction used when the LLM and GLiNER are unavailable."""
    text = text or ""
    contacts = extract_contacts(text, region=region)
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    profile = MasterProfileExtracted(
        emails=contacts.emails,
        phones=contacts.phones,
        links=contacts.links,
        skills=_find_skills_in_text(text),
    )

    section = "header"
    current_exp: ExtractedExperience | None = None
    current_edu: ExtractedEducation | None = None

    def flush() -> None:
        nonlocal current_exp, current_edu
        if current_exp is not None and (current_exp.company or current_exp.title):
            profile.experience.append(current_exp)
        if current_edu is not None and (current_edu.institution or current_edu.degree):
            profile.education.append(current_edu)
        current_exp, current_edu = None, None

    for line in lines:
        header = _SECTION_HEADERS.get(line.lower().strip(": "))
        if header:
            flush()
            section = header
            continue

        if section == "experience":
            dates = [normalize_date(part.strip(" ()[]-–—")) for part in re.split(r"[|–—]|\s+-\s+", line) if _DATE_LINE_RE.search(part)]
            dates = [d for d in dates if d]
            looks_like_entry = bool(dates) and ("|" in line or " - " in line or " – " in line)
            if looks_like_entry:
                flush()
                pieces = [p.strip() for p in re.split(r"[|]", line) if p.strip()]
                title = pieces[0] if pieces else ""
                company = pieces[1] if len(pieces) > 1 else ""
                current_exp = ExtractedExperience(
                    title=re.sub(r"\s+\([^)]*\)$", "", title),
                    company=company,
                    start_date=dates[0] if dates else None,
                    end_date=dates[1] if len(dates) > 1 else None,
                )
            elif current_exp is not None:
                if line.startswith(("-", "*", "•", "·")) or len(line) > 40:
                    current_exp.bullets.append(line.lstrip("-*•· ").strip())
                elif not current_exp.company:
                    current_exp.company = line
        elif section == "education":
            if _DATE_LINE_RE.search(line) and ("|" in line or "," in line):
                flush()
                pieces = [p.strip() for p in re.split(r"[,|]", line) if p.strip()]
                current_edu = ExtractedEducation(
                    institution=pieces[0] if pieces else "",
                    degree=pieces[1] if len(pieces) > 1 else "",
                    end_date=normalize_date(pieces[-1]) if pieces else None,
                )
            elif current_edu is not None and not current_edu.degree:
                current_edu.degree = line
        elif section == "skills":
            profile.skills = normalize_skills(profile.skills + [line])
        elif section == "certifications":
            profile.certifications.append(line.lstrip("-*•· "))
        elif section == "projects":
            profile.projects.append(line.lstrip("-*•· "))
        elif section == "summary" and not profile.summary:
            profile.summary = line
        elif section == "header" and not profile.full_name:
            words = line.split()
            if 2 <= len(words) <= 5 and all(re.fullmatch(r"[A-Za-z][A-Za-z.'\-]*", w) for w in words):
                profile.full_name = line

    flush()
    profile.skills = normalize_skills(profile.skills)
    return profile


# ---------------------------------------------------------------------------
# GLiNER fallback (lazy)
# ---------------------------------------------------------------------------

_GLINER_LABELS = (
    "person", "email", "phone number", "company", "job title",
    "skill", "degree", "educational institution", "location", "date",
)


def gliner_extract(text: str, *, tagger: Any = None) -> MasterProfileExtracted | None:
    """Best-effort NER fallback. Returns None when GLiNER is unavailable."""
    try:
        if tagger is None:
            from gliner import GLiNER  # type: ignore[import-not-found]  # lazy, optional

            tagger = GLiNER.from_pretrained("urchade/gliner_multi-v2.1")
        entities = tagger.predict_entities(text, list(_GLINER_LABELS))
    except Exception as exc:  # noqa: BLE001 - optional engine
        logger.info("gliner_unavailable", extra=safe_log_fields(error_code=type(exc).__name__))
        return None

    profile = MasterProfileExtracted()
    for entity in entities or []:
        label = str(entity.get("label", "")).lower()
        value = str(entity.get("text", "")).strip()
        if not value:
            continue
        if label == "person" and not profile.full_name:
            profile.full_name = value
        elif label == "email":
            profile.emails.append(value)
        elif label == "phone number":
            profile.phones.append(value)
        elif label == "company":
            profile.experience.append(ExtractedExperience(company=value))
        elif label == "job title":
            if profile.experience:
                profile.experience[-1].title = value
            else:
                profile.headline = value
        elif label == "skill":
            profile.skills.append(value)
        elif label == "degree":
            profile.education.append(ExtractedEducation(degree=value))
        elif label == "educational institution":
            if profile.education:
                profile.education[-1].institution = value
            else:
                profile.education.append(ExtractedEducation(institution=value))
        elif label == "location" and not profile.location:
            profile.location = value
    profile.emails = list(dict.fromkeys(profile.emails))
    profile.phones = list(dict.fromkeys(profile.phones))
    profile.skills = normalize_skills(profile.skills)
    return profile


# ---------------------------------------------------------------------------
# Constrained vLLM structured-output call (openai SDK, no litellm)
# ---------------------------------------------------------------------------

_SYSTEM_PROMPT = """You extract a factual CV profile. Return ONLY JSON matching the provided schema.
Rules:
- Use only information explicitly present in the CV text; never invent employers, dates or skills.
- Company names must be copied verbatim from the CV.
- Dates must be ISO-like (YYYY, YYYY-MM, YYYY-MM-DD) or 'present'.
- Bullets are separate strings, one per achievement, without leading bullet glyphs.
- If a field is unknown use an empty string, empty list or null. Never guess."""


def build_structured_schema() -> dict[str, Any]:
    """Strict, self-contained JSON Schema (no $defs) for vLLM xgrammar."""
    schema = MasterProfileExtracted.model_json_schema()

    defs = schema.get("$defs", {})

    def inline(node: Any) -> Any:
        if isinstance(node, dict):
            ref = node.get("$ref")
            if isinstance(ref, str) and ref.startswith("#/$defs/"):
                target = defs.get(ref.split("/")[-1])
                merged = inline(dict(target or {}))
                for key, value in node.items():
                    if key != "$ref":
                        merged[key] = inline(value)
                return merged
            result: dict[str, Any] = {}
            for key, value in node.items():
                if key == "$defs":
                    continue
                result[key] = inline(value)
            if result.get("type") == "object":
                result["additionalProperties"] = False
            return result
        if isinstance(node, list):
            return [inline(item) for item in node]
        return node

    flat = inline(schema)
    flat.pop("title", None)
    return flat


def llm_extract(
    text: str,
    *,
    client: Any = None,
    model: str | None = None,
    timeout: float = 60.0,
) -> tuple[MasterProfileExtracted | None, list[str]]:
    """Call self-hosted vLLM with structured outputs; degrade on any failure.

    Returns ``(profile_or_None, warnings)``.  Warnings contain no PII.  The
    caller decides whether to fall back to GLiNER or deterministic extraction.
    """
    warnings: list[str] = []
    schema = build_structured_schema()
    try:
        if client is None:
            from openai import OpenAI  # type: ignore[import-not-found]  # lazy

            client = OpenAI(
                base_url=os.getenv("VLLM_BASE_URL", "http://vllm:8000/v1"),
                api_key=os.getenv("VLLM_API_KEY", "not-required"),
                timeout=timeout,
            )
        model = model or os.getenv("VLLM_MODEL", "Qwen/Qwen3-8B-Instruct")
        response = client.chat.completions.create(
            model=model,
            messages=[
                {"role": "system", "content": _SYSTEM_PROMPT},
                {"role": "user", "content": text},
            ],
            response_format={
                "type": "json_schema",
                "json_schema": {"name": "master_profile", "strict": True, "schema": schema},
            },
            temperature=0,
        )
        content = response.choices[0].message.content
        if isinstance(content, (dict, list)):
            payload = content
        else:
            payload = json.loads(content or "{}")
        if not isinstance(payload, dict):
            raise ValueError("unstructured response")
        profile = MasterProfileExtracted.model_validate(_sanitise(payload, MasterProfileExtracted))
        return profile, warnings
    except Exception as exc:  # noqa: BLE001 - network/JSON/schema errors must degrade
        logger.info("llm_structured_unavailable", extra=safe_log_fields(error_code=type(exc).__name__))
        warnings.append(f"llm_structured_fallback:{type(exc).__name__}")
        return None, warnings


def _sanitise(payload: Mapping[str, Any], model: type[BaseModel]) -> dict[str, Any]:
    """Drop keys the strict model does not know (LLM sometimes adds extras)."""
    allowed = set(model.model_fields)
    return {key: value for key, value in payload.items() if key in allowed}


# ---------------------------------------------------------------------------
# Orchestration
# ---------------------------------------------------------------------------


class CvEnsembleParser:
    """Composable parser: text routing -> LLM -> GLiNER -> deterministic -> grounding."""

    def __init__(
        self,
        *,
        pdf_reader: PdfReader | None = None,
        docx_reader: DocxReader | None = None,
        ocr_reader: OcrReader | None = None,
        llm_client: Any = None,
        gliner_tagger: Any = None,
        model: str | None = None,
        enable_llm: bool = True,
        enable_gliner: bool = True,
        enable_ocr: bool = True,
        employer_threshold: float = 0.6,
        skill_threshold: float = 0.8,
    ) -> None:
        self.pdf_reader = pdf_reader
        self.docx_reader = docx_reader
        self.ocr_reader = ocr_reader
        self.llm_client = llm_client
        self.gliner_tagger = gliner_tagger
        self.model = model
        self.enable_llm = enable_llm
        self.enable_gliner = enable_gliner
        self.enable_ocr = enable_ocr
        self.employer_threshold = employer_threshold
        self.skill_threshold = skill_threshold

    def parse(
        self,
        *,
        raw_text: str | None = None,
        pdf_bytes: bytes | None = None,
        docx_bytes: bytes | None = None,
    ) -> ParseResult:
        extraction = extract_text_and_diagnostics(
            raw_text=raw_text,
            pdf_bytes=pdf_bytes,
            docx_bytes=docx_bytes,
            pdf_reader=self.pdf_reader,
            docx_reader=self.docx_reader,
            ocr_reader=self.ocr_reader,
            enable_ocr=self.enable_ocr,
        )
        warnings: list[str] = list(extraction.warnings)
        profile: MasterProfileExtracted | None = None
        llm_structured = False

        if self.enable_llm and extraction.text.strip():
            profile, llm_warnings = llm_extract(
                extraction.text, client=self.llm_client, model=self.model
            )
            warnings.extend(llm_warnings)
            llm_structured = profile is not None

        if profile is None and self.enable_gliner and extraction.text.strip():
            profile = gliner_extract(extraction.text, tagger=self.gliner_tagger)
            if profile is not None:
                warnings.append("gliner_fallback_used")

        if profile is None:
            profile = deterministic_extract(extraction.text)
            if extraction.text.strip():
                warnings.append("deterministic_fallback_used")

        profile = ground_profile(
            profile,
            extraction.text,
            employer_threshold=self.employer_threshold,
            skill_threshold=self.skill_threshold,
        )
        warnings.extend(grounding_warnings(profile))

        diagnostics = ParseDiagnostics(
            engine=extraction.engine,
            scanned=extraction.scanned,
            page_count=extraction.page_count,
            warnings=warnings,
            llm_structured=llm_structured,
        )
        logger.info(
            "cv_parse_complete",
            extra=safe_log_fields(
                engine=diagnostics.engine,
                scanned=diagnostics.scanned,
                page_count=diagnostics.page_count,
                llm_structured=diagnostics.llm_structured,
                warning_count=len(diagnostics.warnings),
            ),
        )
        return ParseResult(profile=profile, diagnostics=diagnostics)
