"""Hybrid retrieval: ParadeDB BM25 + pgvector HNSW, RRF, gates and FX rates.

Retrieval runs in the database, not in Python:

* lexical: ParadeDB ``pg_search`` BM25 (``@@@``, ``pdb.score``);
* semantic: pgvector HNSW cosine (``<=>``) over 384- or 1024-dim embeddings;
* fusion: Reciprocal Rank Fusion (k=60), optionally weighted.

Eligibility is a *separate* gate set (``G_elig``) applied after fusion, so a
great relevance score can never outrank a hard exclusion (work authorisation,
location, seniority band, salary floor).  The gate result is explainable: each
rejected job carries the gate that rejected it.

FX: salary normalisation uses daily cached ECB/ExchangeRate-API rates in Redis
under ``t:fx:{YYYY-MM-DD}``.  No rate is ever invented: when the provider is
unavailable and nothing is cached, :class:`FxUnavailable` is raised.
"""

from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from datetime import date
from typing import Any, Callable, Iterable, Mapping, Sequence

from .. import schemas

RRF_K = 60
EMBEDDING_DIMS = (384, 1024)
FX_CACHE_TEMPLATE = "t:fx:{period}"
FX_CACHE_TTL_SECONDS = 36 * 3600


class FxUnavailable(RuntimeError):
    """No cached or fetchable FX rate for the requested pair."""


# ---------------------------------------------------------------------------
# SQL builders
# ---------------------------------------------------------------------------


def bm25_query_sql(
    *,
    table: str = "jobs",
    text_columns: Sequence[str] = ("title", "company", "description"),
    limit: int = 50,
    tenant_scoped: bool = True,
) -> str:
    """ParadeDB BM25 statement; the query is always a bound parameter."""
    if not text_columns:
        raise ValueError("at least one text column is required")
    predicate = " AND ".join(f"{column} @@@ %(q)s" for column in text_columns)
    score = " + ".join(f"pdb.score({column})" for column in text_columns)
    where = f"WHERE {predicate}"
    if tenant_scoped:
        where += " AND user_id = current_setting('app.current_user_id')::uuid"
    return (
        f"SELECT job_id, ({score}) AS bm25_score FROM {table} {where} "
        f"ORDER BY bm25_score DESC, job_id LIMIT {int(limit)}"
    )


def dense_query_sql(
    *,
    table: str = "profile_versions",
    id_column: str = "version_id",
    embedding_column: str = "embedding_384",
    dims: int = 384,
    limit: int = 50,
    tenant_scoped: bool = True,
    soft_delete: bool = True,
) -> str:
    """pgvector HNSW cosine statement with a bound query vector."""
    if dims not in EMBEDDING_DIMS:
        raise ValueError(f"embedding must be one of {EMBEDDING_DIMS}")
    where = [f"{embedding_column} IS NOT NULL"]
    if soft_delete:
        where.append("soft_deleted_at IS NULL")
    if tenant_scoped:
        where.append("user_id = current_setting('app.current_user_id')::uuid")
    return (
        f"SELECT {id_column}, 1 - ({embedding_column} <=> %(embedding)s) AS similarity "
        f"FROM {table} WHERE {' AND '.join(where)} "
        f"ORDER BY {embedding_column} <=> %(embedding)s LIMIT {int(limit)}"
    )


def index_ddl(table: str = "profile_versions") -> list[str]:
    """HNSW index DDL for both supported embedding widths."""
    return [
        f"CREATE INDEX IF NOT EXISTS {table}_embedding_384_idx ON {table} "
        "USING hnsw (embedding_384 vector_cosine_ops) "
        "WHERE embedding_384 IS NOT NULL AND soft_deleted_at IS NULL",
        f"CREATE INDEX IF NOT EXISTS {table}_embedding_1024_idx ON {table} "
        "USING hnsw (embedding_1024 vector_cosine_ops) "
        "WHERE embedding_1024 IS NOT NULL AND soft_deleted_at IS NULL",
    ]


