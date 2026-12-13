"""Tenant-scoped object storage (MinIO / Cloudflare R2) with presigned URLs.

Every key is forced under ``tenants/{uid}/`` and is content-addressed by a short
SHA-256 prefix, so a caller cannot overwrite another tenant's object, traverse
directories, or leak a filename into a shared prefix.  Downloads use 15-minute
pre-signed URLs (``PRESIGN_TTL_SECONDS``, hard-capped at 900s).

``boto3`` is optional and imported lazily; :class:`InMemoryObjectStore` keeps the
export path working offline (tests, CI) without pretending to be S3.
"""

from __future__ import annotations

import hashlib
import os
import re
import threading
import time
import uuid
from dataclasses import dataclass
from typing import Any, Mapping

PRESIGN_TTL_SECONDS = 15 * 60
TENANT_PREFIX = "tenants"

_SAFE_NAME_RE = re.compile(r"[^A-Za-z0-9._-]+")


class ObjectKeyError(ValueError):
    """Invalid tenant, kind or object name."""


def _tenant(uid: str) -> str:
    value = re.sub(r"[^A-Za-z0-9._-]+", "_", str(uid or "").strip())
    if not value:
        raise ObjectKeyError("tenant id is required")
    return value[:128]


def object_key(
    *,
    user_id: str,
    kind: str = "cv",
    name: str = "",
    content: bytes | None = None,
) -> str:
    """Build ``tenants/{uid}/{kind}/{sha}-{safe-name}`` (no traversal possible)."""
    tenant = _tenant(user_id)
    safe_kind = _SAFE_NAME_RE.sub("-", str(kind or "cv").strip().lower()).strip("-") or "cv"
    safe_name = _SAFE_NAME_RE.sub("-", str(name or "document").strip()).strip("-") or "document"
    safe_name = safe_name[:96]
    digest_source = content if content is not None else safe_name.encode("utf-8")
    digest = hashlib.sha256(digest_source).hexdigest()[:16]
    key = f"{TENANT_PREFIX}/{tenant}/{safe_kind}/{digest}-{safe_name}"
    if ".." in key or key.startswith("/"):
        raise ObjectKeyError("invalid object key")
    return key


def tenant_prefix(user_id: str) -> str:
    return f"{TENANT_PREFIX}/{_tenant(user_id)}/"


@dataclass(frozen=True)
class StoredObject:
    key: str
    size: int
    etag: str
    content_type: str = "application/octet-stream"

    def as_dict(self) -> dict[str, Any]:
        return {
            "key": self.key,
            "size": self.size,
            "etag": self.etag,
            "content_type": self.content_type,
        }


@dataclass(frozen=True)
class PresignedUrl:
    url: str
    key: str
    expires_in: int

    def as_dict(self) -> dict[str, Any]:
        return {"url": self.url, "key": self.key, "expires_in": self.expires_in}


class InMemoryObjectStore:
    """Offline stand-in with the same contract as the S3 store."""

    backend = "memory"

    def __init__(self, bucket: str = "local") -> None:
        self.bucket = bucket
        self._objects: dict[str, tuple[bytes, str]] = {}
        self._lock = threading.Lock()

    def put(self, key: str, data: bytes, *, content_type: str = "application/octet-stream") -> StoredObject:
        with self._lock:
            self._objects[key] = (bytes(data), content_type)
        return StoredObject(key, len(data), hashlib.md5(data, usedforsecurity=False).hexdigest(), content_type)

    def get(self, key: str) -> bytes:
        with self._lock:
            stored = self._objects.get(key)
        if stored is None:
            raise KeyError(key)
        return stored[0]

    def delete(self, key: str) -> bool:
        with self._lock:
            return self._objects.pop(key, None) is not None

    def exists(self, key: str) -> bool:
        with self._lock:
            return key in self._objects

    def presigned_get(self, key: str, *, expires_in: int = PRESIGN_TTL_SECONDS) -> PresignedUrl:
        ttl = max(1, min(int(expires_in), PRESIGN_TTL_SECONDS))
        if not self.exists(key):
            raise KeyError(key)
        return PresignedUrl(
            f"memory://{self.bucket}/{key}?expires={ttl}", key, ttl
        )

    def presigned_put(self, key: str, *, expires_in: int = PRESIGN_TTL_SECONDS) -> PresignedUrl:
        ttl = max(1, min(int(expires_in), PRESIGN_TTL_SECONDS))
        return PresignedUrl(f"memory://{self.bucket}/{key}?expires={ttl}&method=PUT", key, ttl)


