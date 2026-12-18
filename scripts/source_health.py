#!/usr/bin/env python3
"""Source health monitoring for ApplyAllAI ingestion.

Reads source execution manifests (source_manifest*.json) and maintains a
persisted health state.  Alerts are warnings, not automatic deactivation: a
source is only deactivated by an explicit registry/configuration change.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_STATE = ROOT / "data" / "source_health_state.json"

DEFAULT_THRESHOLDS = {
    "consecutive_failures_alert": 3,
    "stale_hours_alert": 24,
    "volume_drop_ratio_alert": 0.5,
    "min_records_volume_check": 10,
}


def _parse_dt(value: Any) -> datetime | None:
    if not value:
        return None
    try:
        dt = datetime.fromisoformat(str(value).replace("Z", "+00:00"))
        return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)
    except ValueError:
        return None


def load_state(path: Path | str | None = None) -> dict[str, Any]:
    target = Path(path) if path else DEFAULT_STATE
    try:
        data = json.loads(target.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {"sources": {}}
    except Exception:
        return {"sources": {}}


def save_state(state: dict[str, Any], path: Path | str | None = None) -> None:
    target = Path(path) if path else DEFAULT_STATE
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_suffix(target.suffix + ".tmp")
    tmp.write_text(json.dumps(state, indent=2, ensure_ascii=False, default=str), encoding="utf-8")
    os.replace(tmp, target)


def aggregate_executions(manifests: list[dict[str, Any]]) -> dict[str, list[dict[str, Any]]]:
    by_source: dict[str, list[dict[str, Any]]] = {}
    for manifest in manifests:
        for ex in manifest.get("executions") or []:
            sid = str(ex.get("source_id") or "unknown")
            by_source.setdefault(sid, []).append(ex)
    for items in by_source.values():
        items.sort(key=lambda e: str(e.get("finished_at") or e.get("started_at") or ""))
    return by_source


def update_health(
    manifests: list[dict[str, Any]],
    previous_state: dict[str, Any] | None = None,
    now: datetime | None = None,
    thresholds: dict[str, Any] | None = None,
    verification: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Compute current health metrics and alerts from manifests.

    Returns ``{"sources": {...}, "alerts": [...], "run_health": {...}}``.
    """
    cfg = dict(DEFAULT_THRESHOLDS)
    if thresholds:
        cfg.update(thresholds)
    current = now or datetime.now(timezone.utc)
    prev_sources = ((previous_state or {}).get("sources") or {})
    by_source = aggregate_executions(manifests)
    sources_out: dict[str, Any] = {}
    alerts: list[str] = []

    for sid, executions in by_source.items():
        prev = prev_sources.get(sid) or {}
        latest = executions[-1]
        prev_consecutive = int(prev.get("consecutive_failures") or 0)
        prev_success_rate = prev.get("success_rate")
        prev_avg_records = prev.get("average_records")
        successes = sum(1 for e in executions if e.get("status") in ("SUCCESS", "SUCCESS_WITH_WARNINGS", "EMPTY_VALID"))
        failed = sum(1 for e in executions if e.get("status") == "FAILED")
        blocked = sum(1 for e in executions if e.get("status") == "BLOCKED_EXTERNAL")
        skipped_config = sum(1 for e in executions if e.get("status") == "SKIPPED_CONFIGURATION")
        durations = [float(e.get("duration_ms") or 0) for e in executions]
        records_total = sum(int(e.get("records_accepted") or 0) for e in executions)
        last_success = None
        for e in executions:
            if e.get("last_success_at"):
                last_success = e["last_success_at"]
        if latest.get("status") in ("SUCCESS", "SUCCESS_WITH_WARNINGS", "EMPTY_VALID"):
            consecutive = 0
        elif latest.get("status") == "FAILED":
            consecutive = prev_consecutive + 1 if prev.get("last_status") == "FAILED" else 1
        else:
            consecutive = prev_consecutive

        total = len(executions)
        success_rate = round(successes / total, 3) if total else 0.0
        avg_records = round(records_total / total, 1) if total else 0.0
        freshness_hours = None
        ls_dt = _parse_dt(last_success)
        if ls_dt:
            freshness_hours = round((current - ls_dt).total_seconds() / 3600.0, 2)

        alerts_for_source: list[str] = []
        if consecutive >= int(cfg["consecutive_failures_alert"]):
            alerts_for_source.append(f"repeated_failures:{consecutive}")
        if freshness_hours is not None and freshness_hours > float(cfg["stale_hours_alert"]):
            alerts_for_source.append(f"stale:{freshness_hours}h")
        if last_success is None and latest.get("status") == "FAILED":
            alerts_for_source.append("no_successful_execution")
        if (
            prev_avg_records is not None
            and prev_avg_records >= float(cfg["min_records_volume_check"])
            and avg_records < prev_avg_records * float(cfg["volume_drop_ratio_alert"])
        ):
            alerts_for_source.append(f"volume_collapse:{avg_records}<{prev_avg_records}")
        if skipped_config:
            alerts_for_source.append("missing_credentials_or_configuration")
        if latest.get("error_type") == "schema_changed":
            alerts_for_source.append("schema_changed")
        if latest.get("status") == "BLOCKED_EXTERNAL":
            alerts_for_source.append("blocked_external")

        operational = "HEALTHY" if consecutive == 0 and latest.get("status") != "BLOCKED_EXTERNAL" else (
            "DEGRADED" if consecutive < int(cfg["consecutive_failures_alert"]) else "UNHEALTHY"
        )
        if latest.get("status") in ("SKIPPED_CONFIGURATION", "DISABLED"):
            operational = "NOT_CONFIGURED"
        sources_out[sid] = {
            "last_attempt_at": latest.get("finished_at") or latest.get("started_at"),
            "last_success_at": last_success,
            "last_status": latest.get("status"),
            "consecutive_failures": consecutive,
            "success_rate": success_rate,
            "average_response_ms": round(sum(durations) / len(durations), 1) if durations else 0.0,
            "latest_http_status": latest.get("http_status"),
            "records_returned": records_total,
            "average_records": avg_records,
            "freshness_hours": freshness_hours,
            "operational_status": operational,
            "alerts": alerts_for_source,
        }
        for alert in alerts_for_source:
            alerts.append(f"{sid}: {alert}")

    if verification:
        status = verification.get("status")
        if status in ("STALE", "INVALID_JSON", "INVALID_SCHEMA", "MISSING"):
            alerts.append(f"verified_boards:{status}")
        if verification.get("age_days") is not None and float(verification["age_days"]) > 14:
            alerts.append(f"verified_boards:expired({verification['age_days']}d)")

    for manifest in manifests:
        if int(manifest.get("sources_attempted") or 0) > 0 and int(manifest.get("records_output") or 0) == 0:
            alerts.append(f"empty_global_ingestion:{manifest.get('region')}:{manifest.get('chunk')}")

    return {
        "generated_at": current.isoformat(),
        "sources": sources_out,
        "alerts": alerts,
        "run_health": {
            "alerts": alerts,
            "alert_count": len(alerts),
        },
    }


