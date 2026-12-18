"""Deterministic ranking primitives: BM25, ONNX/CPU dense embeddings,
Reciprocal Rank Fusion (k=60) and reason-scoped Rocchio feedback.

Dense embeddings run on CPU through :mod:`fastembed` (Apache-2.0) with
``BAAI/bge-small-en-v1.5`` (384-dim, free, <$10/mo MVP) by default and the
optional ``BAAI/bge-m3`` (1024-dim) when explicitly selected.  When
``fastembed`` or its model weights are not available — CI, offline dev, or a
zero-download deployment — the same interface falls back to a deterministic
feature-hashed vector so fusion and feedback code keep working.  The fallback is
always labelled in :attr:`EmbeddingProvider.backend`; it is never presented as a
neural embedding.
"""

from __future__ import annotations

import hashlib
import math
import os
import re
from collections import Counter
from dataclasses import dataclass, field
from typing import Any, Iterable, Mapping, Sequence

RRF_K = 60
_TOKEN_RE = re.compile(r"[a-z0-9+#.]+")
_STOPWORDS = frozenset(
    {
        "a", "an", "and", "are", "as", "at", "be", "by", "for", "from", "in",
        "is", "it", "of", "on", "or", "that", "the", "to", "was", "were", "with",
    }
)

#: Supported CPU embedding models and their vector widths.
EMBEDDING_MODELS: dict[str, int] = {
    "BAAI/bge-small-en-v1.5": 384,
    "BAAI/bge-m3": 1024,
}
DEFAULT_EMBEDDING_MODEL = "BAAI/bge-small-en-v1.5"
DENSE_DIM = EMBEDDING_MODELS[DEFAULT_EMBEDDING_MODEL]


def tokenize(text: str) -> list[str]:
    """Lowercase alphanumeric tokens with a small stopword filter."""
    return [tok for tok in _TOKEN_RE.findall((text or "").lower()) if tok not in _STOPWORDS and len(tok) > 1]


class BM25:
    """Okapi BM25 (Robertson/Sparck Jones) with standard defaults."""

    def __init__(self, k1: float = 1.5, b: float = 0.75) -> None:
        self.k1 = k1
        self.b = b
        self._docs: list[list[str]] = []
        self._df: Counter[str] = Counter()
        self._avgdl = 0.0

    def fit(self, documents: Sequence[str]) -> "BM25":
        self._docs = [tokenize(doc) for doc in documents]
        self._df = Counter()
        for tokens in self._docs:
            self._df.update(set(tokens))
        total = sum(len(tokens) for tokens in self._docs)
        self._avgdl = total / len(self._docs) if self._docs else 0.0
        return self

    def _idf(self, term: str) -> float:
        n = len(self._docs)
        if n == 0:
            return 0.0
        df = self._df.get(term, 0)
        return math.log(1.0 + (n - df + 0.5) / (df + 0.5))

    def score(self, query: str) -> list[float]:
        q = tokenize(query)
        scores: list[float] = []
        for tokens in self._docs:
            if not tokens or not q:
                scores.append(0.0)
                continue
            counts = Counter(tokens)
            dl = len(tokens)
            total = 0.0
            for term in q:
                freq = counts.get(term, 0)
                if not freq:
                    continue
                denom = freq + self.k1 * (1.0 - self.b + self.b * dl / self._avgdl if self._avgdl else 1.0)
                total += self._idf(term) * (freq * (self.k1 + 1.0)) / denom
            scores.append(total)
        return scores

    def rank(self, query: str) -> list[int]:
        scores = self.score(query)
        return sorted(range(len(scores)), key=lambda i: (-scores[i], i))


# ---------------------------------------------------------------------------
# Dense-vector interface (ONNX/CPU fastembed, hashed fallback)
# ---------------------------------------------------------------------------


