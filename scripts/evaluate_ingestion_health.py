#!/usr/bin/env python3
"""Evaluate ingestion run manifests against the health policy.

Exit code 0 = COMPLETE or allowed PARTIAL; exit code 1 = FAILED per policy.
Writes a GitHub Actions step summary when --summary is provided.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import source_runtime  # noqa: E402


def load_json_arg(value: str) -> dict:
    p = Path(value)
    if p.exists():
        return json.loads(p.read_text(encoding="utf-8"))
    return json.loads(value)


def render_summary(manifests: list[dict], verdicts: list[dict]) -> str:
    lines = ["## Ingestion health verdict", ""]
    for m, v in zip(manifests, verdicts):
        lines.append(
            f"- Region `{m.get('region')}` chunk `{m.get('chunk')}`: **{v['outcome']}** "
            f"(sources attempted {m.get('sources_attempted', 0)}, "
            f"succeeded {m.get('sources_succeeded', 0)}, "
            f"empty {m.get('sources_empty_valid', 0)}, "
            f"failed {m.get('sources_failed', 0)}, "
            f"blocked {m.get('sources_blocked', 0)}, "
            f"skipped {m.get('sources_skipped', 0)}; "
            f"records accepted {m.get('records_accepted', 0)}, output {m.get('records_output', 0)})"
        )
        for reason in v.get("reasons") or []:
            lines.append(f"  - {reason}")
    gcc_executions = [
        ex
        for m in manifests
        for ex in (m.get("executions") or [])
        if str(ex.get("source_id") or "").startswith("gcc_")
    ]
    if gcc_executions:
        lines.append("")
        lines.append("### GCC employer coverage")
        lines.append("| Employer | Country | ATS | Status | HTTP | Jobs | Note |")
        lines.append("|---|---|---|---|---|---|---|")
        for ex in gcc_executions:
            meta = ex.get("metadata") or {}
            note = str(ex.get("error_message") or meta.get("note") or "")[:120].replace("|", "/")
            lines.append(
                f"| {meta.get('employer') or ex.get('source_id')} | {ex.get('country') or meta.get('country') or ''} | "
                f"{meta.get('ats') or ''} | {ex.get('status')} | {ex.get('http_status') or ''} | "
                f"{ex.get('records_accepted', 0)} | {note} |"
            )
    lines.append("")
    lines.append("Blocked/failed source detail:")
    for m in manifests:
        for ex in m.get("executions") or []:
            if ex.get("status") not in ("SUCCESS", "SUCCESS_WITH_WARNINGS", "EMPTY_VALID"):
                lines.append(
                    f"- `{ex.get('source_id')}`: {ex.get('status')} "
                    f"{('(' + str(ex.get('error_message'))[:160] + ')') if ex.get('error_message') else ''}"
                )
    return "\n".join(lines) + "\n"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("manifests", nargs="+", help="source_manifest*.json paths (or directories)")
    ap.add_argument("--policy", default=None, help="JSON file or inline JSON for health policy")
    ap.add_argument("--summary", default=None, help="Write markdown summary to this path")
    ap.add_argument("--output", default=None, help="Write verdict JSON to this path")
    args = ap.parse_args(argv)

    files: list[Path] = []
    for item in args.manifests:
        p = Path(item)
        if p.is_dir():
            files.extend(sorted(p.glob("source_manifest*.json")))
        elif p.exists():
            files.append(p)
    manifests = []
    for f in files:
        try:
            manifests.append(json.loads(f.read_text(encoding="utf-8")))
        except Exception as exc:
            print(f"[health] unreadable manifest {f}: {exc}", file=sys.stderr)
    if not manifests:
        print("[health] no source manifests found", file=sys.stderr)
        return 1
    policy = {}
    if args.policy:
        policy = load_json_arg(args.policy)
    verdicts = [source_runtime.evaluate_health_policy(m, policy) for m in manifests]
    exit_code = 1 if any(v["exit_code"] != 0 for v in verdicts) else 0
    if exit_code != 0:
        worst = "FAILED"
    elif any(v["outcome"] == "PARTIAL" for v in verdicts):
        worst = "PARTIAL"
    else:
        worst = "COMPLETE"
    result = {
        "overall_outcome": worst,
        "exit_code": exit_code,
        "verdicts": verdicts,
    }
    if args.output:
        Path(args.output).write_text(json.dumps(result, indent=2), encoding="utf-8")
    summary = render_summary(manifests, verdicts)
    if args.summary:
        Path(args.summary).write_text(summary, encoding="utf-8")
    print(summary)
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
