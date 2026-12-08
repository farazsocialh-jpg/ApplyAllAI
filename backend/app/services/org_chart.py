"""Zero-cost org-chart extraction from the job posting itself.

"Inside Track" used to hand back unnamed placeholders (``Hiring Manager``,
``Recruiter``, ``Team Lead``) as if they were identified people.  This module
only reports what the posting actually contains:

* named hiring managers/recruiters mentioned next to a hiring role,
* recruiting mailboxes such as ``techjobs@company.com``,
* and, when nothing is named, a ready-to-open LinkedIn X-Ray search URL for
  ``<company> <role>`` so the app can offer *Find on LinkedIn* instead of a
  misleading "Wrong person" button.

Pure stdlib, no network calls, nothing paid.
"""

from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Any, Iterable, Sequence
from urllib.parse import quote_plus

_EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")

#: Role phrases that identify a person as part of the hiring chain.
_ROLE_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("Hiring Manager", re.compile(r"\bhiring\s+manager\b", re.I)),
    ("Talent Acquisition", re.compile(r"\btalent\s+acquisition\b", re.I)),
    ("Technical Recruiter", re.compile(r"\btechnical\s+recruiter\b", re.I)),
    ("Recruiter", re.compile(r"\brecruit(?:er|ing\s+(?:manager|lead|partner|team))\b", re.I)),
    ("People Partner", re.compile(r"\bpeople\s+(?:partner|operations|team)\b", re.I)),
    ("Head of Talent", re.compile(r"\bhead\s+of\s+(?:talent|people|recruiting)\b", re.I)),
    ("HR Manager", re.compile(r"\b(?:hr|human\s+resources)\s+(?:manager|business\s+partner|team)\b", re.I)),
    ("Team Lead", re.compile(r"\b(?:team\s+lead|engineering\s+manager|tech\s+lead)\b", re.I)),
)

#: Recruiting mailboxes worth surfacing even without a person's name.
_TEAM_MAILBOXES = (
    "careers",
    "jobs",
    "job",
    "recruiting",
    "recruitment",
    "talent",
    "hiring",
    "hr",
    "people",
    "apply",
    "techjobs",
    "tech-jobs",
    "joinus",
    "join",
)

_NAME_RE = re.compile(r"\b([A-Z][a-z]+(?:[ '-][A-Z][a-z]+){1,2})\b")

_NAME_STOPWORDS = {
    "the",
    "a",
    "an",
    "our",
    "your",
    "this",
    "that",
    "remote",
    "hybrid",
    "united states",
    "united kingdom",
    "new york",
    "san francisco",
    "los angeles",
    "equal opportunity",
    "affirmative action",
    "privacy policy",
    "terms conditions",
    "hiring manager",
    "talent acquisition",
    "technical recruiter",
    "team lead",
    "engineering manager",
    "head talent",
    "people operations",
    "human resources",
    "job description",
    "job posting",
    "company name",
    "about us",
    "about company",
    "apply now",
    "learn more",
}

_ROLE_WORDS = {
    "hiring",
    "manager",
    "recruiter",
    "recruiting",
    "talent",
    "acquisition",
    "people",
    "operations",
    "team",
    "lead",
    "engineering",
    "human",
    "resources",
    "head",
    "director",
    "partner",
    "specialist",
    "coordinator",
    "opportunity",
    "employer",
    "equal",
}


@dataclass(frozen=True)
class OrgPerson:
    name: str
    role_title: str
    email: str | None = None
    source_note: str = "Extracted from the job posting"
    is_generic: bool = False

    def as_dict(self, *, search_url: str = "") -> dict[str, Any]:
        return {
            "name": self.name,
            "role_title": self.role_title,
            "email": self.email,
            "source_note": self.source_note,
            "is_generic": self.is_generic,
            "is_verified_person": bool(self.name.strip()) and not self.is_generic,
            "verification": "public_verified" if self.email else "unknown",
            "search_url": search_url,
        }


def linkedin_search_url(company: str, role: str) -> str:
    """Google X-Ray query that opens LinkedIn profiles for ``<company> <role>``."""
    parts = [part.strip() for part in (company, role) if part and part.strip()]
    query = "site:linkedin.com/in"
    if parts:
        query += " " + " ".join(f'"{part}"' for part in parts)
    return "https://www.google.com/search?q=" + quote_plus(query)