class EmbeddingProvider:
    """CPU embedding interface with an offline, dependency-free fallback.

    The neural backend is optional.  Set ``EMBEDDING_BACKEND=fastembed`` (the
    default when ``fastembed`` imports) or inject a custom ``encoder`` callable.
    ``BAAI/bge-small-en-v1.5`` is the cost-optimised 384-dim default;
    ``BAAI/bge-m3`` is the optional 1024-dim multilingual model.
    """

    def __init__(
        self,
        model_name: str = DEFAULT_EMBEDDING_MODEL,
        *,
        encoder: Any | None = None,
        allow_download: bool | None = None,
    ) -> None:
        if model_name not in EMBEDDING_MODELS:
            raise ValueError(f"embedding model must be one of {sorted(EMBEDDING_MODELS)}")
        self.model_name = model_name
        self.dimensions = EMBEDDING_MODELS[model_name]
        self._encoder = encoder
        self._backend = "hashed-fallback"
        self._load_error: str | None = None
        if self._encoder is None and os.environ.get("EMBEDDING_BACKEND", "").lower() not in {"hashed", "fallback"}:
            download = (
                os.environ.get("EMBEDDING_ALLOW_DOWNLOAD", "").lower() in {"1", "true", "yes"}
                if allow_download is None
                else allow_download
            )
            try:  # pragma: no cover - exercised only with fastembed installed
                from fastembed import TextEmbedding  # type: ignore[import-not-found]  # Apache-2.0

                self._encoder = TextEmbedding(
                    model_name=model_name,
                    # CPU-only by default; no GPU requirement for the free tier.
                    providers=["CPUExecutionProvider"],
                    local_files_only=not download,
                )
                self._backend = "fastembed"
            except Exception as exc:  # noqa: BLE001 - optional dependency/weights
                self._load_error = type(exc).__name__

    @property
    def backend(self) -> str:
        return self._backend

    def embed(self, text: str) -> list[float]:
        """Return a unit-length embedding; deterministic in every backend."""
        if self._encoder is not None:
            try:  # pragma: no cover - neural backend
                vector = next(iter(self._encoder.embed([text or ""])))
                values = [float(v) for v in vector]
                if len(values) == self.dimensions:
                    norm = math.sqrt(sum(v * v for v in values))
                    return [v / norm for v in values] if norm else values
            except Exception as exc:  # noqa: BLE001 - fall back rather than fail
                self._load_error = type(exc).__name__
                self._encoder = None
                self._backend = "hashed-fallback"
        return _hashed_embedding(text, self.dimensions)

    def dense(self, text: str) -> dict[str, float]:
        """Embedding as a sparse ``d{i}`` mapping for cosine/Rocchio helpers."""
        vector = self.embed(text)
        return {f"d{index}": value for index, value in enumerate(vector) if value}

    def as_dict(self) -> dict[str, Any]:
        return {
            "model": self.model_name,
            "dimensions": self.dimensions,
            "backend": self.backend,
            "load_error": self._load_error,
        }


def _hashed_embedding(text: str, dim: int) -> list[float]:
    vector = [0.0] * dim
    for token in tokenize(text):
        digest = hashlib.blake2b(token.encode("utf-8"), digest_size=8).digest()
        index = int.from_bytes(digest[:4], "big") % dim
        sign = 1.0 if digest[4] % 2 == 0 else -1.0
        vector[index] += sign
    norm = math.sqrt(sum(value * value for value in vector))
    return [value / norm for value in vector] if norm else vector


_DEFAULT_EMBEDDER: EmbeddingProvider | None = None


def default_embedder() -> EmbeddingProvider:
    """Process-wide embedder (loads the model once)."""
    global _DEFAULT_EMBEDDER
    if _DEFAULT_EMBEDDER is None:
        model = os.environ.get("EMBEDDING_MODEL", DEFAULT_EMBEDDING_MODEL).strip()
        _DEFAULT_EMBEDDER = EmbeddingProvider(model or DEFAULT_EMBEDDING_MODEL)
    return _DEFAULT_EMBEDDER


def embed_text(text: str, *, model_name: str = DEFAULT_EMBEDDING_MODEL) -> list[float]:
    """Convenience wrapper used by ingestion/backfill jobs."""
    if model_name == DEFAULT_EMBEDDING_MODEL:
        return default_embedder().embed(text)
    return EmbeddingProvider(model_name).embed(text)


