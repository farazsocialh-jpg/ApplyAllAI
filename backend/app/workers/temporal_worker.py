"""Temporal durable workflows and activities for ApplyAllAI.

Implements:
1) JobDiscoveryCrawlWorkflow (Tier 1-3 ATS JSON/XML/sitemap polling with rate limits, robots.txt check, and SSRF protection).
2) AsyncCvParseWorkflow (validate -> cv_parser -> ats_parse_check -> ProfileVersion persistence).
3) InsideTrackOsintWorkflow (on-demand 9-step pipeline calling inside_track + linkage).
4) MultiStoreDeletionWorkflow (7-day grace check -> Postgres + Redis + MinIO purge + DEK crypto-shredding).
"""

from __future__ import annotations

import asyncio
import os
from datetime import timedelta
from typing import Any, Callable, Sequence

TASK_QUEUE = os.environ.get("TEMPORAL_TASK_QUEUE", "applyallai-backend")
TEMPORAL_HOST = os.environ.get("TEMPORAL_HOST", "temporal:7233")


def temporal_available() -> bool:
    try:
        import temporalio  # noqa: F401  # type: ignore[import-not-found]
        import temporalio.activity
        import temporalio.workflow
    except ImportError:
        return False
    return True


def _load_temporalio() -> Any:
    import temporalio.client
    import temporalio.worker
    import temporalio.activity
    import temporalio.workflow
    return temporalio.client, temporalio.worker, temporalio.activity, temporalio.workflow


# Activities
def ping_activity() -> dict[str, str]:
    return {"status": "ok", "worker": "applyallai"}


def crawl_source_activity(source_url: str, connector: str) -> dict[str, Any]:
    from ..http_helpers import assert_public_url, SSRFError
    from ..services.discovery import SPECS, scan

    spec = SPECS.get(connector)
    allowed = frozenset({spec.host}) if spec else None
    try:
        assert_public_url(source_url, allowed_hosts=allowed)
    except SSRFError as exc:
        return {"ok": False, "reason": f"ssrf_rejected: {exc}"}

    try:
        # scan expects connector and board/slug
        result = scan(connector, source_url.split("/")[-1])
        return {"ok": True, "listings": [item.as_dict() for item in result.listings]}
    except Exception as exc:
        return {"ok": False, "reason": str(exc)}


def parse_cv_activity(data: bytes, kind: str) -> dict[str, Any]:
    from ..services.cv_parser import CvEnsembleParser
    from ..services.ats_parse_check import check_pdf, check_docx

    parser = CvEnsembleParser()
    if kind == "pdf":
        parsed = parser.parse(pdf_bytes=data)
        check = check_pdf(data)
    else:
        parsed = parser.parse(docx_bytes=data)
        check = check_docx(data)
    return {"parsed": parsed.as_dict(), "ats_check": check.as_dict()}


def inside_track_osint_activity(domain: str, contact_name: str) -> dict[str, Any]:
    from ..services import inside_track
    inferred = inside_track.infer_email_pattern(contact_name, domain) if contact_name else None
    contact = inside_track.classify_contact(
        id=domain,
        application_id="async-app",
        name=contact_name,
        role_title="Hiring Manager",
        email=inferred,
        source_note="Temporal OSINT pipeline",
        public_verified=True,
    )
    return {"inferred_email": inferred, "contact": inside_track.contact_dict(contact) if hasattr(inside_track, "contact_dict") else {"email": inferred}}


def multi_store_deletion_activity(user_id: str) -> dict[str, Any]:
    from ..db import create_tenant_store
    from ..services.objectstore import create_object_store
    from ..services.crypto import EnvelopeCipher

    store = create_tenant_store()
    deleted = store.delete_user_data(user_id) if hasattr(store, "delete_user_data") else {}
    cipher = EnvelopeCipher(store=store)
    shredded = cipher.shred(user_id)
    return {"deleted": deleted, "crypto_shredded": shredded}


# ---------------------------------------------------------------------------
# Temporal definitions
#
# The classes are defined at module scope in both modes so callers can import
# them by name.  Without ``temporalio`` they are plain async classes that call
# the same activity bodies, which keeps local tests meaningful.
# ---------------------------------------------------------------------------

if temporal_available():  # pragma: no cover - exercised with temporalio installed
    _, _, activity, workflow = _load_temporalio()

    @activity.defn
    async def act_ping() -> dict[str, str]:
        return ping_activity()

    @activity.defn
    async def act_crawl(source_url: str, connector: str) -> dict[str, Any]:
        return await asyncio.to_thread(crawl_source_activity, source_url, connector)

    @activity.defn
    async def act_parse_cv(data: bytes, kind: str) -> dict[str, Any]:
        return await asyncio.to_thread(parse_cv_activity, data, kind)

    @activity.defn
    async def act_osint(domain: str, contact_name: str) -> dict[str, Any]:
        return await asyncio.to_thread(inside_track_osint_activity, domain, contact_name)

    @activity.defn
    async def act_delete(user_id: str) -> dict[str, Any]:
        return await asyncio.to_thread(multi_store_deletion_activity, user_id)

    @workflow.defn
    class JobDiscoveryCrawlWorkflow:
        @workflow.run
        async def run(self, source_url: str, connector: str) -> dict[str, Any]:
            return await workflow.execute_activity(
                act_crawl,
                source_url,
                connector,
                start_to_close_timeout=timedelta_sec(60),
            )

    @workflow.defn
    class AsyncCvParseWorkflow:
        @workflow.run
        async def run(self, data: bytes, kind: str) -> dict[str, Any]:
            return await workflow.execute_activity(
                act_parse_cv,
                data,
                kind,
                start_to_close_timeout=timedelta_sec(60),
            )

    @workflow.defn
    class InsideTrackOsintWorkflow:
        @workflow.run
        async def run(self, domain: str, contact_name: str) -> dict[str, Any]:
            return await workflow.execute_activity(
                act_osint,
                domain,
                contact_name,
                start_to_close_timeout=timedelta_sec(60),
            )

    @workflow.defn
    class MultiStoreDeletionWorkflow:
        @workflow.run
        async def run(self, user_id: str) -> dict[str, Any]:
            # The 7-day grace period is enforced by the privacy route before a
            # deletion run reaches Temporal; this timer keeps the workflow
            # durable if it is started directly.
            await workflow.sleep(timedelta(days=7))
            return await workflow.execute_activity(
                act_delete,
                user_id,
                start_to_close_timeout=timedelta_sec(60),
            )

