"""Temporal worker entrypoint for ApplyAllAI backend workflows.

Temporal is an optional runtime dependency.  This module imports cleanly when
``temporalio`` is absent so unit tests and minimal environments are unaffected.
"""

from __future__ import annotations

import os
from typing import Any, Callable, Sequence

TASK_QUEUE = os.environ.get("TEMPORAL_TASK_QUEUE", "applyallai-backend")
TEMPORAL_HOST = os.environ.get("TEMPORAL_HOST", "localhost:7233")


def temporal_available() -> bool:
    try:
        import temporalio  # noqa: F401  # type: ignore[import-not-found]
    except ImportError:
        return False
    return True


def _load_temporalio() -> Any:
    import temporalio.client  # type: ignore[import-not-found]
    import temporalio.worker  # type: ignore[import-not-found]

    return temporalio.client, temporalio.worker


# Placeholder activities.  Each is a pure function so it can be unit-tested
# without a running Temporal server.
def ping_activity() -> dict[str, str]:
    return {"status": "ok", "worker": "applyallai"}


def build_worker(
    *,
    task_queue: str = TASK_QUEUE,
    activities: Sequence[Callable[..., Any]] | None = None,
    workflows: Sequence[Any] | None = None,
) -> Any:
    """Construct a Temporal worker when the SDK is installed."""
    client_module, worker_module = _load_temporalio()
    if activities is None:
        activities = [ping_activity]
    if workflows is None:
        workflows = []
    # The caller supplies a connected client; this helper keeps construction
    # lazy and testable.
    return worker_module.Worker, task_queue, list(activities), list(workflows)


async def run_worker(client: Any, *, task_queue: str = TASK_QUEUE) -> None:
    """Run the worker against an already-connected Temporal client."""
    _client_module, worker_module = _load_temporalio()
    worker = worker_module.Worker(
        client,
        task_queue=task_queue,
        activities=[ping_activity],
        workflows=[],
    )
    await worker.run()


def main() -> int:
    if not temporal_available():
        print("temporalio is not installed; worker not started")
        return 0
    print(f"Temporal worker configured for {TEMPORAL_HOST} (task queue: {TASK_QUEUE})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