def dense_vector(text: str, dim: int = DENSE_DIM) -> dict[str, float]:
    """Embedding as a sparse map, using the configured CPU model by default."""
    if dim == DENSE_DIM:
        return default_embedder().dense(text)
    return {f"d{i}": v for i, v in enumerate(_hashed_embedding(text, dim)) if v}


def cosine(a: Mapping[str, float], b: Mapping[str, float]) -> float:
    if not a or not b:
        return 0.0
    keys = set(a) & set(b)
    dot = sum(a[k] * b[k] for k in keys)
    na = math.sqrt(sum(v * v for v in a.values()))
    nb = math.sqrt(sum(v * v for v in b.values()))
    return dot / (na * nb) if na and nb else 0.0


# ---------------------------------------------------------------------------
# Reciprocal Rank Fusion
# ---------------------------------------------------------------------------


def reciprocal_rank_fusion(rankings: Sequence[Sequence[Any]], *, k: int = RRF_K) -> list[tuple[Any, float]]:
    """Fuse multiple ordered ID lists into one stable ranking.

    Ties are broken by first appearance, then by the string form of the ID, so
    results are reproducible across runs and processes.
    """
    if k <= 0:
        raise ValueError("k must be positive")
    scores: dict[Any, float] = {}
    first_seen: dict[Any, int] = {}
    order = 0
    for ranking in rankings:
        for position, item in enumerate(ranking, start=1):
            scores[item] = scores.get(item, 0.0) + 1.0 / (k + position)
            if item not in first_seen:
                first_seen[item] = order
                order += 1
    return sorted(scores.items(), key=lambda pair: (-pair[1], first_seen[pair[0]], str(pair[0])))


# ---------------------------------------------------------------------------
# Reason-scoped Rocchio feedback
# ---------------------------------------------------------------------------

#: Only content-relevant reasons may move the content query vector.  Other
#: reasons are recorded under their own scope so they never poison relevance.
REASON_SCOPES: dict[str, str] = {
    "relevance": "content",
    "content_fit": "content",
    "skill_match": "content",
    "location": "location",
    "salary": "compensation",
    "company": "employer",
}


@dataclass
class RocchioUpdate:
    query_vector: dict[str, float]
    applied_scope: str
    delta: dict[str, float] = field(default_factory=dict)

    def as_dict(self) -> dict[str, Any]:
        return {
            "query_vector": dict(self.query_vector),
            "applied_scope": self.applied_scope,
            "delta": dict(self.delta),
        }


def _mean_vectors(vectors: Sequence[Mapping[str, float]]) -> dict[str, float]:
    if not vectors:
        return {}
    acc: dict[str, float] = {}
    for vector in vectors:
        for key, value in vector.items():
            acc[key] = acc.get(key, 0.0) + value
    count = len(vectors)
    return {key: value / count for key, value in acc.items()}


def rocchio_update(
    query_vector: Mapping[str, float],
    positive_docs: Sequence[Mapping[str, float]],
    negative_docs: Sequence[Mapping[str, float]],
    *,
    reason: str = "relevance",
    weights: tuple[float, float, float] = (1.0, 0.8, 0.15),
    reason_scopes: Mapping[str, str] | None = None,
) -> RocchioUpdate:
    """Update a query vector, but only for content-scoped feedback reasons.

    ``reason`` is resolved through ``reason_scopes``.  A location/salary/other
    reason produces a delta in its own scope and leaves the content vector
    untouched.  Weights are (original, positive, negative).
    """
    scopes = dict(REASON_SCOPES)
    if reason_scopes:
        scopes.update(reason_scopes)
    scope = scopes.get(reason, reason)
    a, b, c = weights

    pos_mean = _mean_vectors(positive_docs)
    neg_mean = _mean_vectors(negative_docs)
    delta: dict[str, float] = {}
    for key in set(pos_mean) | set(neg_mean):
        delta[key] = b * pos_mean.get(key, 0.0) - c * neg_mean.get(key, 0.0)

    if scope != "content":
        return RocchioUpdate(query_vector=dict(query_vector), applied_scope=scope, delta=delta)

    updated: dict[str, float] = {}
    for key in set(query_vector) | set(delta):
        updated[key] = a * query_vector.get(key, 0.0) + delta.get(key, 0.0)
    norm = math.sqrt(sum(value * value for value in updated.values()))
    if norm:
        updated = {key: value / norm for key, value in updated.items()}
    return RocchioUpdate(query_vector=updated, applied_scope="content", delta=delta)