class S3ObjectStore:
    """boto3-backed MinIO/R2 store (imported lazily)."""

    backend = "s3"

    def __init__(
        self,
        *,
        endpoint: str,
        bucket: str,
        access_key: str,
        secret_key: str,
        region: str = "auto",
        client: Any | None = None,
    ) -> None:
        self.endpoint = endpoint
        self.bucket = bucket
        self._client = client or self._build_client(endpoint, access_key, secret_key, region)

    @staticmethod
    def _build_client(endpoint: str, access_key: str, secret_key: str, region: str) -> Any:
        import boto3  # type: ignore[import-not-found]  # lazy, Apache-2.0

        return boto3.client(
            "s3",
            endpoint_url=endpoint,
            aws_access_key_id=access_key,
            aws_secret_access_key=secret_key,
            region_name=region,
        )

    def put(self, key: str, data: bytes, *, content_type: str = "application/octet-stream") -> StoredObject:
        self._client.put_object(Bucket=self.bucket, Key=key, Body=data, ContentType=content_type)
        return StoredObject(
            key, len(data), hashlib.md5(data, usedforsecurity=False).hexdigest(), content_type
        )

    def get(self, key: str) -> bytes:
        response = self._client.get_object(Bucket=self.bucket, Key=key)
        return response["Body"].read()

    def delete(self, key: str) -> bool:
        self._client.delete_object(Bucket=self.bucket, Key=key)
        return True

    def exists(self, key: str) -> bool:
        try:
            self._client.head_object(Bucket=self.bucket, Key=key)
            return True
        except Exception:  # noqa: BLE001 - head_object raises ClientError for 404
            return False

    def presigned_get(self, key: str, *, expires_in: int = PRESIGN_TTL_SECONDS) -> PresignedUrl:
        ttl = max(1, min(int(expires_in), PRESIGN_TTL_SECONDS))
        url = self._client.generate_presigned_url(
            "get_object", Params={"Bucket": self.bucket, "Key": key}, ExpiresIn=ttl
        )
        return PresignedUrl(url, key, ttl)

    def presigned_put(self, key: str, *, expires_in: int = PRESIGN_TTL_SECONDS) -> PresignedUrl:
        ttl = max(1, min(int(expires_in), PRESIGN_TTL_SECONDS))
        url = self._client.generate_presigned_url(
            "put_object", Params={"Bucket": self.bucket, "Key": key}, ExpiresIn=ttl
        )
        return PresignedUrl(url, key, ttl)


def create_object_store(env: Mapping[str, str] | None = None) -> InMemoryObjectStore | S3ObjectStore:
    """S3 store when credentials are configured, otherwise the offline store."""
    values = env if env is not None else os.environ
    endpoint = str(values.get("S3_ENDPOINT", "")).strip()
    bucket = str(values.get("S3_BUCKET", "")).strip()
    access_key = str(values.get("S3_ACCESS_KEY", "")).strip()
    secret_key = str(values.get("S3_SECRET_KEY", "")).strip()
    if not (endpoint and bucket and access_key and secret_key):
        return InMemoryObjectStore(bucket or "local")
    try:
        return S3ObjectStore(
            endpoint=endpoint,
            bucket=bucket,
            access_key=access_key,
            secret_key=secret_key,
            region=str(values.get("S3_REGION", "auto")),
        )
    except ImportError:  # pragma: no cover - boto3 optional
        return InMemoryObjectStore(bucket)


def export_key(user_id: str, export_id: str, *, content: bytes = b"") -> str:
    """Deterministic key for a CV/cover-letter export."""
    suffix = time.strftime("%Y%m%d", time.gmtime())
    return object_key(
        user_id=user_id,
        kind="exports",
        name=f"{export_id}-{suffix}.pdf",
        content=content or export_id.encode("utf-8"),
    )


def new_export_id() -> str:
    return uuid.uuid4().hex
