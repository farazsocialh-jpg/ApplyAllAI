"""Per-user DEK envelope encryption with crypto-shredding.

IMAP credentials, forwarding tokens and other secrets at rest are encrypted with
a per-user data-encryption key (DEK).  Each DEK is itself wrapped with the KMS
master key, so revoking a user's data is a key deletion: the ciphertext stays in
Postgres/MinIO but is permanently undecryptable (crypto-shredding).

`cryptography` (Apache-2.0/BSD) is imported lazily and is an optional runtime
dependency; without it every operation fails closed with
:class:`CryptoUnavailable` instead of silently storing plaintext.

Master key resolution:
* ``KMS_MASTER_KEY`` — base64 of exactly 32 bytes (production requirement).
* development fallback — an ephemeral random 32-byte key, never persisted.
"""

from __future__ import annotations

import base64
import os
import secrets
import threading
from dataclasses import dataclass
from typing import Any

ENVELOPE_VERSION = 1
MASTER_KEY_BYTES = 32
DEK_BYTES = 32
NONCE_BYTES = 12


class CryptoUnavailable(RuntimeError):
    """The ``cryptography`` package is not installed (fail closed)."""


class EnvelopeError(ValueError):
    """Malformed envelope, unknown version or authentication failure."""


class ShreddedKeyError(EnvelopeError):
    """The user's DEK was destroyed, so ciphertext can no longer be opened."""


def _aesgcm(key: bytes) -> Any:
    try:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # lazy
    except ImportError as exc:  # pragma: no cover - exercised without cryptography
        raise CryptoUnavailable(
            "cryptography is required for envelope encryption (pip install '.[prod]')"
        ) from exc
    return AESGCM(key)


_EPHEMERAL_MASTER = secrets.token_bytes(MASTER_KEY_BYTES)


def load_master_key() -> bytes:
    """Decode ``KMS_MASTER_KEY`` or return the development ephemeral key."""
    raw = os.environ.get("KMS_MASTER_KEY", "").strip()
    if not raw:
        if os.environ.get("APP_ENV", "").strip().lower() == "production":
            raise RuntimeError("KMS_MASTER_KEY must be set in production")
        return _EPHEMERAL_MASTER
    try:
        key = base64.b64decode(raw, validate=True)
    except Exception as exc:  # noqa: BLE001 - invalid base64 is a config error
        raise RuntimeError("KMS_MASTER_KEY must be base64") from exc
    if len(key) != MASTER_KEY_BYTES:
        raise RuntimeError("KMS_MASTER_KEY must decode to 32 bytes")
    return key


def _b64(data: bytes) -> str:
    return base64.b64encode(data).decode("ascii")


def _unb64(value: str) -> bytes:
    try:
        return base64.b64decode(str(value), validate=True)
    except Exception as exc:  # noqa: BLE001
        raise EnvelopeError("invalid base64 in envelope") from exc


@dataclass(frozen=True)
class Envelope:
    """Serialisable ciphertext envelope stored as a JSONB column."""

    wrapped_dek: str
    nonce: str
    ciphertext: str
    version: int = ENVELOPE_VERSION

    def to_dict(self) -> dict[str, Any]:
        return {
            "v": self.version,
            "wrapped_dek": self.wrapped_dek,
            "nonce": self.nonce,
            "ciphertext": self.ciphertext,
        }

    @classmethod
    def from_dict(cls, raw: dict[str, Any]) -> "Envelope":
        try:
            version = int(raw.get("v", 0))
            return cls(
                wrapped_dek=str(raw["wrapped_dek"]),
                nonce=str(raw["nonce"]),
                ciphertext=str(raw["ciphertext"]),
                version=version,
            )
        except (KeyError, TypeError, ValueError) as exc:
            raise EnvelopeError("malformed envelope") from exc