def apply_feedback(
    query: str,
    feedback: Iterable[Mapping[str, Any]],
    *,
    reason_scopes: Mapping[str, str] | None = None,
) -> dict[str, float]:
    """Fold a batch of feedback events into a content query vector.

    Each event: ``{"job_text": str, "reason": str, "label": "positive"|"negative"}``.
    Only ``content``-scoped reasons are applied (sequentially).
    """
    vector = dense_vector(query)
    positives: list[dict[str, float]] = []
    negatives: list[dict[str, float]] = []
    for event in feedback:
        reason = str(event.get("reason", "relevance"))
        scopes = dict(REASON_SCOPES)
        if reason_scopes:
            scopes.update(reason_scopes)
        if scopes.get(reason, reason) != "content":
            continue
        text = str(event.get("job_text", ""))
        if event.get("label") == "positive":
            positives.append(dense_vector(text))
        elif event.get("label") == "negative":
            negatives.append(dense_vector(text))
    if positives or negatives:
        vector = rocchio_update(
            vector, positives, negatives, reason="relevance", reason_scopes=reason_scopes
        ).query_vector
    return vector


# ---------------------------------------------------------------------------
# End-to-end helper
# ---------------------------------------------------------------------------


_DATA_ROLE_TERMS = (
    "data", "analytics", "bi", "ml", "machine learning",
    "business intelligence", "analytics engineer", "data engineer",
)
_SWE_CONFLICT_TERMS = (
    "full stack", "frontend", "ios", "android", "devops", "sre",
    "embedded", "backend", "software engineer", "mobile",
)


def _passes_query_and_role_gate(job, query, wanted_roles, mode="matched"):
    """Reject jobs that conflict with the requested role family or lack query tokens."""
    title = str(job.get("title") or "").lower()
    body = " ".join(
        str(job.get(field) or "") for field in ("title", "company", "skills", "description", "location_text")
    ).lower()
    wanted_text = " ".join([query or "", *(str(r) for r in (wanted_roles or []))]).lower()
    targets_data = any(term in wanted_text for term in _DATA_ROLE_TERMS)

    q = (query or "").strip()
    if q:
        q_tokens = tokenize(q)
        haystack_tokens = set(tokenize(title + " " + body))
        if q_tokens and not (set(q_tokens) & haystack_tokens):
            return False

    if targets_data:
        for term in _SWE_CONFLICT_TERMS:
            if term in title and term not in wanted_text:
                return False
    return True


def seniority_label(title: str) -> str:
    """Display label for the seniority implied by a job title (or 'Unspecified').

    Mirrors ``com.jobradar.app.data.seniorityLabel`` in the Android client.
    """
    lower = (title or "").lower()
    options = [
        ("intern", "Intern"),
        ("graduate", "Graduate"),
        ("junior", "Junior"),
        ("mid", "Mid"),
        ("intermediate", "Mid"),
        ("senior", "Senior"),
        ("staff", "Staff"),
        ("lead", "Lead"),
        ("principal", "Principal"),
        ("head", "Head"),
        ("director", "Director"),
        ("chief", "Chief"),
        ("vp", "VP"),
    ]
    ranks = {
        "intern": 0, "graduate": 1, "junior": 1, "mid": 2, "intermediate": 2,
        "senior": 3, "staff": 4, "lead": 4, "principal": 5, "head": 6,
        "director": 6, "chief": 7, "vp": 7,
    }
    best_label = "Unspecified"
    best_rank = -1
    for word, label in options:
        if re.search(r"\b" + re.escape(word) + r"\b", lower):
            rank = ranks.get(word, 0)
            if rank > best_rank:
                best_rank = rank
                best_label = label
    return best_label


