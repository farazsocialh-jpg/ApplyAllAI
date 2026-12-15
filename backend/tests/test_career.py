from __future__ import annotations

from backend.app.services.career import career_family_explore, skills_gap, transferable_skills


def test_skills_gap():
    r = skills_gap(["python", "sql"], ["python", "sql", "kubernetes"])
    assert r["missing"] == ["kubernetes"]
    assert r["matched"] == ["python", "sql"]
    assert r["coverage"] == round(2 / 3, 4)


def test_transferable():
    aliases = {"python": {"py", "python"}, "py": {"py", "python"}}
    r = transferable_skills(["py"], ["python"], aliases=aliases)
    assert "py" in r


def test_career_family_explore():
    fams = {"data": ["python", "sql"], "frontend": ["react", "css"]}
    r = career_family_explore(["python"], fams)
    assert r[0]["family"] == "data"
    assert r[0]["score"] > 0
