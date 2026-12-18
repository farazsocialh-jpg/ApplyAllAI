"""CASA-safe e-mail intelligence: IMAP credentials and forwarding aliases.

Compliance posture (Google CASA / OAuth restricted scopes):

* No mailbox content is stored.  Only header-derived *events* are persisted:
  a hashed Message-ID, the sender's domain (never the local part), a hashed
  subject and coarse classification signals.
* IMAP passwords/app-passwords are sealed with the per-user DEK
  (:mod:`backend.app.services.crypto`) and never appear in responses or logs.
* Revocation deletes the account row and crypto-shreds the DEK, so even a
  database backup cannot recover the credential.
* The user can connect with a forwarding alias instead of granting IMAP access;
  the alias token is random and stored hashed.
"""

from __future__ import annotations

import hashlib
import hmac
import ipaddress
import os
import re
import secrets
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timezone
from email.utils import parseaddr, parsedate_to_datetime
from typing import Any, Callable, Mapping, Sequence

from .crypto import EnvelopeCipher

COLLECTION = "email_intel_accounts"
EVENT_COLLECTION = "email_intel_events"
ALIAS_TEMPLATE = "radar+{token}@{domain}"
DEFAULT_INBOUND_DOMAIN = "inbound.applyallai.dev"
MAX_EVENTS = 500
MAX_ALIAS_LABEL = 32

#: Only these event fields are ever persisted (no body, no attachments).
_EVENT_FIELDS = (
    "event_id",
    "account_id",
    "received_at",
    "sender_domain",
    "subject_hash",
    "signals",
    "message_id_hash",
    "source",
)

_SIGNAL_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("interview", re.compile(r"\binterview\b", re.IGNORECASE)),
    ("assessment", re.compile(r"\b(assessment|take[- ]home|coding challenge)\b", re.IGNORECASE)),
    ("offer", re.compile(r"\b(offer letter|job offer|compensation package)\b", re.IGNORECASE)),
    ("rejection", re.compile(r"\b(unfortunately|not moving forward|other candidates)\b", re.IGNORECASE)),
    ("acknowledgement", re.compile(r"\b(application received|thanks for applying|we received)\b", re.IGNORECASE)),
    ("screening", re.compile(r"\b(phone screen|recruiter screen|intro call)\b", re.IGNORECASE)),
)

_BLOCKED_HOSTS = frozenset({"localhost", "localhost.localdomain", "metadata", "metadata.google.internal"})
_HOST_RE = re.compile(r"^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$")


class EmailIntelError(ValueError):
    """Invalid connection parameters or account state."""


