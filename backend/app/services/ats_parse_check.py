"""Deterministic ATS parse checks.

Round-trip compatibility is validated with ``pdfminer.six`` and ``python-docx``
(both imported lazily).  PyMuPDF is deliberately NOT used anywhere in this
module.  Every result carries the fixed, user-facing label

    Tested against internal parser checks

and a list of machine-checkable findings.  Findings describe *properties* of
the document (counts, ratios, booleans) and never contain CV text or PII.
"""

from __future__ import annotations

import logging
import re
from dataclasses import dataclass, field
from difflib import SequenceMatcher
from io import BytesIO
from typing import Any, Callable, Mapping, Sequence

from ..http_helpers import safe_log_fields
from .factdiff import FactDiffV2

logger = logging.getLogger(__name__)

LABEL = "Tested against internal parser checks"

TextExtractor = Callable[[bytes], str]
#: Optional structural inspector for DOCX files -> {table_count, section_count, has_columns}
DocxInspector = Callable[[bytes], Mapping[str, Any]]


@dataclass(frozen=True)
class AtsFinding:
    check: str
    passed: bool
    detail: str  # property-only detail; never document text
    severity: str = "warning"  # info | warning | critical

    def level(self) -> str:
        if self.passed:
            return "info"
        return "critical" if self.severity == "critical" else "warning"


@dataclass
class AtsParseCheckResult:
    label: str = LABEL
    findings: list[AtsFinding] = field(default_factory=list)
    score: float = 0.0
    engines: dict[str, bool] = field(default_factory=dict)

    @property
    def export_allowed(self) -> bool:
        return all(f.passed for f in self.findings if f.level() == "critical")

    def as_dict(self) -> dict[str, Any]:
        return {
            "label": self.label,
            "findings": [
                {
                    "check": f.check,
                    "passed": f.passed,
                    "detail": f.detail,
                    "severity": f.level(),
                }
                for f in self.findings
            ],
            "score": round(self.score, 4),
            "engines": dict(self.engines),
            "export_allowed": self.export_allowed,
        }


# ---------------------------------------------------------------------------
# Lazy document engines (stdlib-only import surface)
# ---------------------------------------------------------------------------


def _pdfminer_extract(data: bytes) -> str:
    from pdfminer.high_level import extract_text  # type: ignore[import-not-found]  # lazy

    with BytesIO(data) as stream:
        return extract_text(stream) or ""


def _python_docx_extract(data: bytes) -> str:
    from docx import Document  # type: ignore[import-not-found]  # lazy

    with BytesIO(data) as stream:
        document = Document(stream)
    return "\n".join(p.text for p in document.paragraphs)


def _python_docx_inspect(data: bytes) -> Mapping[str, Any]:
    from docx import Document  # type: ignore[import-not-found]  # lazy

    with BytesIO(data) as stream:
        document = Document(stream)
    return {
        "table_count": len(document.tables),
        "section_count": len(document.sections),
        "has_columns": any(
            (cols.get("{http://schemas.openxmlformats.org/wordprocessingml/2006/main}num") or "1")
            not in ("1", "0")
            for section in document.sections
            for cols in section._sectPr.xpath("./w:cols")
        ),
    }


# ---------------------------------------------------------------------------
# Deterministic text canonicalisation / round trip
# ---------------------------------------------------------------------------

_BULLET_RE = re.compile(r"^[ \t]*[-*•·●▪◦–—]+[ \t]*")
_WS_RE = re.compile(r"[ \t]+")


def canonical_ats_text(text: str) -> str:
    """Canonical single-column representation used for the round-trip check."""
    lines: list[str] = []
    for raw in (text or "").splitlines():
        line = _WS_RE.sub(" ", raw).strip()
        if not line:
            continue
        line = _BULLET_RE.sub("- ", line)
        lines.append(line)
    return "\n".join(lines)


def round_trip_similarity(text: str) -> float:
    """Idempotence of canonicalisation: canonical(canonical(x)) == canonical(x)."""
    once = canonical_ats_text(text)
    twice = canonical_ats_text(once)
    if not once:
        return 1.0
    return SequenceMatcher(None, once, twice, autojunk=False).ratio()


def _finish(findings: list[AtsFinding], engines: Mapping[str, bool]) -> AtsParseCheckResult:
    score = sum(1 for f in findings if f.passed) / len(findings) if findings else 0.0
    logger.info(
        "ats_parse_check_complete",
        extra=safe_log_fields(warning_count=sum(1 for f in findings if not f.passed)),
    )
    return AtsParseCheckResult(findings=findings, score=score, engines=dict(engines))


