#!/usr/bin/env python3
"""Focused tests for GCC eligibility persistence into Parquet and edge shards."""

import contextlib
import gzip
import json
import sys
import tempfile
import unittest
from pathlib import Path

import duckdb

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import fetch_sources  # noqa: E402
import gcc_ats  # noqa: E402
import sync_hf_jobs  # noqa: E402


class GccEligibilityPersistenceTest(unittest.TestCase):
    def _gcc_record(self):
        raw = {
            "title": "HSE Engineer",
            "company": "QatarEnergy",
            "location": "Doha, Qatar",
            "country": "QA",
            "description": "This role is reserved for Qatari nationals under Qatarisation.",
            "apply_url": "https://example.invalid/jobs/1",
            "posted_at": "2026-12-24",
        }
        record = fetch_sources.normalize_record(raw, "gcc_test")
        gcc_ats.apply_nationalization(record, raw["title"], raw["description"])
        return record

    def test_gcc_eligibility_reaches_index_and_edge_shard(self):
        record = self._gcc_record()
        self.assertEqual("UNCLEAR", record["eligibility"])
        self.assertEqual(
            ["national_only:qatarisation"], record["eligibility_blockers"]
        )
        self.assertEqual("Qatarisation", record["eligibility_evidence"][0]["source"])

        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            input_path = tmp_path / "jobs.jsonl"
            out_dir = tmp_path / "out"
            input_path.write_text(
                json.dumps(record, ensure_ascii=False) + "\n", encoding="utf-8"
            )
            with contextlib.chdir(tmp_path):
                sync_hf_jobs.main(
                    [
                        "--input",
                        str(input_path),
                        "--output-dir",
                        str(out_dir),
                        "--dry-run",
                        "--skip-jd-parse",
                    ]
                )

            index_files = list(out_dir.glob("*/*/index.parquet"))
            self.assertEqual(1, len(index_files))
            con = duckdb.connect()
            row = con.execute(
                "SELECT eligibility, eligibility_evidence, eligibility_blockers "
                "FROM read_parquet(?)",
                [str(index_files[0])],
            ).fetchone()
            self.assertEqual("UNCLEAR", row[0])
            evidence = json.loads(row[1])
            self.assertEqual("Qatarisation", evidence[0]["source"])
            self.assertEqual("Qatari nationals", evidence[0]["quote"])
            self.assertEqual(["national_only:qatarisation"], json.loads(row[2]))

            shard_files = list((out_dir / "shards" / "QA").glob("*.json.gz"))
            self.assertTrue(shard_files)
            with gzip.open(shard_files[0], "rt", encoding="utf-8") as handle:
                listing = json.load(handle)["listings"][0]
            self.assertEqual("UNCLEAR", listing["eligibility"])
            self.assertEqual(
                ["national_only:qatarisation"], listing["eligibility_blockers"]
            )
            self.assertEqual("Qatarisation", listing["eligibility_evidence"][0]["source"])

    def test_older_partition_without_eligibility_columns_gets_defaults(self):
        with tempfile.TemporaryDirectory() as tmp:
            old_path = Path(tmp) / "index.parquet"
            con = duckdb.connect()
            con.execute(
                """
                CREATE TABLE old (
                    job_id VARCHAR, title VARCHAR, company VARCHAR, country VARCHAR,
                    category VARCHAR, location VARCHAR, remote BOOLEAN,
                    salary_min DOUBLE, salary_max DOUBLE, posted_at DATE,
                    closing_date DATE, apply_url VARCHAR
                )
                """
            )
            con.execute(
                "INSERT INTO old VALUES ('old-1', 'Analyst', 'Acme', 'QA', 'data_ai', "
                "'Doha', false, NULL, NULL, DATE '2026-12-24', NULL, "
                "'https://example.invalid/old-1')"
            )
            con.execute(
                "COPY old TO ? (FORMAT PARQUET)", [str(old_path)]
            )
            columns = sync_hf_jobs._index_select_columns(con, str(old_path))
            row = con.execute(
                f"SELECT eligibility, eligibility_evidence, eligibility_blockers "
                f"FROM (SELECT {columns} FROM read_parquet(?))",
                [str(old_path)],
            ).fetchone()
            self.assertEqual(("UNCLEAR", "[]", "[]"), row)


if __name__ == "__main__":
    unittest.main()
