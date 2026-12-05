"""Contact extraction normalisation tests."""

from __future__ import annotations

from backend.app.services.cv_parser import extract_contacts


def test_contact_extraction_normalises_and_deduplicates():
    text = (
        "Reach me at Ada.Lovelace@Example.COM or ada.lovelace@example.com. "
        "Secondary: GRACE@Example.com"
    )
    contacts = extract_contacts(text)
    assert contacts.emails == ["ada.lovelace@example.com", "grace@example.com"]
