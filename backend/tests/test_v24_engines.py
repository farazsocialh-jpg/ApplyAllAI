"""v2.4 engine wiring smoke tests (embeddings, retrieval, console, linkage)."""

from __future__ import annotations

from backend.app.api_v24 import render_admin_console
from backend.app.services.linkage import link_records
from backend.app.services.ranking import DEFAULT_EMBEDDING_MODEL, EMBEDDING_MODELS, EmbeddingProvider
from backend.app.services.search import HybridRetriever, bm25_index_ddl, dense_query_sql
from backend.app.workers.temporal_worker import ACTIVITIES, TEMPORAL_HOST, WORKFLOWS, build_worker


def test_embedding_provider_contract_and_fallback() -> None:
    provider = EmbeddingProvider()
    assert provider.model_name == DEFAULT_EMBEDDING_MODEL
    assert provider.dimensions == EMBEDDING_MODELS[DEFAULT_EMBEDDING_MODEL] == 384
    vector = provider.embed("Senior backend engineer, Python and PostgreSQL")
    assert len(vector) == 384
    assert abs(sum(value * value for value in vector) - 1.0) < 1e-6
    assert provider.backend in {"fastembed", "hashed-fallback"}
    assert EmbeddingProvider("BAAI/bge-m3").dimensions == 1024


def test_hybrid_retriever_offline_fuses_lexical_and_semantic() -> None:
    jobs = [
        {"job_id": "a", "title": "Python backend engineer", "description": "APIs and PostgreSQL"},
        {"job_id": "b", "title": "React frontend engineer", "description": "CSS and TypeScript"},
    ]
    results = HybridRetriever().search("tenant", "python backend", jobs=jobs)
    assert results[0]["id"] == "a"
    assert results[0]["backend"] == "in-memory"
    assert results[0]["lexical_rank"] == 1


def test_retrieval_sql_targets_paradedb_and_pgvector() -> None:
    assert "USING bm25" in bm25_index_ddl()
    dense = dense_query_sql()
    assert "<=> %(embedding)s::vector" in dense
    assert "ORDER BY" in dense


def test_link_records_reports_engine_and_clusters() -> None:
    result = link_records(
        [
            {"record_id": "1", "name": "Jane Doe", "email": "jane@example.com"},
            {"record_id": "2", "name": "Jane Doe", "email": "jane@example.com"},
        ],
        prefer_splink=False,
    )
    assert result["engine"] == "fellegi_sunter_python"
    assert any(cluster["size"] == 2 for cluster in result["clusters"])


def test_admin_console_renders_all_operational_panels_and_escapes() -> None:
    html = render_admin_console(
        {
            "sources": [{"source_id": "gh", "domain": "boards.greenhouse.io", "tier": 2}],
            "quarantine": [{"quarantine_id": "q1", "reason": "<script>alert(1)</script>"}],
            "overrides": [{"employer_id": "acme", "allowed": False}],
            "models": [{"model_id": "m1", "active": True, "baseline_ndcg10": 0.7}],
            "costs": {"month_total": 1.25, "by_action": {"tailor": 3}},
            "generated_at": "2026-01-01T00:00:00+00:00",
        }
    )
    for panel in (
        "Source Health",
        "Quarantine Queue",
        "Employer Overrides",
        "Model Rollback",
        "Cohort Cost Ledger",
    ):
        assert panel in html
    assert "<script>alert(1)</script>" not in html
    assert "&lt;script&gt;alert(1)&lt;/script&gt;" in html
    assert 'hx-get="/admin/console"' in html


def test_temporal_registry_exposes_named_workflows_and_default_host() -> None:
    assert TEMPORAL_HOST == "temporal:7233"
    assert [cls.__name__ for cls in WORKFLOWS] == [
        "JobDiscoveryCrawlWorkflow",
        "AsyncCvParseWorkflow",
        "InsideTrackOsintWorkflow",
        "MultiStoreDeletionWorkflow",
    ]
    assert ACTIVITIES
    _, task_queue, activities, workflows = build_worker()
    assert task_queue
    assert activities and workflows