def rank_search_results(
    *,
    query: str,
    roles: Sequence[str],
    skills: Sequence[str],
    jobs: Sequence[Mapping[str, Any]],
    work_modes: Sequence[str] = (),
    employment_types: Sequence[str] = (),
    remote_scopes: Sequence[str] = (),
    seniorities: Sequence[str] = (),
    posted_within_days: int = 0,
    country: str | None = None,
    city: str | None = None,
    location: str | None = None,
    closing_soon: bool = False,
    now: Any | None = None,
    limit: int | None = None,
    mode: str = "matched",
) -> list[dict[str, Any]]:
    """Rank catalog jobs with the hybrid search score used by ``/jobs/search``.

    Combines BM25 over the posting text, CPU dense similarity, explicit skill
    overlap, target-title overlap, metadata match and recency.  Known metadata
    mismatches are filtered out; unknown values stay visible (and score lower)
    rather than silently hiding a posting whose mode was never published.
    """
    from datetime import datetime, timezone

    current = now or datetime.now(timezone.utc)
    wanted_modes = {str(mode).lower() for mode in work_modes if str(mode).strip()}
    wanted_types = {str(emp).lower() for emp in employment_types if str(emp).strip()}
    wanted_remote_scopes = {str(s).strip().upper() for s in remote_scopes if str(s).strip()}
    wanted_seniorities = {str(s).strip() for s in seniorities if str(s).strip()}
    try:
        posted_days = int(posted_within_days or 0)
    except (TypeError, ValueError):
        posted_days = 0
    if posted_days < 0:
        posted_days = 0
    wanted_country = (country or "").strip().upper()
    wanted_city = (city or "").strip().lower()
    location_terms = [term for term in tokenize(location or "") if len(term) > 1]
    wanted_skills = [skill for skill in skills if str(skill).strip()]
    wanted_roles = [role for role in roles if str(role).strip()]
    query_text = " ".join([*(str(role) for role in wanted_roles), query or "", *(str(skill) for skill in wanted_skills)]).strip()

    candidate_ids: list[str] = []
    texts: list[str] = []
    filtered: list[Mapping[str, Any]] = []
    for job in jobs:
        if not _passes_query_and_role_gate(job, query, wanted_roles, "matched"):
            continue
        work_mode = str(job.get("work_mode") or "unknown").lower()
        employment_type = str(job.get("employment_type") or "unknown").lower()
        job_country = str(job.get("country") or "").upper()
        if wanted_modes and work_mode not in wanted_modes and work_mode != "unknown":
            continue
        if wanted_types and employment_type not in wanted_types and employment_type != "unknown":
            continue
        if wanted_remote_scopes:
            from .. import contracts as _contracts
            from . import remote_scope as _remote_scope

            supplied_scope = str(job.get("remote_scope") or "").strip().upper()
            if supplied_scope:
                job_scope = _contracts.remote_scope(supplied_scope).value
            else:
                reach = _remote_scope.remote_scope_from_text(
                    location_text=str(job.get("location_text") or ""),
                    description=str(job.get("description") or ""),
                    work_mode=str(job.get("work_mode") or ""),
                    remote=bool(job.get("remote")) or str(job.get("work_mode") or "").lower() == "remote",
                )
                job_scope = reach["scope"]
            if job_scope not in wanted_remote_scopes:
                continue
        if wanted_seniorities:
            if seniority_label(str(job.get("title") or "")) not in wanted_seniorities:
                continue
        if posted_days > 0:
            hours_ago = 24.0
            posted_at_val = job.get("posted_at")
            if isinstance(posted_at_val, str):
                try:
                    dt = datetime.fromisoformat(posted_at_val.replace("Z", "+00:00"))
                    if dt.tzinfo is None:
                        dt = dt.replace(tzinfo=timezone.utc)
                    hours_ago = max(0.0, (current - dt).total_seconds() / 3600.0)
                except ValueError:
                    hours_ago = 24.0
            elif isinstance(posted_at_val, datetime):
                dt = posted_at_val
                if dt.tzinfo is None:
                    dt = dt.replace(tzinfo=timezone.utc)
                hours_ago = max(0.0, (current - dt).total_seconds() / 3600.0)
            if hours_ago > posted_days * 24:
                continue
        if wanted_country:
            from . import remote_scope
            from .job_index import country_name_for

            wanted_cname = country_name_for(wanted_country).strip().lower()
            job_cname = str(job.get("country_name") or "").strip().lower()
            job_loc_low = str(job.get("location_text") or "").lower()
            is_global_remote = job_country in {"", "GLOBAL_REMOTE", "WORLDWIDE"}
            if job_country and not is_global_remote:
                if job_country != wanted_country:
                    continue
            else:
                # A remote row with no country can still cover the filter:
                # "Worldwide" covers every country, an explicit region or
                # country list covers only its members. Unknown reach stays
                # visible as unknown only when no country filter applies.
                supplied_scope = str(job.get("remote_scope") or "").strip().upper()
                if supplied_scope in {"WORLDWIDE", "REGION", "COUNTRY"}:
                    reach_scope = supplied_scope
                    reach_countries = job.get("remote_countries") or []
                else:
                    reach = remote_scope.remote_scope_from_text(
                        location_text=str(job.get("location_text") or ""),
                        description=str(job.get("description") or ""),
                        work_mode=str(job.get("work_mode") or ""),
                        remote=bool(job.get("remote")) or work_mode == "remote",
                    )
                    reach_scope = reach["scope"]
                    reach_countries = reach["countries"]
                covered = remote_scope.covers_country(
                    reach_scope, reach_countries, wanted_country
                )
                if covered is True:
                    pass
                elif covered is False:
                    continue
                elif not (wanted_cname and (job_cname == wanted_cname or wanted_cname in job_loc_low)):
                    continue
        job_city = str(job.get("city_name") or "").strip().lower()
        job_location_text = str(job.get("location_text") or "").lower()
        if wanted_city and mode != "matched":
            # Strict city filter when the user picked one; remote rows stay
            # visible only when the location text names the same city.
            # Matched mode keeps nearby and remote rows visible for ranking.
            if job_city:
                if job_city != wanted_city:
                    continue
            elif wanted_city not in job_location_text:
                continue
        # Expired postings never belong in results, even without a filter.
        closing_raw = job.get("closing_at") or job.get("expires_at")
        closing_dt = closing_raw
        if isinstance(closing_raw, str) and closing_raw.strip():
            try:
                closing_dt = datetime.fromisoformat(closing_raw.replace("Z", "+00:00"))
            except ValueError:
                closing_dt = None
        if isinstance(closing_dt, datetime):
            if closing_dt.tzinfo is None:
                closing_dt = closing_dt.replace(tzinfo=timezone.utc)
            if (closing_dt - current).total_seconds() < 0:
                continue
        if closing_soon:
            closing = job.get("closing_at") or job.get("expires_at")
            if isinstance(closing, str):
                try:
                    closing = datetime.fromisoformat(closing.replace("Z", "+00:00"))
                except ValueError:
                    closing = None
            if isinstance(closing, datetime):
                if closing.tzinfo is None:
                    closing = closing.replace(tzinfo=timezone.utc)
                days_left = (closing - current).total_seconds() / 86400.0
                if days_left < 0 or days_left > 21:
                    continue
            else:
                continue
        filtered.append(job)
        candidate_ids.append(str(job.get("id") or job.get("canonical_url") or job.get("job_url") or len(candidate_ids)))
        texts.append(
            " ".join(
                str(job.get(field) or "")
                for field in ("title", "company", "location_text", "description")
            )
        )

    if not filtered:
        return []

    lexical_scores = BM25().fit(texts).score(query_text) if query_text else [0.0] * len(texts)
    max_lexical = max(lexical_scores) or 1.0
    query_vector = dense_vector(query_text) if query_text else {}
    semantic_scores = [max(0.0, cosine(query_vector, dense_vector(text))) for text in texts]

    results: list[dict[str, Any]] = []
    for position, job in enumerate(filtered):
        text_lower = texts[position].lower()
        title_tokens = set(tokenize(str(job.get("title") or "")))
        title_hits = sum(
            1
            for role in wanted_roles
            if any(token in title_tokens for token in tokenize(role))
        )
        title_match = title_hits / len(wanted_roles) if wanted_roles else 0.0
        matched_skills = [
            skill
            for skill in wanted_skills
            if all(token in text_lower for token in tokenize(str(skill))) and tokenize(str(skill))
        ]
        skill_match = len(matched_skills) / len(wanted_skills) if wanted_skills else 0.0

        meta = 0.0
        if wanted_modes and str(job.get("work_mode") or "").lower() in wanted_modes:
            meta += 0.5
        if wanted_types and str(job.get("employment_type") or "").lower() in wanted_types:
            meta += 0.25
        job_location = str(job.get("location_text") or "").lower()
        if location_terms and all(term in job_location for term in location_terms):
            meta += 0.25
        if wanted_country and str(job.get("country") or "").upper() == wanted_country:
            meta += 0.25
        if wanted_city and (
            job_city == wanted_city or wanted_city in job_location_text
        ):
            meta += 0.25
        meta = min(meta, 1.0)

        recency = 0.0
        posted_at = job.get("posted_at")
        if isinstance(posted_at, str):
            try:
                posted_at = datetime.fromisoformat(posted_at.replace("Z", "+00:00"))
            except ValueError:
                posted_at = None
        if isinstance(posted_at, datetime):
            if posted_at.tzinfo is None:
                posted_at = posted_at.replace(tzinfo=timezone.utc)
            age_days = max(0.0, (current - posted_at).total_seconds() / 86400.0)
            recency = max(0.0, 1.0 - age_days / 60.0)

        lexical = lexical_scores[position] / max_lexical
        semantic = semantic_scores[position]
        score = (
            0.40 * lexical
            + 0.18 * semantic
            + 0.10 * skill_match
            + 0.22 * title_match
            + 0.06 * meta
            + 0.04 * recency
        )

        reasons: list[str] = []
        if title_match >= 0.5:
            reasons.append("target title match")
        if matched_skills:
            reasons.append(f"{len(matched_skills)}/{len(wanted_skills)} skills matched")
        if semantic >= 0.30:
            reasons.append(f"semantic similarity {semantic:.2f}")
        if wanted_modes and str(job.get("work_mode") or "").lower() in wanted_modes:
            reasons.append(f"{job.get('work_mode')} role")
        if wanted_types and str(job.get("employment_type") or "").lower() in wanted_types:
            reasons.append(f"{job.get('employment_type')} employment")
        if wanted_country and str(job.get("country") or "").upper() == wanted_country:
            reasons.append(f"country {wanted_country}")
        if wanted_city and str(job.get("city_name") or "").strip().lower() == wanted_city:
            reasons.append(f"city {wanted_city}")
        if location_terms and all(term in job_location for term in location_terms):
            reasons.append("location match")
        if recency > 0.8:
            reasons.append("posted in the last two weeks")

        entry = dict(job)
        entry["id"] = candidate_ids[position]
        entry["match_score"] = round(min(1.0, score) * 100, 1)
        entry["match_reasons"] = reasons or ["catalog match"]
        results.append(entry)

    results.sort(key=lambda item: (-item["match_score"], str(item["id"])))
    if (query or "").strip() or wanted_roles:
        filtered = [r for r in results if (r.get("match_score") or 0) / 100.0 >= 0.18]
        # Never return an empty feed solely because of the score cutoff: fall
        # back to the top-scored candidates instead.
        if filtered:
            results = filtered
    return results[:limit] if limit else results


def rank_jobs(
    query: str,
    jobs: Sequence[Mapping[str, Any]],
    *,
    feedback: Iterable[Mapping[str, Any]] | None = None,
    text_field: str = "text",
) -> list[tuple[Any, float]]:
    """Fuse BM25 and dense ranks into a single deterministic order.

    ``jobs`` items need an ``id`` and a text field.  Feedback events use the
    same shape as ``apply_feedback`` with an additional ``job_id``.
    """
    ids = [job["id"] for job in jobs]
    texts = [str(job.get(text_field, "")) for job in jobs]
    bm25 = BM25().fit(texts)
    lexical = [ids[i] for i in bm25.rank(query)]

    query_vector = dense_vector(query)
    if feedback is not None:
        query_vector = apply_feedback(query, feedback)
    semantic_scores = [cosine(query_vector, dense_vector(text)) for text in texts]
    semantic = [ids[i] for i in sorted(range(len(ids)), key=lambda i: (-semantic_scores[i], i))]

    return reciprocal_rank_fusion([lexical, semantic], k=RRF_K)
