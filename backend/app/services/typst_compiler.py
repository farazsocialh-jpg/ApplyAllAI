"""Deterministic Typst CV/cover-letter compiler with ATS round-trip validation.

Seven fixed templates produce single-column Typst source from the canonical
resume document.  The generated source is byte-stable for a given document
(sorted skills, fixed spacing, no timestamps), so an export can be content
addressed and reviewed in diffs.

``typst`` is an optional external binary.  When it is unavailable the compiler
still returns the exact source plus ``compiled=False, reason="typst_unavailable"``
— it never pretends to have produced a PDF.  Compilation runs in a temp
directory with a hard timeout, then the resulting PDF is re-parsed by the
existing :mod:`backend.app.services.ats_parse_check` checks (pypdf/pdfplumber,
never PyMuPDF).

Fonts: Noto Sans (Latin), Noto Sans CJK SC (CJK), Noto Naskh Arabic (Arabic).
Glyphs outside those stacks fall back to Noto Sans Symbols 2.
"""

from __future__ import annotations

import hashlib
import re
import shutil
import subprocess
import tempfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Mapping, Sequence

FONT_STACK = (
    "Noto Sans",
    "Noto Sans CJK SC",
    "Noto Naskh Arabic",
    "Noto Sans Symbols 2",
)
COMPILE_TIMEOUT_SECONDS = 60
MAX_SOURCE_CHARS = 200_000

#: The seven export templates (Spec: 7 templates, deterministic).
TEMPLATES: dict[str, dict[str, Any]] = {
    "classic": {"font_size": 10.5, "margin": 18, "accent": "000000", "rule": True},
    "modern": {"font_size": 10.5, "margin": 20, "accent": "1F4E79", "rule": True},
    "compact": {"font_size": 9.5, "margin": 14, "accent": "333333", "rule": False},
    "academic": {"font_size": 10.0, "margin": 22, "accent": "000000", "rule": True},
    "technical": {"font_size": 10.0, "margin": 16, "accent": "0B5394", "rule": True},
    "executive": {"font_size": 11.0, "margin": 24, "accent": "5B2C6F", "rule": True},
    "creative": {"font_size": 10.5, "margin": 20, "accent": "B03A2E", "rule": False},
}

_TYPST_ESCAPES = {
    "\\": "\\\\",
    "#": "\\#",
    "$": "\\$",
    "@": "\\@",
    "<": "\\<",
    ">": "\\>",
    "*": "\\*",
    "_": "\\_",
    "`": "\\`",
    "[": "\\[",
    "]": "\\]",
}


class TemplateError(ValueError):
    """Unknown template or a structurally invalid resume document."""


class CompileError(RuntimeError):
    """Typst rejected the generated source."""


def escape_typst(text: str) -> str:
    """Escape Typst markup so user text can never inject commands."""
    out = []
    for char in str(text or ""):
        out.append(_TYPST_ESCAPES.get(char, char))
    return "".join(out)


def _clean_lines(items: Sequence[Any], limit: int = 64) -> list[str]:
    lines: list[str] = []
    for item in items:
        text = str(item).strip()
        if text:
            lines.append(text)
        if len(lines) >= limit:
            break
    return lines


@dataclass
class ResumeDocument:
    full_name: str
    headline: str = ""
    location: str = ""
    email: str = ""
    phone: str = ""
    summary: str = ""
    skills: list[str] = field(default_factory=list)
    experience: list[dict[str, Any]] = field(default_factory=list)
    education: list[dict[str, Any]] = field(default_factory=list)
    certifications: list[str] = field(default_factory=list)
    languages: list[str] = field(default_factory=list)

    @classmethod
    def from_mapping(cls, raw: Mapping[str, Any]) -> "ResumeDocument":
        if not isinstance(raw, Mapping):
            raise TemplateError("resume document must be an object")
        name = str(raw.get("full_name") or "").strip()
        if not name:
            raise TemplateError("full_name is required")
        experience = raw.get("experience") or []
        if not isinstance(experience, list):
            raise TemplateError("experience must be a list")
        education = raw.get("education") or []
        if not isinstance(education, list):
            raise TemplateError("education must be a list")
        skills = raw.get("skills") or []
        if not isinstance(skills, list):
            raise TemplateError("skills must be a list")
        return cls(
            full_name=name,
            headline=str(raw.get("headline") or "").strip(),
            location=str(raw.get("location") or "").strip(),
            email=str(raw.get("email") or "").strip(),
            phone=str(raw.get("phone") or "").strip(),
            summary=str(raw.get("summary") or "").strip(),
            skills=_clean_lines(skills, 80),
            experience=[dict(item) for item in experience if isinstance(item, Mapping)],
            education=[dict(item) for item in education if isinstance(item, Mapping)],
            certifications=_clean_lines(raw.get("certifications") or [], 32),
            languages=_clean_lines(raw.get("languages") or [], 16),
        )


