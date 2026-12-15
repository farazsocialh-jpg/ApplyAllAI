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
        f"SELECT {id_column}, 1 - ({embedding_column} <=> %(embedding)s::vector) AS similarity "
        f"FROM {table} WHERE {' AND '.join(where)} "
        f"ORDER BY {embedding_column} <=> %(embedding)s::vector LIMIT {int(limit)}"
    )


def bm25_index_ddl(
    *,
    table: str = "jobs",
    text_columns: Sequence[str] = ("title", "company", "description"),
    key_field: str = "job_id",
) -> str:
    """ParadeDB BM25 index DDL (requires the optional ``pg_search`` extension)."""
    if not text_columns:
        raise ValueError("at least one text column is required")
    columns = ", ".join(text_columns)
    return (
        f"CREATE INDEX IF NOT EXISTS {table}_bm25_idx ON {table} "
        f"USING bm25 ({columns}) WITH (key_field = '{key_field}')"
    )


def index_ddl(table: str = "profile_versions", *, soft_delete: bool = True) -> list[str]:
    """HNSW index DDL for both supported embedding widths."""
    predicate = " AND soft_deleted_at IS NULL" if soft_delete else ""
    return [
        f"CREATE INDEX IF NOT EXISTS {table}_embedding_384_idx ON {table} "
        "USING hnsw (embedding_384 vector_cosine_ops) "
        f"WHERE embedding_384 IS NOT NULL{predicate}",
        f"CREATE INDEX IF NOT EXISTS {table}_embedding_1024_idx ON {table} "
        "USING hnsw (embedding_1024 vector_cosine_ops) "
        f"WHERE embedding_1024 IS NOT NULL{predicate}",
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
    SPONSORSHIP = "sponsorship"
    REMOTE_SCOPE = "remote_scope"
    SENIORITY = "seniority"
    COMPENSATION = "compensation"
    EXCLUSION = "exclusion"
    LANGUAGE = "language"


#: ``G_elig``: every gate that must pass before a job can be ranked in.
G_ELIG_GATES: tuple[str, ...] = (
    Gate.LOCATION,
    Gate.WORK_AUTHORISATION,
    Gate.SPONSORSHIP,
    Gate.REMOTE_SCOPE,
    Gate.SENIORITY,
    Gate.COMPENSATION,
    Gate.EXCLUSION,
    Gate.LANGUAGE,
)

#: Eligibility states, matching ``backend/app/contracts.py``.
ELIGIBLE = "ELIGIBLE"
UNCLEAR = "UNCLEAR"
NOT_ELIGIBLE = "NOT_ELIGIBLE"


@dataclass(frozen=True)
class EligibilityPolicy:
    """Caller's hard constraints; empty sets mean "no constraint"."""

    locations: frozenset[str] = frozenset()
    remote_ok: bool = True
    #: ISO 3166-1 alpha-2 countries the candidate may already work in.
    work_authorisations: frozenset[str] = frozenset()
    #: ISO country of residence; ``None`` means the candidate did not state it.
    residence_country: str | None = None
    #: True when the candidate needs a new work permit for this job.
    sponsorship_needed: bool = False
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
            "residence_country": self.residence_country,
            "sponsorship_needed": self.sponsorship_needed,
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
    #: ``ELIGIBLE`` / ``UNCLEAR`` / ``NOT_ELIGIBLE`` (Phase 2 contract).
    state: str = UNCLEAR
    #: Human-readable reasons for a rejection or an unclear decision.
    blockers: list[str] = field(default_factory=list)
    #: Evidence objects matching ``contracts.FieldEvidence``.
    evidence: list[dict[str, Any]] = field(default_factory=list)

    def as_dict(self) -> dict[str, Any]:
        return {
            "job_id": self.job_id,
            "eligible": self.eligible,
            "failed_gates": list(self.failed_gates),
            "reasons": list(self.reasons),
            "gate": self.gate,
            "state": self.state,
            "blockers": list(self.blockers),
            "evidence": list(self.evidence),
        }


def _norm_set(values: Iterable[Any]) -> frozenset[str]:
    return frozenset(str(v).strip().lower() for v in values if str(v).strip())


def _iso_set(values: Iterable[Any]) -> frozenset[str]:
    return frozenset(
        str(v).strip().upper()
        for v in values
        if len(str(v).strip()) == 2 and str(v).strip().isalpha()
    )


def _decision_evidence(
    blocker: str,
    *,
    source: str,
    quote: str | None = None,
    location: str | None = None,
    source_url: str | None = None,
    observed_at: str | None = None,
    method: str = "DERIVED",
) -> dict[str, Any]:
    return {
        "source": source,
        "source_url": source_url,
        "observed_at": observed_at,
        "confidence": None,
        "method": method,
        "quote": (quote or blocker)[:200],
        "location": location,
    }


def evaluate_eligibility(job: Mapping[str, Any], policy: EligibilityPolicy) -> EligibilityResult:
    """Apply every ``G_elig`` gate to one job and state the outcome.

    The three states follow the Phase 1 contract: ``NOT_ELIGIBLE`` needs at
    least one blocker, ``UNCLEAR`` means a fact the decision needs is missing,
    and ``ELIGIBLE`` is returned only when no blocker and no unknown remains.
    A missing fact never becomes a positive answer.
    """
    job_id = str(job.get("job_id") or job.get("id") or "")
    failed: list[str] = []
    reasons: list[str] = []
    unknowns: list[str] = []
    evidence: list[dict[str, Any]] = []

    source_url = str(job.get("job_url") or job.get("apply_url") or "").strip() or None
    observed_at = str(job.get("last_verified_at") or "").strip() or None
    job_text = " ".join(str(job.get(key) or "") for key in ("title", "company", "description"))
    sponsorship = str(job.get("sponsorship") or "UNKNOWN").strip().upper()
    requires_auth = bool(job.get("requires_existing_work_authorisation"))

    def reject(gate: str, reason: str, *, source: str = "posting_text", quote: str | None = None,
               location: str | None = None) -> None:
        failed.append(gate)
        reasons.append(reason)
        evidence.append(
            _decision_evidence(
                reason, source=source, quote=quote, location=location,
                source_url=source_url, observed_at=observed_at,
                method="SOURCE" if source == "posting_text" and quote else "DERIVED",
            )
        )

    def unclear(reason: str, *, source: str = "posting_text") -> None:
        unknowns.append(reason)
        evidence.append(_decision_evidence(reason, source=source, source_url=source_url,
                                           observed_at=observed_at, method="UNKNOWN"))

    # 1. Work authorisation the candidate must already hold.
    if requires_auth and policy.sponsorship_needed and sponsorship != "PROVIDED":
        reject(Gate.WORK_AUTHORISATION, "existing_work_authorisation_required",
               quote=_first_phrase(job_text, ("must have the right to work", "already have the right to work", "must be authorised to work")))

    # 2. Sponsorship stated as unavailable.
    if policy.sponsorship_needed and sponsorship == "NOT_PROVIDED":
        reject(Gate.SPONSORSHIP, "sponsorship_not_provided")

    # 3. Location and remote reach.
    remote = bool(job.get("remote")) or str(job.get("work_mode") or "").lower() == "remote"
    scope = str(job.get("remote_scope") or "UNCLEAR").strip().upper()
    scope_countries = _iso_set(job.get("remote_countries") or [])
    job_countries = _iso_set(job.get("countries") or [])
    single = str(job.get("country") or "").strip().upper()
    if single and len(single) == 2:
        job_countries = job_countries | {single}

    covered: frozenset[str] | None
    if remote:
        if scope == "WORLDWIDE":
            covered = None
        elif scope in {"REGION", "COUNTRY"}:
            if scope_countries:
                covered = scope_countries
            else:
                unclear("remote_scope_countries_missing")
                covered = None
        else:
            unclear("remote_scope_unknown")
            covered = None
    elif job_countries:
        covered = job_countries
    else:
        unclear("job_country_unknown")
        covered = None

    if covered is not None and not policy.locations:
        residence = (policy.residence_country or "").strip().upper()
        authorised = _iso_set(policy.work_authorisations) | ({residence} if residence else set())
        can_work = bool(covered & authorised)
        if not can_work and sponsorship == "PROVIDED":
            can_work = True
        if not can_work:
            if not authorised:
                unclear("work_authorisation_unknown", source="user_profile")
            elif remote:
                reject(Gate.REMOTE_SCOPE, "remote_scope_excludes_residence", source="user_profile")
            else:
                reject(Gate.LOCATION, "location_not_authorised", source="user_profile")

    # 4. Legacy window/name filters.
    job_locations = _norm_set(job.get("locations") or ([job.get("location")] if job.get("location") else []))
    if policy.locations:
        if remote and policy.remote_ok:
            pass
        elif not (job_locations & _norm_set(policy.locations)):
            reject(Gate.LOCATION, "location_not_in_policy", source="user_profile")
    elif remote and not policy.remote_ok and not job_locations:
        reject(Gate.LOCATION, "remote_not_accepted", source="user_profile")

    # 5. Seniority, salary, exclusions and language.
    seniority = job.get("seniority_level")
    if isinstance(seniority, int):
        if policy.seniority_min is not None and seniority < policy.seniority_min:
            reject(Gate.SENIORITY, "below_seniority_band", source="user_profile")
        elif policy.seniority_max is not None and seniority > policy.seniority_max:
            reject(Gate.SENIORITY, "above_seniority_band", source="user_profile")

    if policy.salary_floor is not None:
        salary = job.get("salary_max") or job.get("salary_mid") or job.get("salary_min")
        try:
            salary_value = float(salary) if salary is not None else None
        except (TypeError, ValueError):
            salary_value = None
        if salary_value is not None and salary_value < float(policy.salary_floor):
            reject(Gate.COMPENSATION, "below_salary_floor", source="user_profile")

    lowered = job_text.lower()
    for exclusion in policy.hard_exclusions:
        if exclusion and exclusion.lower() in lowered:
            reject(Gate.EXCLUSION, f"excluded:{exclusion.lower()[:40]}", source="user_profile")
            break

    required_languages = _norm_set(job.get("languages") or [])
    if required_languages and policy.languages:
        if not (required_languages <= _norm_set(policy.languages)):
            reject(Gate.LANGUAGE, "language_missing", source="user_profile")

    if failed:
        state = NOT_ELIGIBLE
    elif unknowns:
        state = UNCLEAR
    else:
        state = ELIGIBLE

    return EligibilityResult(
        job_id=job_id,
        eligible=not failed,
        failed_gates=failed,
        reasons=reasons,
        gate=failed[0] if failed else "pass",
        state=state,
        blockers=[*reasons, *unknowns],
        evidence=evidence,
    )


#: Phrases quoted into evidence when a gate fires, longest first.
def _first_phrase(text: str, phrases: Sequence[str]) -> str | None:
    lowered = text.lower()
    for phrase in sorted(phrases, key=len, reverse=True):
        if phrase in lowered:
            return phrase
    return None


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
    residence = str(persona.get("residence_country") or persona.get("country") or "").strip().upper()
    return EligibilityPolicy(
        locations=_norm_set(persona.get("locations") or []),
        remote_ok=str(persona.get("work_mode") or "").lower() in {"remote", "hybrid", "flexible", ""},
        work_authorisations=_iso_set(persona.get("work_authorisations") or []),
        residence_country=residence if len(residence) == 2 else None,
        sponsorship_needed=bool(persona.get("needs_sponsorship")),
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


# ---------------------------------------------------------------------------
# Hybrid retrieval execution (ParadeDB + pgvector, with offline fallback)
# ---------------------------------------------------------------------------


class RetrievalUnavailable(RuntimeError):
    """Neither a database nor an in-memory candidate set was supplied."""


@dataclass
class HybridRetriever:
    """Execute BM25 + HNSW retrieval and fuse the two ranked lists.

    With a :class:`~backend.app.db.PostgresTenantStore` the query runs *in*
    Postgres: ParadeDB ``pg_search`` for lexical matching and pgvector's HNSW
    cosine index for semantics, both under the tenant's RLS GUC.  Without a
    database (``DATABASE_URL`` unset, CI, offline dev) the same interface ranks
    the supplied candidate ``jobs`` in process, so callers and tests keep one
    code path.  The fallback is explicit in :attr:`backend`.
    """

    store: Any | None = None
    embedder: Any | None = None
    table: str = "jobs"
    id_column: str = "job_id"
    text_field: str = "text"
    dims: int = 384
    _indexes_ready: bool = field(default=False, init=False, repr=False)

    def __post_init__(self) -> None:
        if self.dims not in EMBEDDING_DIMS:
            raise ValueError(f"embedding must be one of {EMBEDDING_DIMS}")

    @property
    def backend(self) -> str:
        if self.store is not None and getattr(self.store, "dsn", ""):
            return "postgres+paradedb+pgvector"
        return "in-memory"

    def _embedding_column(self) -> str:
        return f"embedding_{self.dims}"

    def ensure_indexes(self) -> None:
        """Best-effort index creation; a plain Postgres may lack pg_search."""
        if self.store is None or self._indexes_ready or not hasattr(self.store, "_admin_conn"):
            return
        conn = self.store._admin_conn()
        try:
            with conn.transaction():
                try:
                    conn.execute("CREATE EXTENSION IF NOT EXISTS pg_search")
                    conn.execute(bm25_index_ddl(table=self.table))
                except Exception:  # noqa: BLE001 - extension is optional
                    pass
                for ddl in index_ddl(self.table, soft_delete=False):
                    try:
                        conn.execute(ddl)
                    except Exception:  # noqa: BLE001 - pgvector optional
                        pass
        finally:
            conn.close()
        self._indexes_ready = True

    def _embed(self, text: str) -> list[float]:
        from . import ranking as ranking_service

        if self.embedder is not None:
            return list(self.embedder.embed(text))
        return ranking_service.default_embedder().embed(text)

    def search(
        self,
        user_id: str,
        query: str,
        *,
        jobs: Sequence[Mapping[str, Any]] | None = None,
        limit: int = 50,
        weights: Sequence[float] | None = None,
    ) -> list[dict[str, Any]]:
        """Return fused ``{id, score, lexical_rank, semantic_rank}`` rows."""
        if self.store is not None and getattr(self.store, "dsn", ""):
            return self._search_postgres(user_id, query, limit=limit, weights=weights)
        if jobs is None:
            raise RetrievalUnavailable(
                "no Postgres store and no candidate jobs supplied for in-memory retrieval"
            )
        return self._search_memory(query, jobs, limit=limit, weights=weights)

    def _search_postgres(
        self,
        user_id: str,
        query: str,
        *,
        limit: int,
        weights: Sequence[float] | None,
    ) -> list[dict[str, Any]]:
        self.ensure_indexes()
        conn = self.store._scoped_conn(user_id)
        try:
            with conn.transaction():
                lexical_rows: list[tuple[str, float]] = []
                try:
                    rows = conn.execute(
                        bm25_query_sql(
                            table=self.table,
                            limit=limit,
                            tenant_scoped=True,
                        ),
                        {"q": query},
                    ).fetchall()
                    lexical_rows = [(str(row[0]), float(row[1])) for row in rows]
                except Exception:  # noqa: BLE001 - extension/index absent
                    lexical_rows = []

                semantic_rows: list[tuple[str, float]] = []
                vector = self._embed(query)
                try:
                    rows = conn.execute(
                        dense_query_sql(
                            table=self.table,
                            id_column=self.id_column,
                            embedding_column=self._embedding_column(),
                            dims=self.dims,
                            limit=limit,
                            tenant_scoped=True,
                            soft_delete=False,
                        ),
                        {"embedding": _vector_literal(vector)},
                    ).fetchall()
                    semantic_rows = [(str(row[0]), float(row[1])) for row in rows]
                except Exception:  # noqa: BLE001 - pgvector absent
                    semantic_rows = []
        finally:
            conn.close()

        lexical_ids = [row[0] for row in lexical_rows]
        semantic_ids = [row[0] for row in semantic_rows]
        fused = rrf_fuse([lexical_ids, semantic_ids], weights=weights)
        lexical_rank = {identifier: rank for rank, identifier in enumerate(lexical_ids, 1)}
        semantic_rank = {identifier: rank for rank, identifier in enumerate(semantic_ids, 1)}
        return [
            {
                "id": identifier,
                "score": score,
                "lexical_rank": lexical_rank.get(identifier),
                "semantic_rank": semantic_rank.get(identifier),
                "backend": self.backend,
            }
            for identifier, score in fused[:limit]
        ]

    def _search_memory(
        self,
        query: str,
        jobs: Sequence[Mapping[str, Any]],
        *,
        limit: int,
        weights: Sequence[float] | None,
    ) -> list[dict[str, Any]]:
        from . import ranking as ranking_service

        ids = [str(job.get("id") or job.get(self.id_column) or job.get("job_id")) for job in jobs]
        texts = [str(job.get(self.text_field) or _job_text(job)) for job in jobs]
        bm25 = ranking_service.BM25().fit(texts)
        lexical_ids = [ids[index] for index in bm25.rank(query)]
        query_vector = ranking_service.dense_vector(query)
        scores = [ranking_service.cosine(query_vector, ranking_service.dense_vector(text)) for text in texts]
        semantic_ids = [
            ids[index] for index in sorted(range(len(ids)), key=lambda i: (-scores[i], i))
        ]
        fused = rrf_fuse([lexical_ids, semantic_ids], weights=weights)
        lexical_rank = {identifier: rank for rank, identifier in enumerate(lexical_ids, 1)}
        semantic_rank = {identifier: rank for rank, identifier in enumerate(semantic_ids, 1)}
        return [
            {
                "id": identifier,
                "score": score,
                "lexical_rank": lexical_rank.get(identifier),
                "semantic_rank": semantic_rank.get(identifier),
                "backend": self.backend,
            }
            for identifier, score in fused[:limit]
        ]


def _vector_literal(vector: Sequence[float]) -> str:
    """pgvector text input, e.g. ``[0.1,-0.2,...]``."""
    return "[" + ",".join(f"{float(value):.8g}" for value in vector) + "]"


def _job_text(job: Mapping[str, Any]) -> str:
    return " ".join(str(job.get(key) or "") for key in ("title", "company", "description"))


def build_retriever(store: Any | None = None) -> HybridRetriever:
    """Retriever bound to ``DATABASE_URL`` when configured, else offline."""
    if store is None:
        from ..db import create_tenant_store

        try:
            store = create_tenant_store()
        except Exception:  # noqa: BLE001 - fall back to in-memory ranking
            store = None
    return HybridRetriever(store=store)
