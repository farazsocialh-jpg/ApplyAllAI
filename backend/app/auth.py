from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import secrets
import threading
import time
import uuid
from dataclasses import dataclass
from typing import Any

_EPHEMERAL_SECRET = secrets.token_urlsafe(32)


def _jwt_secret() -> str:
    env = os.environ.get("JWT_SECRET", "").strip()
    if env:
        return env
    if os.environ.get("APP_ENV", "").lower() == "production":
        raise RuntimeError("JWT_SECRET must be set in production")
    return _EPHEMERAL_SECRET


def hash_password(password: str) -> str:
    try:
        from argon2 import PasswordHasher  # type: ignore[import-not-found]
        return PasswordHasher().hash(password)
    except ImportError:
        salt = secrets.token_hex(16)
        dk = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt.encode("ascii"), 210_000)
        return f"pbkdf2_sha256${salt}${dk.hex()}"


def verify_password(password: str, stored: str) -> bool:
    if stored.startswith("pbkdf2_sha256$"):
        _, salt, expected = stored.split("$", 2)
        dk = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt.encode("ascii"), 210_000).hex()
        return hmac.compare_digest(dk, expected)
    try:
        from argon2 import PasswordHasher  # type: ignore[import-not-found]
        return PasswordHasher().verify(stored, password)
    except Exception:
        return False


def _b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(data: str) -> bytes:
    pad = "=" * (-len(data) % 4)
    return base64.urlsafe_b64decode(data + pad)


