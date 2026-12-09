"""Structure-preserving HTML to plain-text/Markdown conversion.

Job boards (Greenhouse, Lever, Ashby, RemoteOK, Remotive, company career sites)
publish descriptions as HTML.  Collapsing that markup to one flat line destroys
section headings, paragraph breaks and bullet lists, so the Job Deep Dive screen
ends up with a wall of text.  This module keeps the structure:

* headings become ``##``/``###`` Markdown headings,
* paragraphs and block elements become ``\\n\\n`` separated blocks,
* list items become ``• `` bullets,
* HTML entities are decoded,
* ``script``/``style``/``head``/``noscript``/``template``/``svg`` are dropped.

Standard library only, so no dependency is added (no AGPL/paid code).
"""

from __future__ import annotations

import html
import re
from typing import Any

_MAX_CHARS = 200_000

_COMMENT_RE = re.compile(r"(?s)<!--.*?-->")
_DROP_RE = re.compile(
    r"(?is)<(script|style|noscript|template|head|svg|iframe)\b[^>]*>.*?</\1\s*>"
)
_TAG_RE = re.compile(r"(?is)<\s*(/?)\s*([a-zA-Z][a-zA-Z0-9]*)\b[^>]*>")
_BLANK_LINES_RE = re.compile(r"\n{3,}")
_HORIZONTAL_WS_RE = re.compile(r"[ \t\u00a0\u200b]+")
_BULLET_GAP_RE = re.compile(r"•[ \t]*\n+")

_HEADING_LEVEL = {f"h{level}": level for level in range(1, 7)}
_BLOCK_BREAK_TAGS = {
    "p",
    "div",
    "section",
    "article",
    "header",
    "footer",
    "main",
    "aside",
    "ul",
    "ol",
    "dl",
    "dt",
    "dd",
    "table",
    "thead",
    "tbody",
    "tfoot",
    "tr",
    "blockquote",
    "pre",
    "figure",
    "figcaption",
    "form",
    "fieldset",
    "hr",
    "address",
}
_CELL_TAGS = {"td", "th"}


def _clean_lines(text: str) -> str:
    lines: list[str] = []
    for raw_line in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        line = _HORIZONTAL_WS_RE.sub(" ", raw_line).strip()
        lines.append(line)
    collapsed: list[str] = []
    for line in lines:
        if not line:
            if collapsed and collapsed[-1] != "":
                collapsed.append("")
            continue
        collapsed.append(line)
    text = "\n".join(collapsed).strip()
    # A <p> inside <li> must not split the bullet from its own text.
    text = _BULLET_GAP_RE.sub("• ", text)
    return _BLANK_LINES_RE.sub("\n\n", text)


def html_to_markdown(value: Any, *, max_chars: int = _MAX_CHARS) -> str:
    """Convert an HTML (or already-plain) job description into Markdown-ish text.

    Plain text keeps its existing line structure; only runs of whitespace inside
    a line are collapsed.
    """
    if value is None:
        return ""
    text = str(value)
    if not text.strip():
        return ""
    if "<" not in text or ">" not in text:
        return _clean_lines(html.unescape(text))[:max_chars]

    text = _COMMENT_RE.sub(" ", text)
    text = _DROP_RE.sub(" ", text)

    def replace_tag(match: re.Match[str]) -> str:
        closing = match.group(1) == "/"
        name = match.group(2).lower()
        if name == "br":
            return "\n"
        if name in _HEADING_LEVEL:
            if closing:
                return "\n\n"
            level = _HEADING_LEVEL[name]
            return "\n\n" + ("## " if level <= 2 else "### ")
        if name == "li":
            return "\n" if closing else "\n• "
        if name in _BLOCK_BREAK_TAGS:
            return "\n\n"
        if name in _CELL_TAGS:
            return " · "
        return ""

    text = _TAG_RE.sub(replace_tag, text)
    text = html.unescape(text)
    return _clean_lines(text)[:max_chars]


def html_to_line(value: Any) -> str:
    """Single-line variant for titles, company names and short labels."""
    text = html_to_markdown(value) if isinstance(value, str) and "<" in value else str(value or "")
    return re.sub(r"\s+", " ", html.unescape(text)).strip()