# ---------------------------------------------------------------------------
# Reciprocal Rank Fusion
# ---------------------------------------------------------------------------


def rrf_fuse(
    ranked_lists: Sequence[Sequence[str]],
    *,
    k: int = RRF_K,
    weights: Sequence[float] | None = None,
) -> list[tuple[str, float]]:
    """Fuse ranked id lists; deterministic tie-break on the id."""
    if k < 1:
        raise ValueError("RRF k must be >= 1")
    if weights is not None and len(weights) != len(ranked_lists):
        raise ValueError("weights must match the number of ranked lists")
    scores: dict[str, float] = {}
    for index, ranked in enumerate(ranked_lists):
        weight = 1.0 if weights is None else float(weights[index])
        seen: set[str] = set()
        for rank, raw_id in enumerate(ranked, start=1):
            identifier = str(raw_id)
            if identifier in seen:
                continue
            seen.add(identifier)
            scores[identifier] = scores.get(identifier, 0.0) + weight / (k + rank)
    return sorted(
        ((identifier, round(score, 9)) for identifier, score in scores.items()),
        key=lambda item: (-item[1], item[0]),
    )


# ---------------------------------------------------------------------------
# Eligibility gates (G_elig)
# ---------------------------------------------------------------------------


class Gate(str):
    LOCATION = "location"
    WORK_AUTHORISATION = "work_authorisation"
    SENIORITY = "seniority"
    COMPENSATION = "compensation"
    EXCLUSION = "exclusion"
    LANGUAGE = "language"


#: ``G_elig``: every gate that must pass before a job can be ranked in.
G_ELIG_GATES: tuple[str, ...] = (
    Gate.LOCATION,
    Gate.WORK_AUTHORISATION,
    Gate.SENIORITY,
    Gate.COMPENSATION,
    Gate.EXCLUSION,
    Gate.LANGUAGE,
)


@dataclass(frozen=True)
class EligibilityPolicy:
    """Caller's hard constraints; empty sets mean "no constraint"."""

    locations: frozenset[str] = frozenset()
    remote_ok: bool = True
    work_authorisations: frozenset[str] = frozenset()
    seniority_min: int | None = None
    seniority_max: int | None = None
    salary_floor: float | None = None
    salary_currency: str = "USD"
    hard_exclusions: frozenset[str] = frozenset()
    languages: frozenset[str] = frozenset()

    def as_dict(self) -> dict[str, Any]:
        return {
            "locations": sorted(self.locations),
            "remote_ok": self.remote_ok,
            "work_authorisations": sorted(self.work_authorisations),
            "seniority_min": self.seniority_min,
            "seniority_max": self.seniority_max,
            "salary_floor": self.salary_floor,
            "salary_currency": self.salary_currency,
            "hard_exclusions": sorted(self.hard_exclusions),
            "languages": sorted(self.languages),
        }


@dataclass
class EligibilityResult:
    job_id: str
    eligible: bool
    failed_gates: list[str] = field(default_factory=list)
    reasons: list[str] = field(default_factory=list)
    gate: str = "pass"

    def as_dict(self) -> dict[str, Any]:
        return {
            "job_id": self.job_id,
            "eligible": self.eligible,
            "failed_gates": list(self.failed_gates),
            "reasons": list(self.reasons),
            "gate": self.gate,
        }


def _norm_set(values: Iterable[Any]) -> frozenset[str]:
    return frozenset(str(v).strip().lower() for v in values if str(v).strip())