def _preamble(template: str) -> tuple[dict[str, Any], str]:
    spec = TEMPLATES.get(template)
    if spec is None:
        raise TemplateError(f"unknown template: {template}")
    fonts = ", ".join(f'"{font}"' for font in FONT_STACK)
    preamble = (
        f"#set document(title: {{{{TITLE}}}}, author: {{{{AUTHOR}}}})\n"
        f"#set page(paper: \"a4\", margin: {spec['margin']}pt)\n"
        f"#set text(font: ({fonts}), size: {spec['font_size']}pt, lang: \"en\")\n"
        "#set par(justify: false, leading: 0.55em)\n"
        "#set list(spacing: 0.35em)\n"
        f"#let accent = rgb(\"#{spec['accent']}\")\n"
    )
    return spec, preamble


def _experience_block(entries: Sequence[Mapping[str, Any]]) -> str:
    blocks: list[str] = []
    for entry in entries:
        title = escape_typst(str(entry.get("title") or "").strip())
        company = escape_typst(str(entry.get("company") or "").strip())
        period = escape_typst(str(entry.get("period") or "").strip())
        heading = " -- ".join(part for part in (title, company) if part)
        if not heading:
            continue
        right = f" #h(1fr) #text(size: 9pt)[{period}]" if period else ""
        bullets = _clean_lines(entry.get("bullets") or [], 12)
        block = [f"#text(weight: \"bold\")[{heading}]{right}"]
        if bullets:
            block.append("#list(" + ", ".join(f"[{escape_typst(b)}]" for b in bullets) + ")")
        blocks.append("\n".join(block))
    return "\n\n".join(blocks)


def _education_block(entries: Sequence[Mapping[str, Any]]) -> str:
    lines: list[str] = []
    for entry in entries:
        degree = escape_typst(str(entry.get("degree") or "").strip())
        school = escape_typst(str(entry.get("school") or "").strip())
        year = escape_typst(str(entry.get("year") or "").strip())
        label = ", ".join(part for part in (degree, school) if part)
        if label:
            lines.append(f"- {label}" + (f" ({year})" if year else ""))
    return "\n".join(lines)


def render(document: ResumeDocument | Mapping[str, Any], template: str = "modern") -> str:
    """Render a deterministic Typst source for a resume document."""
    doc = document if isinstance(document, ResumeDocument) else ResumeDocument.from_mapping(document)
    _, preamble = _preamble(template)
    name = escape_typst(doc.full_name)
    headline = escape_typst(doc.headline)
    contact_bits = [escape_typst(v) for v in (doc.location, doc.email, doc.phone) if v]
    contact = " #sym.bullet ".join(contact_bits)

    parts = [
        preamble.replace("{{TITLE}}", f'"{name} -- CV"').replace("{{AUTHOR}}", f'"{name}"'),
        f"#align(center)[#text(size: 18pt, weight: \"bold\")[{name}]]",
    ]
    if headline:
        parts.append(f"#align(center)[#text(size: 11pt)[{headline}]]")
    if contact:
        parts.append(f"#align(center)[#text(size: 9pt)[{contact}]]")
    parts.append("#v(4pt)")

    def section(title: str, body: str) -> None:
        parts.append(
            f"#text(weight: \"bold\", fill: accent)[{title.upper()}]\n"
            "#line(length: 100%, stroke: 0.6pt + accent)\n"
            f"{body}\n#v(4pt)"
        )

    if doc.summary:
        section("Summary", escape_typst(doc.summary))
    if doc.skills:
        skills = ", ".join(escape_typst(skill) for skill in sorted(doc.skills, key=str.lower))
        section("Skills", skills)
    if doc.experience:
        section("Experience", _experience_block(doc.experience))
    if doc.education:
        section("Education", _education_block(doc.education))
    if doc.certifications:
        section("Certifications", _education_list(doc.certifications))
    if doc.languages:
        section("Languages", _education_list(doc.languages))

    source = "\n\n".join(parts) + "\n"
    if len(source) > MAX_SOURCE_CHARS:
        raise TemplateError("rendered source exceeds the export limit")
    return source


