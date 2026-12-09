"""Structure-preserving HTML conversion for job descriptions."""

from __future__ import annotations

from backend.app.services.html_text import html_to_line, html_to_markdown

SAMPLE = """
<html><head><style>.x{color:red}</style></head><body>
<h2>About the role</h2>
<p>We build &amp; ship reliable systems for <strong>millions</strong> of users.</p>
<h3>What you'll do</h3>
<ul>
  <li><p>Design Python services</p></li>
  <li>Own Kubernetes deployments</li>
  <li>Mentor engineers</li>
</ul>
<script>alert('xss')</script>
<p>Questions? Email techjobs@acme.com.</p>
</body></html>
"""


def test_headings_paragraphs_and_bullets_survive() -> None:
    text = html_to_markdown(SAMPLE)
    assert "## About the role" in text
    assert "### What you'll do" in text
    assert "We build & ship reliable systems for millions of users." in text
    assert "• Design Python services" in text
    assert "• Own Kubernetes deployments" in text
    assert "• Mentor engineers" in text
    # Paragraphs stay separated by one blank line.
    assert "\n\n" in text
    assert "About the role\n\nWe build" in text


def test_scripts_styles_and_entities() -> None:
    text = html_to_markdown(SAMPLE)
    assert "alert(" not in text
    assert "color:red" not in text
    assert "&amp;" not in text
    assert "techjobs@acme.com" in text


def test_plain_text_is_not_flattened() -> None:
    plain = "RESPONSIBILITIES\n\n- Build APIs\n- Ship Android"
    text = html_to_markdown(plain)
    assert text.splitlines()[0] == "RESPONSIBILITIES"
    assert "• Build APIs" in text or "- Build APIs" in text
    assert html_to_line("<b>Senior &amp; Staff</b> Engineer") == "Senior & Staff Engineer"