def evaluate_eligibility(job: Mapping[str, Any], policy: EligibilityPolicy) -> EligibilityResult:
    """Apply every ``G_elig`` gate to one job; first failure is reported."""
    job_id = str(job.get("job_id") or job.get("id") or "")
    failed: list[str] = []
    reasons: list[str] = []

    job_locations = _norm_set(job.get("locations") or [job.get("location")] if job.get("location") else job.get("locations") or [])
    remote = bool(job.get("remote"))
    if policy.locations:
        if remote and policy.remote_ok:
            pass
        elif not (job_locations & _norm_set(policy.locations)):
            failed.append(Gate.LOCATION)
            reasons.append("location_not_in_policy")
    elif remote and not policy.remote_ok and not job_locations:
        failed.append(Gate.LOCATION)
        reasons.append("remote_not_accepted")

    required_auth = _norm_set(job.get("work_authorisations") or [])
    if required_auth and policy.work_authorisations:
        if not (required_auth & _norm_set(policy.work_authorisations)):
            failed.append(Gate.WORK_AUTHORISATION)
            reasons.append("work_authorisation_missing")

    seniority = job.get("seniority_level")
    if isinstance(seniority, int):
        if policy.seniority_min is not None and seniority < policy.seniority_min:
            failed.append(Gate.SENIORITY)
            reasons.append("below_seniority_band")
        elif policy.seniority_max is not None and seniority > policy.seniority_max:
            failed.append(Gate.SENIORITY)
            reasons.append("above_seniority_band")

    if policy.salary_floor is not None:
        salary = job.get("salary_max") or job.get("salary_mid") or job.get("salary_min")
        try:
            salary_value = float(salary) if salary is not None else None
        except (TypeError, ValueError):
            salary_value = None
        if salary_value is not None and salary_value < float(policy.salary_floor):
            failed.append(Gate.COMPENSATION)
            reasons.append("below_salary_floor")

    job_text = " ".join(
        str(job.get(key) or "") for key in ("title", "company", "description")
    ).lower()
    for exclusion in policy.hard_exclusions:
        if exclusion and exclusion.lower() in job_text:
            failed.append(Gate.EXCLUSION)
            reasons.append(f"excluded:{exclusion.lower()[:40]}")
            break

    required_languages = _norm_set(job.get("languages") or [])
    if required_languages and policy.languages:
        if not (required_languages <= _norm_set(policy.languages)):
            failed.append(Gate.LANGUAGE)
            reasons.append("language_missing")

    return EligibilityResult(
        job_id=job_id,
        eligible=not failed,
        failed_gates=failed,
        reasons=reasons,
        gate=failed[0] if failed else "pass",
    )


