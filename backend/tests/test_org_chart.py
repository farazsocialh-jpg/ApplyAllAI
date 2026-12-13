"""Inside Track org chart: no unnamed stubs, contacts from the posting."""

from __future__ import annotations

from backend.app.services.org_chart import build_org_chart, extract_people, linkedin_search_url

POSTING = """
<h2>About Acme</h2>
<p>Acme builds developer infrastructure.</p>
<h2>How to apply</h2>
<p>Send your CV to techjobs@acme.com. You can also contact Sarah Malik, Talent Acquisition,
for questions about the process.</p>
<h2>Equal Employment Opportunity</h2>
<p>Acme is an equal opportunity employer. All qualified applicants will receive consideration
without regard to race, religion, sex, gender or age.</p>
"""


def test_extracts_named_contact_and_recruiting_mailbox() -> None:
    chart = build_org_chart("Acme", "Backend Engineer", POSTING)
    assert chart["named"] is True
    names = [person["name"] for person in chart["people"]]
    assert "Sarah Malik" in names
    emails = [person["email"] for person in chart["people"]]
    assert "techjobs@acme.com" in emails
    generic = [person for person in chart["people"] if person["is_generic"]]
    assert generic and generic[0]["name"] == ""
    assert chart["source"] == "job_posting"


def test_no_unnamed_placeholder_people() -> None:
    chart = build_org_chart("Acme", "Backend Engineer", POSTING)
    for person in chart["people"]:
        if person["is_generic"]:
            assert person["email"]
        else:
            assert person["name"]
    assert all(person["role_title"] != "Hiring Manager" or person["name"] for person in chart["people"])


def test_empty_posting_returns_search_url_not_stubs() -> None:
    chart = build_org_chart("Globex", "Data Engineer", "")
    assert chart["people"] == []
    assert chart["named"] is False
    assert "linkedin.com%2Fin" in chart["search_url"]
    assert "Globex" in chart["search_url"]


def test_linkedin_xray_query_includes_company_and_role() -> None:
    url = linkedin_search_url("Acme Corp", "Staff Engineer")
    assert url.startswith("https://www.google.com/search?q=")
    assert "site%3Alinkedin.com%2Fin" in url
    assert "Acme+Corp" in url
    assert "Staff+Engineer" in url


def test_generic_role_words_are_not_people() -> None:
    people = extract_people("Contact the Hiring Manager or our Recruiter for details.")
    assert people == []