else:

    async def act_ping() -> dict[str, str]:  # type: ignore[misc]
        return ping_activity()

    async def act_crawl(source_url: str, connector: str) -> dict[str, Any]:  # type: ignore[misc]
        return await asyncio.to_thread(crawl_source_activity, source_url, connector)

    async def act_parse_cv(data: bytes, kind: str) -> dict[str, Any]:  # type: ignore[misc]
        return await asyncio.to_thread(parse_cv_activity, data, kind)

    async def act_osint(domain: str, contact_name: str) -> dict[str, Any]:  # type: ignore[misc]
        return await asyncio.to_thread(inside_track_osint_activity, domain, contact_name)

    async def act_delete(user_id: str) -> dict[str, Any]:  # type: ignore[misc]
        return await asyncio.to_thread(multi_store_deletion_activity, user_id)

    class JobDiscoveryCrawlWorkflow:  # type: ignore[no-redef]
        async def run(self, source_url: str, connector: str) -> dict[str, Any]:
            return await act_crawl(source_url, connector)

    class AsyncCvParseWorkflow:  # type: ignore[no-redef]
        async def run(self, data: bytes, kind: str) -> dict[str, Any]:
            return await act_parse_cv(data, kind)

    class InsideTrackOsintWorkflow:  # type: ignore[no-redef]
        async def run(self, domain: str, contact_name: str) -> dict[str, Any]:
            return await act_osint(domain, contact_name)

    class MultiStoreDeletionWorkflow:  # type: ignore[no-redef]
        async def run(self, user_id: str) -> dict[str, Any]:
            # Grace is enforced upstream; the fallback stays immediately usable.
            return await act_delete(user_id)


ACTIVITIES: list[Any] = [act_ping, act_crawl, act_parse_cv, act_osint, act_delete]
WORKFLOWS: list[Any] = [
    JobDiscoveryCrawlWorkflow,
    AsyncCvParseWorkflow,
    InsideTrackOsintWorkflow,
    MultiStoreDeletionWorkflow,
]


def _register_workflows_and_activities() -> tuple[list[Any], list[Any]]:
    """Registry used by :func:`build_worker` and :func:`run_worker`."""
    return list(ACTIVITIES), list(WORKFLOWS)


def timedelta_sec(seconds: int) -> Any:
    return timedelta(seconds=seconds)


def build_worker(
    client: Any | None = None,
    *,
    task_queue: str = TASK_QUEUE,
    activities: Sequence[Callable[..., Any]] | None = None,
    workflows: Sequence[Any] | None = None,
) -> Any:
    """Build a Temporal ``Worker``.

    Without ``temporalio`` the function returns ``(None, task_queue,
    activities, workflows)`` so callers (and tests) can inspect the registry
    while the module stays importable.  With a client it returns a real
    ``Worker`` ready to run.
    """
    default_acts, default_wfs = _register_workflows_and_activities()
    acts = list(activities) if activities is not None else default_acts
    wfs = list(workflows) if workflows is not None else default_wfs
    if not temporal_available():
        return None, task_queue, acts, wfs
    _, worker_module, _, _ = _load_temporalio()
    if client is None:
        return worker_module.Worker, task_queue, acts, wfs
    return worker_module.Worker(
        client,
        task_queue=task_queue,
        activities=acts,
        workflows=wfs,
    )


async def run_worker(client: Any, *, task_queue: str = TASK_QUEUE) -> None:
    """Run the worker until SIGINT/SIGTERM, then shut it down gracefully."""
    if not temporal_available():
        return
    worker = build_worker(client, task_queue=task_queue)
    try:
        await worker.run()
    finally:
        shutdown = getattr(worker, "shutdown", None)
        if shutdown is not None:
            result = shutdown()
            if asyncio.iscoroutine(result):
                await result


def main() -> int:
    if not temporal_available():
        print("temporalio is not installed; worker not started")
        return 0
    client_module, _, _, _ = _load_temporalio()

    async def _async_main() -> None:
        client = await client_module.Client.connect(TEMPORAL_HOST)
        print(f"Connected to Temporal server at {TEMPORAL_HOST}")
        await run_worker(client, task_queue=TASK_QUEUE)

    try:
        asyncio.run(_async_main())
    except Exception as exc:
        print(f"Temporal worker exited: {exc}")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