def filter_eligible(
    jobs: Sequence[Mapping[str, Any]], policy: EligibilityPolicy
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    """Split jobs into ``(eligible, rejected_with_explanations)``."""
    eligible: list[dict[str, Any]] = []
    rejected: list[dict[str, Any]] = []
    for job in jobs:
        result = evaluate_eligibility(job, policy)
        record = dict(job)
        record["eligibility"] = result.as_dict()
        (eligible if result.eligible else rejected).append(record)
    return eligible, rejected


def policy_from_persona(persona: Mapping[str, Any]) -> EligibilityPolicy:
    """Build ``G_elig`` from a ``career_personas`` row."""
    return EligibilityPolicy(
        locations=_norm_set(persona.get("locations") or []),
        remote_ok=str(persona.get("work_mode") or "").lower() in {"remote", "hybrid", "flexible", ""},
        salary_floor=(
            float(persona["salary_floor"]) if persona.get("salary_floor") is not None else None
        ),
        salary_currency=str(persona.get("currency") or "USD").upper(),
        hard_exclusions=_norm_set(persona.get("hard_exclusions") or []),
    )


# ---------------------------------------------------------------------------
# Daily cached FX rates
# ---------------------------------------------------------------------------


class _MemoryFxCache:
    def __init__(self) -> None:
        self.data: dict[tuple[str, date], dict[str, float]] = {}

    def get(self, currency: str, period: date) -> dict[str, float] | None:
        return self.data.get((currency, period))

    def put(self, currency: str, period: date, rates: dict[str, float]) -> None:
        self.data[(currency, period)] = dict(rates)


class FxRateCache:
    """Daily-cached ECB/ExchangeRate-API rates keyed ``t:fx:{date}``.

    ``fetcher`` is injected (a callable returning ``{"rates": {CODE: float}}``)
    so tests never touch the network.  Redis is used when a client is supplied;
    otherwise the process caches the day's table.
    """

    def __init__(
        self,
        *,
        fetcher: Callable[[str], Mapping[str, Any]] | None = None,
        redis_client: Any | None = None,
        clock: Callable[[], date] | None = None,
    ) -> None:
        self._fetcher = fetcher
        self._redis = redis_client
        self._clock = clock or (lambda: schemas.current_utc_date())
        self._memory = _MemoryFxCache()
        self.fetch_count = 0

    def _key(self, period: date, base: str) -> str:
        # Spec: daily cached FX table under ``t:fx:{YYYY-MM-DD}``.  The base
        # currency is part of the cached payload, not the key, so a single
        # day's table is shared across conversions.
        return FX_CACHE_TEMPLATE.format(period=period.isoformat())

    def rates(self, base: str = "USD") -> dict[str, float]:
        base_code = (base or "USD").upper()
        today = self._clock()
        if self._redis is not None:
            raw = self._redis.get(self._key(today, base_code))
            if raw:
                try:
                    return {str(k).upper(): float(v) for k, v in json.loads(raw).items()}
                except (ValueError, TypeError):
                    pass
        cached = self._memory.get(base_code, today)
        if cached is not None:
            return cached

        if self._fetcher is None:
            raise FxUnavailable(f"no FX provider configured for {base_code}")
        self.fetch_count += 1
        payload = self._fetcher(base_code)
        raw_rates = dict(payload.get("rates") or {})
        table = {str(code).upper(): float(rate) for code, rate in raw_rates.items() if float(rate) > 0}
        table.setdefault(base_code, 1.0)
        if not table:
            raise FxUnavailable(f"empty FX table for {base_code}")

        self._memory.put(base_code, today, table)
        if self._redis is not None:
            self._redis.set(
                self._key(today, base_code), json.dumps(table), ex=FX_CACHE_TTL_SECONDS
            )
        return table

    def convert(self, amount: float, source: str, target: str) -> float:
        """Convert between currencies through the day's cached table."""
        src = (source or "USD").upper()
        dst = (target or "USD").upper()
        if src == dst:
            return round(float(amount), 4)
        table = self.rates(src)
        rate = table.get(dst)
        if rate is None:
            # The provider may be quoted the other way round; invert if present.
            inverse = self.rates(dst).get(src)
            if inverse:
                return round(float(amount) / inverse, 4)
            raise FxUnavailable(f"no rate for {src}->{dst}")
        return round(float(amount) * rate, 4)


def build_fx_cache(fetcher: Callable[[str], Mapping[str, Any]] | None = None) -> FxRateCache:
    """FX cache wired to Redis when ``REDIS_URL`` is set."""
    client = None
    url = os.environ.get("REDIS_URL", "").strip()
    if url:
        try:
            import redis  # type: ignore[import-not-found]  # lazy, optional

            client = redis.Redis.from_url(url, decode_responses=True, socket_timeout=2)
        except ImportError:  # pragma: no cover - optional dependency
            client = None
    return FxRateCache(fetcher=fetcher, redis_client=client)


def exchange_rate_api_fetcher(base: str) -> Mapping[str, Any]:
    """Default ECB/ExchangeRate-API fetcher (network; never used by tests)."""
    import httpx  # lazy

    url = os.environ.get("FX_RATES_URL", "https://api.exchangerate-api.com/v4/latest/").rstrip("/")
    response = httpx.get(f"{url}/{base.upper()}", timeout=5.0)
    response.raise_for_status()
    return response.json()
