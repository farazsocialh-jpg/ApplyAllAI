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


_GOOGLE_JWKS_CLIENT = None


def _google_jwks_client():
    """Cached PyJWKClient for Google's public signing keys (offline validation)."""
    global _GOOGLE_JWKS_CLIENT
    if _GOOGLE_JWKS_CLIENT is not None:
        return _GOOGLE_JWKS_CLIENT
    try:
        from jwt import PyJWKClient  # type: ignore[import-not-found]
    except Exception:  # pragma: no cover - optional dependency
        return None
    _GOOGLE_JWKS_CLIENT = PyJWKClient(
        "https://www.googleapis.com/oauth2/v3/certs", cache_keys=True, lifespan=3600
    )
    return _GOOGLE_JWKS_CLIENT


def verify_google_id_token(id_token: str) -> dict:
    """Validate a Google ID token.

    Prefers offline JWKS (RS256) validation when PyJWT is available; falls back
    to Google's tokeninfo endpoint otherwise. Raises ``ValueError`` on failure.
    Optional ``GOOGLE_CLIENT_ID`` pins the expected audience.
    """
    token = (id_token or "").strip()
    if not token or token.count(".") != 2:
        raise ValueError("invalid id_token")
    expected_aud = os.environ.get("GOOGLE_CLIENT_ID", "").strip()

    # Offline JWKS path (preferred, no per-request network call to tokeninfo).
    try:
        import jwt  # type: ignore[import-not-found]
    except Exception:  # pragma: no cover - optional dependency
        jwt = None
    if jwt is not None:
        client = _google_jwks_client()
        if client is not None:
            try:
                signing_key = client.get_signing_key_from_jwt(token)
                options = {"verify_aud": bool(expected_aud)}
                claims = jwt.decode(
                    token,
                    signing_key.key,
                    algorithms=["RS256"],
                    audience=expected_aud or None,
                    options=options,
                )
                if not isinstance(claims, dict) or not claims.get("sub") or not claims.get("email"):
                    raise ValueError("id_token missing subject or email")
                if claims.get("email_verified") not in (True, "true", "1"):
                    raise ValueError("email not verified by Google")
                return claims
            except ValueError:
                raise
            except Exception as exc:  # fall through to tokeninfo
                pass

    # Fallback: Google tokeninfo endpoint (network dependency).
    from urllib.parse import quote
    from urllib.request import Request, urlopen

    url = f"https://oauth2.googleapis.com/tokeninfo?id_token={quote(token, safe='')}"
    try:
        with urlopen(Request(url, headers={"User-Agent": "applyallai-backend/0.1"}), timeout=5) as response:
            claims = json.loads(response.read().decode("utf-8"))
    except Exception as exc:  # network / non-2xx / malformed JSON
        raise ValueError("id_token verification failed") from exc
    if not isinstance(claims, dict) or not claims.get("sub") or not claims.get("email"):
        raise ValueError("id_token missing subject or email")
    if claims.get("email_verified") not in (True, "true", "1"):
        raise ValueError("email not verified by Google")
    if expected_aud and claims.get("aud") != expected_aud:
        raise ValueError("id_token audience mismatch")
    return claims



def _login_throttle_redis() -> Any | None:
    """A Redis client when ``REDIS_URL`` is set and importable, else None."""
    url = os.environ.get("REDIS_URL", "").strip()
    if not url:
        return None
    try:
        import redis  # type: ignore[import-not-found]  # lazy, optional

        return redis.Redis.from_url(url, decode_responses=True, socket_timeout=2)
    except Exception:  # noqa: BLE001 - Redis is optional
        return None


