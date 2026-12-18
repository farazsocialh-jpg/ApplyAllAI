"""Phase 7.1 ranking model: LambdaMART training pipeline and NDCG evaluation.

LightGBM (MIT) is optional.  When it is installed,
:func:`train_lambdamart` trains ``LGBMRanker(objective="lambdarank")``; when it
is not, a deterministic pairwise-logistic ranker with the same feature contract
is trained so the pipeline and its evaluation are exercised everywhere (CI has
no LightGBM).  The report always states which backend ran, so a fallback is
never presented as LambdaMART.
"""

from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Any, Iterable, Mapping, Sequence

FEATURE_NAMES: tuple[str, ...] = (
    "bm25",
    "dense_similarity",
    "rrf_score",
    "skill_overlap",
    "seniority_fit",
    "salary_fit",
    "location_fit",
    "freshness_days",
    "company_affinity",
)


def _feature_vector(row: Mapping[str, Any]) -> list[float]:
    vector: list[float] = []
    for name in FEATURE_NAMES:
        value = row.get(name, row.get(f"features.{name}", 0.0))
        try:
            vector.append(float(value))  # type: ignore[arg-type]
        except (TypeError, ValueError):
            vector.append(0.0)
    return vector


def ndcg_at_k(ranked_ids: Sequence[str], relevance: Mapping[str, float], k: int = 10) -> float:
    """Standard NDCG@k with exponential gain and log2 discount."""
    if k < 1:
        raise ValueError("k must be >= 1")
    gains = [float(relevance.get(str(item), 0.0)) for item in ranked_ids[:k]]
    ideal = sorted((float(v) for v in relevance.values()), reverse=True)[:k]
    dcg = sum((2**g - 1) / math.log2(index + 2) for index, g in enumerate(gains))
    idcg = sum((2**g - 1) / math.log2(index + 2) for index, g in enumerate(ideal))
    if idcg <= 0:
        return 0.0
    return round(dcg / idcg, 6)


@dataclass
class Dataset:
    rows: list[dict[str, Any]] = field(default_factory=list)

    @property
    def X(self) -> list[list[float]]:
        return [_feature_vector(row) for row in self.rows]

    @property
    def y(self) -> list[float]:
        return [float(row.get("relevance", 0.0)) for row in self.rows]

    @property
    def groups(self) -> list[int]:
        counts: dict[str, int] = {}
        for row in self.rows:
            key = str(row.get("query_id", "q"))
            counts[key] = counts.get(key, 0) + 1
        return list(counts.values())

    def __len__(self) -> int:
        return len(self.rows)


def build_dataset(rows: Iterable[Mapping[str, Any]]) -> Dataset:
    """Validate and normalise labelled rows (``relevance`` in 0..4)."""
    dataset = Dataset()
    for raw in rows:
        row = dict(raw)
        try:
            relevance = float(row.get("relevance", 0))
        except (TypeError, ValueError) as exc:
            raise ValueError("relevance must be numeric") from exc
        if relevance < 0:
            raise ValueError("relevance must be >= 0")
        row["relevance"] = min(relevance, 4.0)
        row.setdefault("query_id", "q")
        row.setdefault("id", f"r{len(dataset.rows)}")
        dataset.rows.append(row)
    if not dataset.rows:
        raise ValueError("dataset is empty")
    return dataset


def _sigmoid(value: float) -> float:
    if value >= 0:
        z = math.exp(-value)
        return 1 / (1 + z)
    z = math.exp(value)
    return z / (1 + z)


class PairwiseLogisticRanker:
    """Deterministic fallback ranker: pairwise logistic SGD on feature diffs."""

    backend = "pairwise_logistic"

    def __init__(self, *, learning_rate: float = 0.15, iterations: int = 300, l2: float = 1e-4) -> None:
        self.learning_rate = float(learning_rate)
        self.iterations = int(iterations)
        self.l2 = float(l2)
        self.weights: list[float] = [0.0] * len(FEATURE_NAMES)

    def fit(self, dataset: Dataset) -> "PairwiseLogisticRanker":
        pairs: list[tuple[list[float], list[float]]] = []
        by_query: dict[str, list[dict[str, Any]]] = {}
        for row in dataset.rows:
            by_query.setdefault(str(row.get("query_id", "q")), []).append(row)
        for group in by_query.values():
            ordered = sorted(group, key=lambda r: (-float(r.get("relevance", 0)), str(r.get("id", ""))))
            for i in range(len(ordered)):
                for j in range(i + 1, len(ordered)):
                    if float(ordered[i].get("relevance", 0)) > float(ordered[j].get("relevance", 0)):
                        pairs.append((_feature_vector(ordered[i]), _feature_vector(ordered[j])))
        if not pairs:
            raise ValueError("dataset has no labelled preference pairs")

        weights = self.weights
        for _ in range(self.iterations):
            for positive, negative in pairs:
                diff = [p - n for p, n in zip(positive, negative)]
                margin = sum(w * d for w, d in zip(weights, diff))
                gradient = (1 - _sigmoid(margin))
                for index, delta in enumerate(diff):
                    weights[index] += self.learning_rate * gradient * delta - self.l2 * weights[index]
        return self

    def predict(self, row: Mapping[str, Any]) -> float:
        vector = _feature_vector(row)
        return float(sum(w * v for w, v in zip(self.weights, vector)))

    def feature_importances(self) -> dict[str, float]:
        return {
            name: round(abs(weight), 6)
            for name, weight in sorted(
                zip(FEATURE_NAMES, self.weights), key=lambda item: -abs(item[1])
            )
        }

    def rank(self, rows: Sequence[Mapping[str, Any]]) -> list[str]:
        scored = [(str(row.get("id", index)), self.predict(row)) for index, row in enumerate(rows)]
        scored.sort(key=lambda item: (-item[1], item[0]))
        return [identifier for identifier, _ in scored]

    def to_dict(self) -> dict[str, Any]:
        return {
            "backend": self.backend,
            "features": list(FEATURE_NAMES),
            "weights": [round(w, 8) for w in self.weights],
        }


