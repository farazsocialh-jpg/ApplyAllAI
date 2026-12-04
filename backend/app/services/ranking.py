"""Deterministic ranking primitives: BM25, a dense-vector placeholder,
Reciprocal Rank Fusion (k=60) and reason-scoped Rocchio feedback.

Everything is pure stdlib and deterministic, so it is testable without a vector
database, an embedding service or network access.  The dense "vector" is a
feature-hashed placeholder: swap ``dense_vector`` for a real embedding function
when the self-hosted embedding service is available, leaving the fusion and
feedback code unchanged.
"""

from __future__ import annotations

import hashlib
import math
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
# Dense-vector placeholder (deterministic feature hashing)
# ---------------------------------------------------------------------------


DENSE_DIM = 64


def dense_vector(text: str, dim: int = DENSE_DIM) -> dict[str, float]:
    """Sparse deterministic hashed vector, suitable for cosine similarity."""
    vector: dict[str, float] = {}
    for token in tokenize(text):
        digest = hashlib.blake2b(token.encode("utf-8"), digest_size=8).digest()
        index = int.from_bytes(digest[:4], "big") % dim
        sign = 1.0 if digest[4] % 2 == 0 else -1.0
        key = f"d{index}"
        vector[key] = vector.get(key, 0.0) + sign
    norm = math.sqrt(sum(value * value for value in vector.values()))
    if norm:
        vector = {key: value / norm for key, value in vector.items()}
    return vector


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


def rank_jobs(
    query: str,
    jobs: Sequence[Mapping[str, Any]],
    *,
    feedback: Iterable[Mapping[str, Any]] | None = None,
    text_field: str = "text",
) -> list[tuple[Any, float]]:
    """Fuse BM25 and dense-placeholdter ranks into a single deterministic order.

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