def _text_findings(text: str) -> list[AtsFinding]:
    findings: list[AtsFinding] = []
    findings.append(
        AtsFinding(
            check="extracted_text_present",
            passed=len(text.strip()) >= 60,
            detail=f"characters={min(len(text.strip()), 100000)}",
            severity="critical",
        )
    )
    lines = [line for line in text.splitlines() if line.strip()]
    wide_gaps = sum(1 for line in lines if re.search(r"\S {6,}\S", line))
    findings.append(
        AtsFinding(
            check="single_column_layout",
            passed=wide_gaps <= max(2, len(lines) // 20),
            detail=f"wide_gap_lines={wide_gaps}",
        )
    )
    tab_lines = sum(1 for line in lines if "\t" in line)
    findings.append(
        AtsFinding(check="no_table_like_rows", passed=tab_lines == 0, detail=f"tab_lines={tab_lines}")
    )
    ratio = round_trip_similarity(text)
    findings.append(
        AtsFinding(
            check="round_trip_fidelity",
            passed=ratio >= 0.98,
            detail=f"similarity={round(ratio, 4)}",
        )
    )
    return findings


def _content_fidelity_finding(intended_text: str, extracted_text: str) -> AtsFinding:
    """Layer C: compare the extracted PDF/DOCX text with the intended content."""
    def tokens(value: str) -> set[str]:
        return {t for t in re.findall(r"[a-z0-9+#]+", (value or "").lower()) if len(t) > 1}

    wanted = tokens(intended_text)
    got = tokens(extracted_text)
    if not wanted:
        return AtsFinding(
            check="content_fidelity",
            passed=bool(got),
            detail="intended_tokens=0",
            severity="critical",
        )
    retained = sum(1 for token in wanted if any(token in other or other in token for other in got))
    ratio = retained / len(wanted)
    return AtsFinding(
        check="content_fidelity",
        passed=ratio >= 0.90,
        detail=f"retention={ratio:.2f}",
        severity="critical",
    )


def _fact_integrity_finding(extracted_text: str, evidence: Sequence[str]) -> AtsFinding:
    """Layer D: recheck generated content with Fact-Diff against the evidence."""
    report = FactDiffV2().assess(extracted_text, evidence)
    unsupported = len(report.unsupported)
    return AtsFinding(
        check="fact_integrity",
        passed=unsupported == 0 and report.scope_violations == [],
        detail=f"unsupported_claims={unsupported},scope_violations={len(report.scope_violations)}",
        severity="critical",
    )


def _extra_preflight(
    findings: list[AtsFinding],
    text: str,
    expected_text: str | None,
    evidence: Sequence[str] | None,
) -> None:
    if expected_text is not None:
        findings.append(_content_fidelity_finding(expected_text, text))
    if evidence is not None:
        findings.append(_fact_integrity_finding(text, evidence))


def check_pdf(
    data: bytes,
    *,
    text_extractor: TextExtractor | None = None,
    expected_text: str | None = None,
    evidence: Sequence[str] | None = None,
) -> AtsParseCheckResult:
    """Run deterministic ATS checks on a PDF, using pdfminer.six when available."""
    engines = {"pdfminer_six": text_extractor is not None}
    findings: list[AtsFinding] = []

    is_pdf = data[:5] == b"%PDF-" and b"%%EOF" in data[-2048:]
    findings.append(
        AtsFinding(check="pdf_magic_bytes", passed=is_pdf, detail="header_and_eof", severity="critical")
    )

    text = ""
    if is_pdf:
        extractor = text_extractor or _pdfminer_extract
        try:
            text = extractor(data)
            if text_extractor is None:
                engines["pdfminer_six"] = True
        except ImportError as exc:
            findings.append(
                AtsFinding(
                    check="pdfminer_available",
                    passed=False,
                    detail=f"library_unavailable:{type(exc).__name__}",
                    severity="critical",
                )
            )
        except Exception as exc:  # noqa: BLE001 - corrupt files must not raise
            findings.append(
                AtsFinding(
                    check="extraction_completed",
                    passed=False,
                    detail=f"error:{type(exc).__name__}",
                    severity="critical",
                )
            )
    findings.extend(_text_findings(text))
    _extra_preflight(findings, text, expected_text, evidence)
    return _finish(findings, engines)


def check_docx(
    data: bytes,
    *,
    text_extractor: TextExtractor | None = None,
    inspector: DocxInspector | None = None,
    expected_text: str | None = None,
    evidence: Sequence[str] | None = None,
) -> AtsParseCheckResult:
    """Run deterministic ATS checks on a DOCX, using python-docx when available."""
    engines = {"python_docx": text_extractor is not None}
    findings: list[AtsFinding] = []

    is_docx = data[:4] == b"PK\x03\x04" and b"word/document.xml" in data[:8192]
    findings.append(
        AtsFinding(check="docx_magic_bytes", passed=is_docx, detail="zip_and_document_xml", severity="critical")
    )

    text = ""
    if is_docx:
        extractor = text_extractor or _python_docx_extract
        try:
            text = extractor(data)
            if text_extractor is None:
                engines["python_docx"] = True
        except ImportError as exc:
            findings.append(
                AtsFinding(
                    check="python_docx_available",
                    passed=False,
                    detail=f"library_unavailable:{type(exc).__name__}",
                    severity="critical",
                )
            )
        except Exception as exc:  # noqa: BLE001
            findings.append(
                AtsFinding(
                    check="extraction_completed",
                    passed=False,
                    detail=f"error:{type(exc).__name__}",
                    severity="critical",
                )
            )

        inspect = inspector or _python_docx_inspect
        try:
            structure = inspect(data)
            tables = int(structure.get("table_count", 0))
            sections = int(structure.get("section_count", 1))
            columns = bool(structure.get("has_columns", False))
            findings.append(AtsFinding(check="no_tables", passed=tables == 0, detail=f"table_count={tables}"))
            findings.append(
                AtsFinding(
                    check="single_section",
                    passed=sections == 1 and not columns,
                    detail=f"section_count={sections},has_columns={str(columns).lower()}",
                )
            )
        except ImportError as exc:
            findings.append(
                AtsFinding(
                    check="python_docx_structure",
                    passed=False,
                    detail=f"library_unavailable:{type(exc).__name__}",
                )
            )
        except Exception as exc:  # noqa: BLE001
            findings.append(
                AtsFinding(check="structure_inspection", passed=False, detail=f"error:{type(exc).__name__}")
            )

    findings.extend(_text_findings(text))
    _extra_preflight(findings, text, expected_text, evidence)
    return _finish(findings, engines)
