from backend.app.services import ranking


def _job(job_id, title, description="", skills="", company="ACME"):
    return {
        "id": job_id,
        "title": title,
        "company": company,
        "description": description,
        "skills": skills,
        "location_text": "Remote",
        "work_mode": "remote",
        "employment_type": "full-time",
        "posted_at": None,
    }


def test_data_analyst_excludes_full_stack_and_ios():
    jobs = [
        _job("fullstack", "Senior Full Stack Engineer", "SQL Python React", "SQL, Python"),
        _job("ios", "iOS Engineer", "Swift UIKit", "Swift"),
        _job("da", "Data Analyst", "SQL Python Power BI dashboards", "SQL, Python, Power BI"),
    ]
    ranked = ranking.rank_search_results(
        query="data analyst",
        roles=["Data Analyst"],
        skills=["SQL", "Python", "Power BI"],
        jobs=jobs,
        limit=25,
    )
    ids = [r["id"] for r in ranked]
    assert "fullstack" not in ids
    assert "ios" not in ids
    assert "da" in ids


def test_for_you_data_profile_excludes_swe():
    jobs = [
        _job("fullstack", "Senior Full Stack Engineer", "SQL Python React", "SQL, Python"),
        _job("da", "BI Engineer", "SQL Python Power BI", "SQL, Python, Power BI"),
    ]
    ranked = ranking.rank_search_results(
        query="",
        roles=["BI Engineer"],
        skills=["SQL", "Python", "Power BI"],
        jobs=jobs,
        limit=25,
    )
    ids = [r["id"] for r in ranked]
    assert "fullstack" not in ids
    assert "da" in ids


def test_query_token_match_required():
    assert ranking._passes_query_and_role_gate(
        _job("x", "Data Analyst", "SQL", "SQL"), "data analyst", ["Data Analyst"], "matched"
    )
    assert not ranking._passes_query_and_role_gate(
        _job("y", "Backend Engineer", "Java", "Java"), "data analyst", ["Data Analyst"], "matched"
    )