def _education_list(items: Sequence[str]) -> str:
    return "\n".join(f"- {escape_typst(item)}" for item in items)


def render_cover_letter(
    *,
    full_name: str,
    company: str,
    role: str,
    body: Sequence[str],
    template: str = "classic",
) -> str:
    """Render a cover letter; body paragraphs are escaped and order-preserving."""
    _, preamble = _preamble(template)
    name = escape_typst(full_name)
    paragraphs = "\n\n".join(escape_typst(p) for p in body if str(p).strip())
    return (
        preamble.replace("{{TITLE}}", f'"{name} -- Cover letter"').replace("{{AUTHOR}}", f'"{name}"')
        + f"#text(size: 16pt, weight: \"bold\")[{name}]\n#v(8pt)\n"
        + f"{escape_typst(company)} -- {escape_typst(role)}\n#v(10pt)\n"
        + paragraphs
        + "\n"
    )


@dataclass
class CompileResult:
    ok: bool
    reason: str
    source_sha256: str
    pdf_bytes: bytes | None = None
    template: str = ""
    ats: dict[str, Any] | None = None

    @property
    def pdf_sha256(self) -> str | None:
        if self.pdf_bytes is None:
            return None
        return hashlib.sha256(self.pdf_bytes).hexdigest()

    def as_dict(self) -> dict[str, Any]:
        return {
            "ok": self.ok,
            "reason": self.reason,
            "template": self.template,
            "source_sha256": self.source_sha256,
            "pdf_sha256": self.pdf_sha256,
            "pdf_size": len(self.pdf_bytes) if self.pdf_bytes else 0,
            "ats": self.ats,
        }


def typst_binary() -> str | None:
    return shutil.which("typst")


def compile_pdf(source: str, *, template: str = "") -> CompileResult:
    """Compile Typst source to PDF in an isolated temp directory."""
    digest = hashlib.sha256(source.encode("utf-8")).hexdigest()
    binary = typst_binary()
    if binary is None:
        return CompileResult(
            ok=False, reason="typst_unavailable", source_sha256=digest, template=template
        )
    with tempfile.TemporaryDirectory(prefix="applyall-typst-") as workdir:
        root = Path(workdir)
        source_path = root / "document.typ"
        output_path = root / "document.pdf"
        source_path.write_text(source, encoding="utf-8")
        try:
            completed = subprocess.run(
                [binary, "compile", "--root", workdir, str(source_path), str(output_path)],
                capture_output=True,
                timeout=COMPILE_TIMEOUT_SECONDS,
                check=False,
            )
        except subprocess.TimeoutExpired:
            return CompileResult(
                ok=False, reason="typst_timeout", source_sha256=digest, template=template
            )
        if completed.returncode != 0 or not output_path.exists():
            return CompileResult(
                ok=False, reason="typst_failed", source_sha256=digest, template=template
            )
        return CompileResult(
            ok=True,
            reason="compiled",
            source_sha256=digest,
            pdf_bytes=output_path.read_bytes(),
            template=template,
        )


def _pypdf_extract(data: bytes) -> str:
    from io import BytesIO

    from pypdf import PdfReader  # lazy, BSD-3-Clause

    reader = PdfReader(BytesIO(data))
    return "\n".join(page.extract_text() or "" for page in reader.pages)


def validate_pdf(data: bytes) -> dict[str, Any]:
    """Re-parse a compiled PDF with the existing ATS checks (never PyMuPDF)."""
    from .ats_parse_check import check_pdf

    result = check_pdf(data, text_extractor=_pypdf_extract)
    return result.as_dict()


def build_export(
    document: ResumeDocument | Mapping[str, Any],
    template: str = "modern",
    *,
    compile: bool = True,
) -> tuple[str, CompileResult]:
    """Render, optionally compile, and ATS-validate a CV export."""
    source = render(document, template)
    if not compile:
        return source, CompileResult(
            ok=False,
            reason="compile_skipped",
            source_sha256=hashlib.sha256(source.encode("utf-8")).hexdigest(),
            template=template,
        )
    result = compile_pdf(source, template=template)
    if result.ok and result.pdf_bytes is not None:
        result.ats = validate_pdf(result.pdf_bytes)
    return source, result
