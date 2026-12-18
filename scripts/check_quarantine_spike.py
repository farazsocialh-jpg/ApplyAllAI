#!/usr/bin/env python3
"""Fail when quarantine count exceeds a baseline threshold."""

import argparse
import json
import sys
from pathlib import Path


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--quarantine", required=True, help="Path to quarantine JSONL")
    ap.add_argument("--baseline", type=int, default=100, help="Allowed baseline count")
    ap.add_argument("--ratio", type=float, default=2.0, help="Allowed multiplier over baseline")
    args = ap.parse_args()

    path = Path(args.quarantine)
    if not path.exists():
        print(f"quarantine file not found: {path}")
        return 0
    count = 0
    with path.open(encoding="utf-8") as f:
        for line in f:
            if line.strip():
                count += 1
    limit = max(args.baseline, 1) * args.ratio
    print(f"quarantine count={count} baseline={args.baseline} limit={limit}")
    if count > limit:
        print("::error title=Quarantine spike::quarantine count exceeds allowed limit")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
