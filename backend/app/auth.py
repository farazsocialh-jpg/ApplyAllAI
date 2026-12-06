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

    def delete_user(self, user_id: str) -> bool:
        """Remove an account record; tenant data is purged by the tenant store."""
        with self._lock:
            for email_hash, user in list(self._users_by_email_hash.items()):
                if user.user_id == user_id:
                    self._users_by_email_hash.pop(email_hash, None)
                    return True
        return False


class PostgresAuthStore:
    def __init__(self, dsn: str) -> None:
        self.dsn = dsn.strip()

    @staticmethod
    def _email_hash(email: str) -> str:
        return hashlib.sha256(email.strip().lower().encode("utf-8")).hexdigest()

    def _connect(self):
        import psycopg

        return psycopg.connect(self.dsn)

    def init_schema(self) -> None:
        import psycopg

        with psycopg.connect(self.dsn) as conn:
            with conn.transaction():
                conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS users (
                        user_id TEXT PRIMARY KEY,
                        email_hash CHAR(64) UNIQUE NOT NULL,
                        password_hash TEXT NOT NULL
                    );
                    CREATE TABLE IF NOT EXISTS revoked_tokens (
                        jti TEXT PRIMARY KEY,
                        expires_at BIGINT NOT NULL
                    );
                    """
                )

    def register(self, email: str, password: str, full_name: str) -> tuple[UserRecord, str, str]:
        if "@" not in email or len(password) < 8 or not full_name.strip():
            raise ValueError("valid email, full_name, and password (>=8 chars) required")
        eh = self._email_hash(email)
        user_id = uuid.uuid4().hex
        ph = hash_password(password)
        import psycopg

        conn = self._connect()
        try:
            with conn.transaction():
                conn.execute(
                    "INSERT INTO users (user_id, email_hash, password_hash) VALUES (%s, %s, %s)",
                    (user_id, eh, ph),
                )
        except psycopg.errors.UniqueViolation as exc:  # type: ignore[attr-defined]
            raise FileExistsError("account already exists") from exc
        finally:
            conn.close()
        user = UserRecord(user_id, eh, ph, full_name.strip())
        return user, issue_jwt(user.user_id, ttl_seconds=900, token_type="access"), issue_jwt(
            user.user_id, ttl_seconds=7 * 86400, token_type="refresh"
        )

    def login(self, email: str, password: str) -> tuple[str, str, str] | None:
        eh = self._email_hash(email)
        conn = self._connect()
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT user_id, password_hash FROM users WHERE email_hash = %s", (eh,)
                ).fetchone()
            if row is None:
                return None
            user_id, ph = row
            if not verify_password(password, ph):
                return None
            return user_id, issue_jwt(user_id, ttl_seconds=900, token_type="access"), issue_jwt(
                user_id, ttl_seconds=7 * 86400, token_type="refresh"
            )
        finally:
            conn.close()

    def refresh(self, refresh_token: str) -> tuple[str, str] | None:
        payload = decode_jwt(refresh_token, expected_type="refresh")
        if payload is None:
            return None
        jti = str(payload.get("jti", ""))
        sub = str(payload.get("sub", ""))
        if not jti or not sub:
            return None
        conn = self._connect()
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT 1 FROM revoked_tokens WHERE jti = %s", (jti,)
                ).fetchone()
                if row is not None:
                    return None
                expires_at = int(payload.get("exp", time.time()))
                conn.execute(
                    "INSERT INTO revoked_tokens (jti, expires_at) VALUES (%s, %s) ON CONFLICT (jti) DO NOTHING",
                    (jti, expires_at),
                )
            return issue_jwt(sub, ttl_seconds=900, token_type="access"), issue_jwt(
                sub, ttl_seconds=7 * 86400, token_type="refresh"
            )
        finally:
            conn.close()

    def logout(self, refresh_token: str) -> None:
        payload = decode_jwt(refresh_token, expected_type="refresh")
        if payload and payload.get("jti"):
            conn = self._connect()
            try:
                with conn.transaction():
                    conn.execute(
                        "INSERT INTO revoked_tokens (jti, expires_at) VALUES (%s, %s) ON CONFLICT (jti) DO NOTHING",
                        (str(payload["jti"]), int(payload.get("exp", time.time()))),
                    )
            finally:
                conn.close()

    def delete_user(self, user_id: str) -> bool:
        """Delete the account; tenant tables cascade from ``users``."""
        conn = self._connect()
        try:
            with conn.transaction():
                result = conn.execute(
                    "DELETE FROM users WHERE user_id::text = %s", (str(user_id),)
                )
            return bool(result.rowcount)
        finally:
            conn.close()


def create_auth_store():
    import os

    dsn = os.environ.get("DATABASE_URL", "").strip()
    if dsn:
        return PostgresAuthStore(dsn)
    return AuthStore()