def load_manifests(paths: list[str], input_dir: str | None = None) -> list[dict[str, Any]]:
    files: list[Path] = []
    for p in paths or []:
        path = Path(p)
        if path.is_dir():
            files.extend(sorted(path.glob("source_manifest*.json")))
        elif path.exists():
            files.append(path)
    if input_dir:
        d = Path(input_dir)
        if d.is_dir():
            files.extend(sorted(d.glob("source_manifest*.json")))
    manifests = []
    seen = set()
    for f in files:
        if str(f) in seen:
            continue
        seen.add(str(f))
        try:
            manifests.append(json.loads(f.read_text(encoding="utf-8")))
        except Exception as exc:
            print(f"[health] unable to read {f}: {exc}", file=sys.stderr)
    return manifests


def render_summary(report: dict[str, Any]) -> str:
    lines = ["## Source health", ""]
    alerts = report.get("alerts") or []
    if alerts:
        lines.append("### Alerts")
        for a in alerts:
            lines.append(f"- {a}")
        lines.append("")
    lines.append("| Source | Status | Last success | Consecutive failures | Success rate | Records | Last HTTP | Freshness (h) |")
    lines.append("|---|---|---|---|---|---|---|---|")
    for sid, s in sorted((report.get("sources") or {}).items()):
        lines.append(
            f"| {sid} | {s.get('operational_status')} | {s.get('last_success_at') or 'never'} | "
            f"{s.get('consecutive_failures')} | {s.get('success_rate')} | {s.get('records_returned')} | "
            f"{s.get('latest_http_status')} | {s.get('freshness_hours')} |"
        )
    return "\n".join(lines) + "\n"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Update and report source health from manifests.")
    ap.add_argument("--manifest", action="append", default=[])
    ap.add_argument("--input-dir", default=None)
    ap.add_argument("--state", default=str(DEFAULT_STATE))
    ap.add_argument("--output", default=None)
    ap.add_argument("--summary-md", default=None)
    ap.add_argument("--no-update", action="store_true", help="Do not write the health state file")
    ap.add_argument("--fail-on-alert", action="store_true")
    args = ap.parse_args(argv)

    manifests = load_manifests(args.manifest, args.input_dir)
    verification = None
    try:
        import fetch_sources
        verification = fetch_sources.evaluate_verification_file()
    except Exception:
        verification = None
    state = load_state(args.state)
    report = update_health(manifests, state, verification=verification)
    if not args.no_update:
        state["sources"] = report["sources"]
        state["updated_at"] = report["generated_at"]
        save_state(state, args.state)
    text = json.dumps(report, indent=2, ensure_ascii=False, default=str)
    if args.output:
        Path(args.output).write_text(text, encoding="utf-8")
    else:
        print(text)
    if args.summary_md:
        Path(args.summary_md).write_text(render_summary(report), encoding="utf-8")
    for alert in report["alerts"]:
        print(f"::warning title=Source health::{alert}")
    return 1 if (args.fail_on_alert and report["alerts"]) else 0


if __name__ == "__main__":
    raise SystemExit(main())