def extract_emails(text: str) -> list[str]:
    emails: list[str] = []
    seen: set[str] = set()
    for match in _EMAIL_RE.findall(text or ""):
        email = match.strip().strip(".,;:()<>").lower()
        if not email or email in seen or len(email) > 254:
            continue
        seen.add(email)
        emails.append(email)
    return emails


def _is_team_mailbox(email: str) -> bool:
    local = email.split("@", 1)[0].lower().replace(".", "-").replace("_", "-")
    return any(local == box or local.startswith(box + "-") for box in _TEAM_MAILBOXES)


def _clean_name(candidate: str) -> str:
    name = re.sub(r"\s+", " ", candidate).strip(" .,;:-'\"")
    lowered = name.lower()
    if lowered in _NAME_STOPWORDS or len(name) > 60:
        return ""
    tokens = re.split(r"[ '-]", lowered)
    if len(tokens) < 2:
        return ""
    if any(token in _ROLE_WORDS for token in tokens):
        return ""
    if not (2 <= len(name.split()) <= 4):
        return ""
    return name


def _sentences(text: str) -> list[str]:
    return [part.strip() for part in re.split(r"(?<=[.!?])\s+|\n+|•", text or "") if part.strip()]


def _role_in(sentence: str) -> str | None:
    for label, pattern in _ROLE_PATTERNS:
        if pattern.search(sentence):
            return label
    return None


def extract_people(description: str, *, max_people: int = 5) -> list[OrgPerson]:
    """Named contacts plus recruiting mailboxes found in the posting text."""
    text = description or ""
    if not text.strip():
        return []

    people: list[OrgPerson] = []
    seen_names: set[str] = set()
    tied_emails: set[str] = set()

    for sentence in _sentences(text):
        role = _role_in(sentence)
        if role is None:
            continue
        emails = extract_emails(sentence)
        for raw_name in _NAME_RE.findall(sentence):
            name = _clean_name(raw_name)
            if not name or name.lower() in seen_names:
                continue
            seen_names.add(name.lower())
            email = next((e for e in emails if not _is_team_mailbox(e)), None)
            if email:
                tied_emails.add(email)
            people.append(
                OrgPerson(
                    name=name,
                    role_title=role,
                    email=email,
                    source_note="Named in the job posting",
                )
            )
            if len(people) >= max_people:
                break
        if len(people) >= max_people:
            break

    # Recruiting mailboxes are real, contactable signals even without a name.
    for email in extract_emails(text):
        if len(people) >= max_people:
            break
        if email in tied_emails:
            continue
        if not _is_team_mailbox(email):
            continue
        people.append(
            OrgPerson(
                name="",
                role_title="Recruiting team",
                email=email,
                source_note="Recruiting mailbox in the job posting",
                is_generic=True,
            )
        )

    return people


def build_org_chart(
    company: str,
    role: str,
    description: str,
    *,
    max_people: int = 5,
) -> dict[str, Any]:
    """Response payload used by ``/jobs/{id}/research`` and job search results."""
    people = extract_people(description, max_people=max_people)
    search_url = linkedin_search_url(company, role)
    return {
        "company": company,
        "role": role,
        "named": any(person.name for person in people),
        "people": [person.as_dict(search_url=search_url) for person in people],
        "search_url": search_url,
        "source": "job_posting",
    }


def people_from_texts(sentences: Iterable[str], *, max_people: int = 5) -> list[OrgPerson]:
    """Convenience wrapper for callers that already split their own lines."""
    return extract_people("\n".join(sentences), max_people=max_people)


def search_url_for(company: str, role: str) -> str:
    return linkedin_search_url(company, role)


def contact_dict(person: OrgPerson, *, search_url: str = "") -> dict[str, Any]:
    return person.as_dict(search_url=search_url)


def chart_for_sequence(
    company: str, role: str, lines: Sequence[str]
) -> dict[str, Any]:
    return build_org_chart(company, role, "\n".join(lines))
