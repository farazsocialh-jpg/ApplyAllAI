"""DOCX structural detection tests."""

from __future__ import annotations

from io import BytesIO

import pytest

docx = pytest.importorskip("docx")

from docx.oxml import OxmlElement
from docx.oxml.ns import qn

from backend.app.services.ats_parse_check import _python_docx_inspect, check_docx


def _document_with_columns(num: str) -> bytes:
    document = docx.Document()
    section = document.sections[0]
    existing = section._sectPr.xpath("./w:cols")
    if existing:
        cols = existing[0]
    else:
        cols = OxmlElement("w:cols")
        section._sectPr.append(cols)
    cols.set(qn("w:num"), num)
    buffer = BytesIO()
    document.save(buffer)
    return buffer.getvalue()


def test_multi_column_docx_detected_from_w_num_two():
    data = _document_with_columns("2")
    assert _python_docx_inspect(data)["has_columns"] is True

    result = check_docx(data, text_extractor=lambda _: "Engineer with delivery experience. " * 4)
    finding = next(item for item in result.findings if item.check == "single_section")
    assert finding.passed is False
    assert "has_columns=true" in finding.detail


def test_single_column_docx_is_not_flagged():
    data = _document_with_columns("1")
    assert _python_docx_inspect(data)["has_columns"] is False
