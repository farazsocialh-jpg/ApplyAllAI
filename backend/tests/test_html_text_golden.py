from backend.app.services.html_text import html_to_markdown


def test_headings_and_bullets():
    html = "<h2>Requirements</h2><p>Need Python.</p><ul><li>SQL</li><li>Airflow</li></ul>"
    out = html_to_markdown(html)
    assert "## Requirements" in out
    assert "Need Python." in out
    assert "• SQL" in out
    assert "• Airflow" in out


def test_entities_and_scripts_dropped():
    html = "<script>alert(1)</script><p>Tom &amp; Jerry &lt;3</p>"
    out = html_to_markdown(html)
    assert "alert(1)" not in out
    assert "Tom & Jerry <3" in out