@dataclass
class LoginThrottle:
    """Login failure tracker with temporary lockout.

    Tracks failed attempts per normalised key (e-mail). After ``max_failures``
    failures inside ``window_seconds`` the key is locked for ``lockout_seconds``.
    A successful login clears the failure history.  When a Redis client is
    given every worker shares one counter and lock; without Redis the state
    stays in this process and only single-worker deployments are safe.
    """

    def __init__(
        self,
        *,
        max_failures: int = 5,
        window_seconds: float = 900.0,
        lockout_seconds: float = 900.0,
        redis_client: Any | None = None,
    ) -> None:
        self.max_failures = max_failures
        self.window_seconds = window_seconds
        self.lockout_seconds = lockout_seconds
        self._redis = redis_client
        self.degraded = False
        self._failures: dict[str, list[float]] = {}
        self._locked_until: dict[str, float] = {}
        self._lock = threading.Lock()

    @property
    def backend(self) -> str:
        """`redis` only while the shared counter is actually usable."""
        return "redis" if self._redis is not None and not self.degraded else "memory"

    def _disable_redis(self) -> None:
        self._redis = None
        self.degraded = True

    @staticmethod
    def _key(email: str) -> str:
        return (email or "").strip().lower()

    def _now(self) -> float:
        return time.monotonic()

    def is_locked(self, email: str) -> bool:
        key = self._key(email)
        if self._redis is not None:
            try:
                return bool(self._redis.get(f"login_lock:{key}"))
            except Exception:  # noqa: BLE001 - a Redis hiccup must not block login
                self._disable_redis()
        now = self._now()
        with self._lock:
            until = self._locked_until.get(key, 0.0)
            if until > now:
                return True
            if until and until <= now:
                self._locked_until.pop(key, None)
                self._failures.pop(key, None)
            return False

    def retry_after(self, email: str) -> float:
        key = self._key(email)
        if self._redis is not None:
            try:
                ttl = self._redis.ttl(f"login_lock:{key}")
                return float(ttl) if ttl and ttl > 0 else 0.0
            except Exception:  # noqa: BLE001
                self._disable_redis()
        now = self._now()
        with self._lock:
            until = self._locked_until.get(key, 0.0)
            return max(0.0, until - now)

    def record_failure(self, email: str) -> None:
        key = self._key(email)
        if self._redis is not None:
            try:
                fkey = f"login_fail:{key}"
                count = int(self._redis.incr(fkey))
                if count == 1:
                    self._redis.expire(fkey, max(1, int(self.window_seconds)))
                if count >= self.max_failures:
                    self._redis.set(
                        f"login_lock:{key}", "1", ex=max(1, int(self.lockout_seconds))
                    )
                return
            except Exception:  # noqa: BLE001
                self._disable_redis()
        now = self._now()
        with self._lock:
            failures = [t for t in self._failures.get(key, []) if now - t <= self.window_seconds]
            failures.append(now)
            self._failures[key] = failures
            if len(failures) >= self.max_failures:
                self._locked_until[key] = now + self.lockout_seconds

    def record_success(self, email: str) -> None:
        key = self._key(email)
        if self._redis is not None:
            try:
                self._redis.delete(f"login_fail:{key}")
                self._redis.delete(f"login_lock:{key}")
                return
            except Exception:  # noqa: BLE001
                self._disable_redis()
        with self._lock:
            self._failures.pop(key, None)
            self._locked_until.pop(key, None)

    def reset(self) -> None:
        with self._lock:
            self._failures.clear()
            self._locked_until.clear()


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
        self.login_throttle = LoginThrottle(redis_client=_login_throttle_redis())

    def is_login_locked(self, email: str) -> bool:
        return self.login_throttle.is_locked(email)

    def login_retry_after(self, email: str) -> float:
        return self.login_throttle.retry_after(email)

    def record_login_failure(self, email: str) -> None:
        self.login_throttle.record_failure(email)

    def record_login_success(self, email: str) -> None:
        self.login_throttle.record_success(email)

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
        if self.login_throttle.is_locked(email):
            return None
        eh = self._email_hash(email)
        with self._lock:
            user = self._users_by_email_hash.get(eh)
        if user is None or not verify_password(password, user.password_hash):
            self.login_throttle.record_failure(email)
            return None
        self.login_throttle.record_success(email)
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

    def federated(self, email: str, full_name: str) -> tuple[str, str, str]:
        """Find or create an account verified by an external identity provider."""
        if "@" not in email:
            raise ValueError("valid email required")
        eh = self._email_hash(email)
        with self._lock:
            user = self._users_by_email_hash.get(eh)
            if user is None:
                # No password is stored for federated-only accounts.
                user = UserRecord(uuid.uuid4().hex, eh, "", full_name.strip() or email.split("@")[0])
                self._users_by_email_hash[eh] = user
        return (
            user.user_id,
            issue_jwt(user.user_id, ttl_seconds=900, token_type="access"),
            issue_jwt(user.user_id, ttl_seconds=7 * 86400, token_type="refresh"),
        )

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
        self.login_throttle = LoginThrottle(redis_client=_login_throttle_redis())

    def is_login_locked(self, email: str) -> bool:
        return self.login_throttle.is_locked(email)

    def login_retry_after(self, email: str) -> float:
        return self.login_throttle.retry_after(email)

    def record_login_failure(self, email: str) -> None:
        self.login_throttle.record_failure(email)

    def record_login_success(self, email: str) -> None:
        self.login_throttle.record_success(email)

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
        if self.login_throttle.is_locked(email):
            return None
        eh = self._email_hash(email)
        conn = self._connect()
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT user_id, password_hash FROM users WHERE email_hash = %s", (eh,)
                ).fetchone()
            if row is None:
                self.login_throttle.record_failure(email)
                return None
            user_id, ph = row
            if not verify_password(password, ph):
                self.login_throttle.record_failure(email)
                return None
            self.login_throttle.record_success(email)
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

    def federated(self, email: str, full_name: str) -> tuple[str, str, str]:
        """Find or create an account verified by an external identity provider."""
        if "@" not in email:
            raise ValueError("valid email required")
        eh = self._email_hash(email)
        conn = self._connect()
        try:
            with conn.transaction():
                row = conn.execute(
                    "SELECT user_id FROM users WHERE email_hash = %s", (eh,)
                ).fetchone()
                if row is None:
                    user_id = uuid.uuid4().hex
                    try:
                        conn.execute(
                            "INSERT INTO users (user_id, email_hash, password_hash) VALUES (%s, %s, %s)",
                            (user_id, eh, ""),
                        )
                    except Exception as exc:  # concurrent create, re-read
                        if exc.__class__.__name__ != "UniqueViolation":
                            raise
                        row = conn.execute(
                            "SELECT user_id FROM users WHERE email_hash = %s", (eh,)
                        ).fetchone()
                        if row is None:
                            raise
                        user_id = str(row[0])
                else:
                    user_id = str(row[0])
            return (
                user_id,
                issue_jwt(user_id, ttl_seconds=900, token_type="access"),
                issue_jwt(user_id, ttl_seconds=7 * 86400, token_type="refresh"),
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