class EnvelopeCipher:
    """Envelope encryption scoped by tenant.

    ``store`` is optional and, when it exposes ``upsert_document`` /
    ``get_document``, persists the wrapped DEK under the ``dek_registry``
    collection so a restarted worker can still decrypt.  Without a store the
    wrapped DEKs live in process memory.
    """

    def __init__(self, master_key: bytes | None = None, store: Any | None = None) -> None:
        self._master = master_key if master_key is not None else load_master_key()
        self._store = store
        self._wrapped: dict[str, bytes] = {}
        self._lock = threading.Lock()

    # -- DEK lifecycle -----------------------------------------------------
    def _load_wrapped(self, user_id: str) -> bytes | None:
        key = str(user_id)
        with self._lock:
            cached = self._wrapped.get(key)
        if cached is not None:
            return cached
        if self._store is not None:
            getter = getattr(self._store, "get_document", None)
            if callable(getter):
                record = getter(key, "dek_registry", "current")
                if record and record.get("wrapped_dek"):
                    wrapped = _unb64(record["wrapped_dek"])
                    with self._lock:
                        self._wrapped[key] = wrapped
                    return wrapped
        return None

    def _new_wrapped(self, user_id: str) -> bytes:
        dek = secrets.token_bytes(DEK_BYTES)
        aead = _aesgcm(self._master)
        nonce = secrets.token_bytes(NONCE_BYTES)
        wrapped = nonce + aead.encrypt(nonce, dek, f"dek:{user_id}".encode("utf-8"))
        with self._lock:
            self._wrapped[str(user_id)] = wrapped
        if self._store is not None:
            upsert = getattr(self._store, "upsert_document", None)
            if callable(upsert):
                upsert(
                    str(user_id),
                    "dek_registry",
                    "current",
                    {"wrapped_dek": _b64(wrapped), "v": ENVELOPE_VERSION},
                )
        return wrapped

    def _unwrap(self, user_id: str, wrapped: bytes) -> bytes:
        aead = _aesgcm(self._master)
        nonce, body = wrapped[:NONCE_BYTES], wrapped[NONCE_BYTES:]
        try:
            return aead.decrypt(nonce, body, f"dek:{user_id}".encode("utf-8"))
        except Exception as exc:  # noqa: BLE001 - any AEAD failure is a dead key
            raise ShreddedKeyError("user key cannot be unwrapped") from exc

    def has_key(self, user_id: str) -> bool:
        return self._load_wrapped(str(user_id)) is not None

    def shred(self, user_id: str) -> bool:
        """Destroy the wrapped DEK: existing ciphertext becomes unreadable."""
        key = str(user_id)
        existed = self._load_wrapped(key) is not None
        with self._lock:
            self._wrapped.pop(key, None)
        if self._store is not None:
            deleter = getattr(self._store, "delete_document", None)
            if callable(deleter):
                deleter(key, "dek_registry", "current")
        return existed

    # -- encryption --------------------------------------------------------
    def encrypt(self, user_id: str, plaintext: bytes | str, *, aad: str = "") -> Envelope:
        if isinstance(plaintext, str):
            plaintext = plaintext.encode("utf-8")
        wrapped = self._load_wrapped(user_id) or self._new_wrapped(user_id)
        dek = self._unwrap(user_id, wrapped)
        aead = _aesgcm(dek)
        nonce = secrets.token_bytes(NONCE_BYTES)
        ciphertext = aead.encrypt(nonce, plaintext, aad.encode("utf-8"))
        return Envelope(wrapped_dek=_b64(wrapped), nonce=_b64(nonce), ciphertext=_b64(ciphertext))

    def decrypt(self, user_id: str, envelope: Envelope | dict[str, Any], *, aad: str = "") -> bytes:
        if isinstance(envelope, dict):
            envelope = Envelope.from_dict(envelope)
        if envelope.version != ENVELOPE_VERSION:
            raise EnvelopeError("unsupported envelope version")
        wrapped = self._load_wrapped(user_id)
        if wrapped is None:
            raise ShreddedKeyError("user key has been shredded")
        if not secrets.compare_digest(_b64(wrapped), envelope.wrapped_dek):
            raise ShreddedKeyError("envelope was sealed with a different user key")
        dek = self._unwrap(user_id, wrapped)
        aead = _aesgcm(dek)
        try:
            return aead.decrypt(
                _unb64(envelope.nonce), _unb64(envelope.ciphertext), aad.encode("utf-8")
            )
        except Exception as exc:  # noqa: BLE001
            raise EnvelopeError("ciphertext authentication failed") from exc

    def decrypt_text(
        self, user_id: str, envelope: Envelope | dict[str, Any], *, aad: str = ""
    ) -> str:
        return self.decrypt(user_id, envelope, aad=aad).decode("utf-8")