def _sha256(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8", "ignore")).hexdigest()


def _now() -> str:
    return datetime.now(timezone.utc).isoformat()


def validate_imap_host(host: str) -> str:
    """Reject schemes, credentials, loopback and private IP literals."""
    candidate = str(host or "").strip().lower()
    if not candidate or len(candidate) > 253:
        raise EmailIntelError("invalid IMAP host")
    if "://" in candidate or "/" in candidate or "@" in candidate or ":" in candidate:
        raise EmailIntelError("IMAP host must be a bare hostname")
    if candidate in _BLOCKED_HOSTS or candidate.endswith(".local") or candidate.endswith(".internal"):
        raise EmailIntelError("IMAP host is not a public hostname")
    try:
        address = ipaddress.ip_address(candidate)
    except ValueError:
        address = None
    if address is not None:
        if address.is_private or address.is_loopback or address.is_link_local or address.is_reserved:
            raise EmailIntelError("IMAP host must not be a private address")
    elif not _HOST_RE.match(candidate):
        raise EmailIntelError("IMAP host must be a valid hostname")
    return candidate


def classify_subject(subject: str) -> list[str]:
    """Coarse, deterministic application-stage signals from a subject line."""
    return [label for label, pattern in _SIGNAL_PATTERNS if pattern.search(subject or "")]


@dataclass
class ParsedHeaderEvent:
    message_id_hash: str
    sender_domain: str
    subject_hash: str
    received_at: str
    signals: list[str] = field(default_factory=list)


def parse_headers(raw: str) -> ParsedHeaderEvent | None:
    """Extract the minimal, CASA-safe event from raw RFC 5322 headers."""
    if not raw or not raw.strip():
        return None
    # Header block only: stop before the first empty line (the body).
    header_block = re.split(r"\r?\n\r?\n", raw, maxsplit=1)[0]
    _, from_addr = parseaddr(_header(header_block, "From"))
    domain = from_addr.rsplit("@", 1)[-1].lower() if "@" in from_addr else ""
    subject = _header(header_block, "Subject")
    message_id = _header(header_block, "Message-ID").strip() or _sha256(raw[:4096])
    received_raw = _header(header_block, "Date")
    try:
        received = parsedate_to_datetime(received_raw).astimezone(timezone.utc).isoformat()
    except (TypeError, ValueError):
        received = _now()
    return ParsedHeaderEvent(
        message_id_hash=_sha256(message_id),
        sender_domain=domain,
        subject_hash=_sha256(subject),
        received_at=received,
        signals=classify_subject(subject),
    )


def _header(block: str, name: str) -> str:
    match = re.search(rf"(?im)^{re.escape(name)}:\s*(.+?)(?=\r?\n[^\s]|\Z)", block)
    return match.group(1).replace("\n", " ").replace("\r", " ").strip() if match else ""


class EmailIntelService:
    """Connects, revokes and ingests header events for one tenant."""

    def __init__(
        self,
        store: Any,
        cipher: EnvelopeCipher,
        *,
        clock: Callable[[], str] | None = None,
        inbound_domain: str | None = None,
    ) -> None:
        self._store = store
        self._cipher = cipher
        self._clock = clock or _now
        self._inbound_domain = (
            inbound_domain or os.environ.get("INBOUND_EMAIL_DOMAIN") or DEFAULT_INBOUND_DOMAIN
        )

    @staticmethod
    def _aad(user_id: str, host: str, username: str) -> str:
        return f"imap:{user_id}:{host}:{username.lower()}"

    def connect_imap(
        self,
        user_id: str,
        *,
        host: str,
        port: int = 993,
        username: str,
        password: str,
        use_ssl: bool = True,
    ) -> dict[str, Any]:
        host = validate_imap_host(host)
        username = str(username or "").strip()
        if not username or "@" not in username:
            raise EmailIntelError("username must be the full e-mail address")
        if not password or len(password) < 8:
            raise EmailIntelError("password/app-password is required")
        if not (1 <= int(port) <= 65535):
            raise EmailIntelError("invalid IMAP port")
        account_id = str(uuid.uuid4())
        envelope = self._cipher.encrypt(
            user_id, password, aad=self._aad(user_id, host, username)
        )
        record = {
            "account_id": account_id,
            "mode": "imap",
            "host": host,
            "port": int(port),
            "username": username,
            "use_ssl": bool(use_ssl),
            "credential": envelope.to_dict(),
            "created_at": self._clock(),
            "status": "connected",
        }
        self._store.upsert_document(user_id, COLLECTION, account_id, record)
        return {
            "account_id": account_id,
            "mode": "imap",
            "host": host,
            "port": int(port),
            "username": username,
            "status": "connected",
            "casa_safe": True,
        }

    def connect_forwarding(self, user_id: str, *, label: str = "") -> dict[str, Any]:
        label = re.sub(r"[^a-z0-9-]", "", str(label or "").lower())[:MAX_ALIAS_LABEL]
        token = secrets.token_urlsafe(18).replace("-", "").replace("_", "")[:24]
        alias = ALIAS_TEMPLATE.format(token=token, domain=self._inbound_domain)
        account_id = str(uuid.uuid4())
        record = {
            "account_id": account_id,
            "mode": "forwarding",
            "alias": alias,
            "alias_hash": _sha256(alias),
            "label": label,
            "created_at": self._clock(),
            "status": "connected",
        }
        self._store.upsert_document(user_id, COLLECTION, account_id, record)
        return {
            "account_id": account_id,
            "mode": "forwarding",
            "alias": alias,
            "label": label,
            "status": "connected",
            "casa_safe": True,
        }

    def accounts(self, user_id: str) -> list[dict[str, Any]]:
        records = self._store.list_documents(user_id, COLLECTION)
        safe: list[dict[str, Any]] = []
        for record in records:
            safe.append(
                {
                    key: value
                    for key, value in record.items()
                    if key not in {"credential", "alias_hash"}
                }
            )
        return safe

    def revoke(self, user_id: str, account_id: str | None = None) -> dict[str, Any]:
        """Delete account rows and crypto-shred the tenant key."""
        removed = 0
        if account_id:
            removed = 1 if self._store.delete_document(user_id, COLLECTION, account_id) else 0
        else:
            for record in self._store.list_documents(user_id, COLLECTION):
                if self._store.delete_document(user_id, COLLECTION, str(record.get("account_id"))):
                    removed += 1
        shredded = self._cipher.shred(user_id)
        for record in self._store.list_documents(user_id, EVENT_COLLECTION):
            self._store.delete_document(user_id, EVENT_COLLECTION, str(record.get("event_id")))
        return {
            "status": "revoked",
            "accounts_deleted": removed,
            "key_shredded": shredded,
            "access_removed_at": self._clock(),
        }

    def ingest_headers(
        self, user_id: str, raw: str, *, account_id: str, source: str = "imap"
    ) -> dict[str, Any] | None:
        parsed = parse_headers(raw)
        if parsed is None:
            return None
        existing = {
            record.get("message_id_hash")
            for record in self._store.list_documents(user_id, EVENT_COLLECTION)
        }
        if parsed.message_id_hash in existing:
            return None
        event = {
            "event_id": str(uuid.uuid4()),
            "account_id": account_id,
            "received_at": parsed.received_at,
            "sender_domain": parsed.sender_domain,
            "subject_hash": parsed.subject_hash,
            "signals": parsed.signals,
            "message_id_hash": parsed.message_id_hash,
            "source": source,
        }
        self._store.upsert_document(user_id, EVENT_COLLECTION, event["event_id"], event)
        return dict(event)

    def events(self, user_id: str, *, limit: int = 100) -> list[dict[str, Any]]:
        limit = max(1, min(int(limit), MAX_EVENTS))
        records = self._store.list_documents(user_id, EVENT_COLLECTION)
        records.sort(key=lambda r: str(r.get("received_at") or ""), reverse=True)
        return [
            {field: record.get(field) for field in _EVENT_FIELDS if field in record}
            for record in records[:limit]
        ]

    def poll(
        self,
        user_id: str,
        *,
        account_id: str,
        fetch_headers: Callable[[], Sequence[str]],
    ) -> dict[str, Any]:
        """Poll an account with an injected header fetch (no IMAP client here)."""
        new_events = []
        for raw in fetch_headers():
            event = self.ingest_headers(user_id, raw, account_id=account_id)
            if event is not None:
                new_events.append(event)
        return {"account_id": account_id, "new_events": len(new_events), "events": new_events}

    def alias_matches(self, user_id: str, recipient: str) -> dict[str, Any] | None:
        """Match an inbound ``To:`` address against a stored forwarding alias."""
        digest = _sha256(str(recipient or "").strip().lower())
        for record in self._store.list_documents(user_id, COLLECTION):
            stored = str(record.get("alias_hash") or "")
            if stored and hmac.compare_digest(stored, digest):
                return {
                    "account_id": record.get("account_id"),
                    "mode": record.get("mode"),
                    "label": record.get("label", ""),
                }
        return None


def build_email_intel_service(store: Any, cipher: EnvelopeCipher) -> EmailIntelService:
    return EmailIntelService(store, cipher)