def issue_jwt(user_id: str, *, ttl_seconds: int = 900, token_type: str = "access") -> str:
    now = int(time.time())
    header = _b64url(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
    payload = _b64url(json.dumps({
        "sub": user_id, "typ": token_type, "iat": now, "exp": now + ttl_seconds, "jti": uuid.uuid4().hex
    }, separators=(",", ":")).encode())
    signing_input = f"{header}.{payload}".encode("ascii")
    sig = _b64url(hmac.new(_jwt_secret().encode("utf-8"), signing_input, hashlib.sha256).digest())
    return f"{header}.{payload}.{sig}"


def decode_jwt(token: str, *, expected_type: str = "access") -> dict | None:
    try:
        header_b64, payload_b64, sig_b64 = token.split(".")
        signing_input = f"{header_b64}.{payload_b64}".encode("ascii")
        expected_sig = _b64url(hmac.new(_jwt_secret().encode("utf-8"), signing_input, hashlib.sha256).digest())
        if not hmac.compare_digest(sig_b64, expected_sig):
            return None
        payload = json.loads(_b64url_decode(payload_b64).decode("utf-8"))
        if payload.get("typ") != expected_type or int(payload.get("exp", 0)) < int(time.time()):
            return None
        return payload
    except Exception:
        return None


@dataclass
class UserRecord:
    user_id: str
    email_hash: str
    password_hash: str
    full_name: str


class AuthStore:
    def __init__(self) -> None:
        self._users_by_email_hash: dict[str, UserRecord] = {}
        self._revoked_jti: set[str] = set()
        self._lock = threading.Lock()

    @staticmethod
    def _email_hash(email: str) -> str:
        return hashlib.sha256(email.strip().lower().encode("utf-8")).hexdigest()

    def register(self, email: str, password: str, full_name: str) -> tuple[UserRecord, str, str]:
        if "@" not in email or len(password) < 8 or not full_name.strip():
            raise ValueError("valid email, full_name, and password (>=8 chars) required")
        eh = self._email_hash(email)
        with self._lock:
            if eh in self._users_by_email_hash:
                raise FileExistsError("account already exists")
            user = UserRecord(uuid.uuid4().hex, eh, hash_password(password), full_name.strip())
            self._users_by_email_hash[eh] = user
        return user, issue_jwt(user.user_id, ttl_seconds=900, token_type="access"), issue_jwt(user.user_id, ttl_seconds=7 * 86400, token_type="refresh")

    def login(self, email: str, password: str) -> tuple[str, str, str] | None:
        eh = self._email_hash(email)
        with self._lock:
            user = self._users_by_email_hash.get(eh)
        if user is None or not verify_password(password, user.password_hash):
            return None
        return user.user_id, issue_jwt(user.user_id, ttl_seconds=900, token_type="access"), issue_jwt(user.user_id, ttl_seconds=7 * 86400, token_type="refresh")

    def refresh(self, refresh_token: str) -> tuple[str, str] | None:
        payload = decode_jwt(refresh_token, expected_type="refresh")
        if payload is None:
            return None
        jti = str(payload.get("jti", ""))
        sub = str(payload.get("sub", ""))
        with self._lock:
            if jti in self._revoked_jti or not sub:
                return None
            self._revoked_jti.add(jti)
        return issue_jwt(sub, ttl_seconds=900, token_type="access"), issue_jwt(sub, ttl_seconds=7 * 86400, token_type="refresh")

    def logout(self, refresh_token: str) -> None:
        payload = decode_jwt(refresh_token, expected_type="refresh")
        if payload and payload.get("jti"):
            with self._lock:
                self._revoked_jti.add(str(payload["jti"]))


class PostgresAuthStore:
    """Auth store backed by Postgres.

    ``psycopg`` is imported lazily inside each method so the in-memory store
    used by CI never requires the driver to be installed.
    """

    def __init__(self, dsn: str) -> None:
        self._dsn = dsn

    def _connect(self) -> Any:
        import psycopg

        return psycopg.connect(self._dsn)

    @staticmethod
    def _email_hash(email: str) -> str:
        return AuthStore._email_hash(email)

    def register(self, email: str, password: str, full_name: str) -> tuple[UserRecord, str, str]:
        if "@" not in email or len(password) < 8 or not full_name.strip():
            raise ValueError("valid email, full_name, and password (>=8 chars) required")
        eh = self._email_hash(email)
        user = UserRecord(str(uuid.uuid4()), eh, hash_password(password), full_name.strip())
        from psycopg import errors

        with self._connect() as conn:
            try:
                conn.execute(
                    "INSERT INTO users (user_id, email_hash, password_hash, full_name) "
                    "VALUES (%s, %s, %s, %s)",
                    (user.user_id, eh, user.password_hash, user.full_name),
                )
            except errors.UniqueViolation as exc:
                raise FileExistsError("account already exists") from exc
        return (
            user,
            issue_jwt(user.user_id, ttl_seconds=900, token_type="access"),
            issue_jwt(user.user_id, ttl_seconds=7 * 86400, token_type="refresh"),
        )

    def login(self, email: str, password: str) -> tuple[str, str, str] | None:
        eh = self._email_hash(email)
        with self._connect() as conn:
            row = conn.execute(
                "SELECT user_id, password_hash FROM users WHERE email_hash = %s",
                (eh,),
            ).fetchone()
        if row is None or not verify_password(password, str(row[1])):
            return None
        user_id = str(row[0])
        return (
            user_id,
            issue_jwt(user_id, ttl_seconds=900, token_type="access"),
            issue_jwt(user_id, ttl_seconds=7 * 86400, token_type="refresh"),
        )

    def refresh(self, refresh_token: str) -> tuple[str, str] | None:
        payload = decode_jwt(refresh_token, expected_type="refresh")
        if payload is None:
            return None
        jti = str(payload.get("jti", ""))
        sub = str(payload.get("sub", ""))
        if not jti or not sub:
            return None
        with self._connect() as conn:
            inserted = conn.execute(
                "INSERT INTO revoked_tokens (jti) VALUES (%s) "
                "ON CONFLICT (jti) DO NOTHING RETURNING jti",
                (jti,),
            ).fetchone()
        if inserted is None:
            return None
        return (
            issue_jwt(sub, ttl_seconds=900, token_type="access"),
            issue_jwt(sub, ttl_seconds=7 * 86400, token_type="refresh"),
        )

    def logout(self, refresh_token: str) -> None:
        payload = decode_jwt(refresh_token, expected_type="refresh")
        if payload and payload.get("jti"):
            with self._connect() as conn:
                conn.execute(
                    "INSERT INTO revoked_tokens (jti) VALUES (%s) ON CONFLICT (jti) DO NOTHING",
                    (str(payload["jti"]),),
                )


def create_auth_store() -> AuthStore | PostgresAuthStore:
    dsn = os.environ.get("DATABASE_URL", "").strip()
    return PostgresAuthStore(dsn) if dsn else AuthStore()
