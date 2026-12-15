"""Download the DuckDB httpfs extension into an image-local directory.

The API container has no reliable writable home directory, and /tmp can be
shadowed by a runtime mount.  Caching the extension at build time means the
first job search does not have to fetch it (and does not fail when the
network is slow).

Usage: python3 scripts/prefetch_httpfs.py [target_dir]
"""

from __future__ import annotations

import sys
from pathlib import Path

import duckdb

DEFAULT_TARGET = "/app/.duckdb_extensions"


def main(argv: list[str] | None = None) -> None:
    args = sys.argv[1:] if argv is None else argv
    target = Path(args[0] if args else DEFAULT_TARGET)
    target.mkdir(parents=True, exist_ok=True)
    con = duckdb.connect()
    try:
        con.execute(f"SET extension_directory='{target}'")
        con.execute("INSTALL httpfs")
    finally:
        con.close()
    print(f"httpfs installed in {target}")


if __name__ == "__main__":
    main()