class LightGBMLambdaMART:
    """Thin wrapper over ``lightgbm.LGBMRanker`` (imported lazily)."""

    backend = "lightgbm_lambdarank"

    def __init__(self, *, n_estimators: int = 120, learning_rate: float = 0.08) -> None:
        self.n_estimators = int(n_estimators)
        self.learning_rate = float(learning_rate)
        self._model: Any = None

    def fit(self, dataset: Dataset) -> "LightGBMLambdaMART":
        from lightgbm import LGBMRanker  # type: ignore[import-not-found]  # lazy, MIT

        self._model = LGBMRanker(
            objective="lambdarank",
            n_estimators=self.n_estimators,
            learning_rate=self.learning_rate,
            label_gain=[0, 1, 3, 7, 15],
            verbosity=-1,
        )
        self._model.fit(dataset.X, dataset.y, group=dataset.groups)
        return self

    def predict(self, row: Mapping[str, Any]) -> float:
        if self._model is None:
            raise RuntimeError("model is not fitted")
        return float(self._model.predict([_feature_vector(row)])[0])

    def feature_importances(self) -> dict[str, float]:
        if self._model is None:
            return {}
        raw = getattr(self._model, "feature_importances_", [])
        return {
            name: float(value)
            for name, value in sorted(
                zip(FEATURE_NAMES, raw), key=lambda item: -float(item[1])
            )
        }

    def rank(self, rows: Sequence[Mapping[str, Any]]) -> list[str]:
        scored = [(str(row.get("id", index)), self.predict(row)) for index, row in enumerate(rows)]
        scored.sort(key=lambda item: (-item[1], item[0]))
        return [identifier for identifier, _ in scored]


@dataclass
class TrainingReport:
    backend: str
    examples: int
    queries: int
    ndcg_baseline: float
    ndcg_model: float
    k: int
    feature_importances: dict[str, float] = field(default_factory=dict)

    @property
    def improved(self) -> bool:
        return self.ndcg_model >= self.ndcg_baseline

    def as_dict(self) -> dict[str, Any]:
        return {
            "backend": self.backend,
            "examples": self.examples,
            "queries": self.queries,
            "k": self.k,
            "ndcg_baseline": self.ndcg_baseline,
            "ndcg_model": self.ndcg_model,
            "improved": self.improved,
            "feature_importances": dict(self.feature_importances),
        }


def _evaluate(ranker: Any, dataset: Dataset, k: int) -> float:
    by_query: dict[str, list[dict[str, Any]]] = {}
    for row in dataset.rows:
        by_query.setdefault(str(row.get("query_id", "q")), []).append(row)
    scores: list[float] = []
    for group in by_query.values():
        relevance = {str(row.get("id", index)): float(row.get("relevance", 0)) for index, row in enumerate(group)}
        ranked = ranker.rank(group)
        scores.append(ndcg_at_k(ranked, relevance, k=k))
    return round(sum(scores) / len(scores), 6) if scores else 0.0


def train_lambdamart(
    rows: Iterable[Mapping[str, Any]], *, k: int = 10, prefer_lightgbm: bool = True
) -> tuple[Any, TrainingReport]:
    """Train the ranking model and evaluate NDCG@k against score-order baseline."""
    dataset = build_dataset(rows)

    class _ScoreOrder:
        def rank(self, group: Sequence[Mapping[str, Any]]) -> list[str]:
            ordered = sorted(
                group,
                key=lambda r: (-float(r.get("relevance", 0)), str(r.get("id", ""))),
            )
            return [str(r.get("id", "")) for r in ordered]

    baseline = _evaluate(_ScoreOrder(), dataset, k)

    ranker: Any
    if prefer_lightgbm:
        try:
            ranker = LightGBMLambdaMART().fit(dataset)
        except ImportError:  # pragma: no cover - CI has no lightgbm
            ranker = PairwiseLogisticRanker().fit(dataset)
    else:
        ranker = PairwiseLogisticRanker().fit(dataset)

    report = TrainingReport(
        backend=ranker.backend,
        examples=len(dataset),
        queries=len({str(r.get("query_id", "q")) for r in dataset.rows}),
        ndcg_baseline=baseline,
        ndcg_model=_evaluate(ranker, dataset, k),
        k=k,
        feature_importances=ranker.feature_importances(),
    )
    return ranker, report


def training_feature_contract() -> list[str]:
    """The feature order shared by training and online inference."""
    return list(FEATURE_NAMES)
