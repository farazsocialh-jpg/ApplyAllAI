# Remediation Tracker

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

| ID | Area | Item | Status | Evidence |
|---|---|---|---|---|
| A01 | Baseline | Branch and baseline documented | VERIFIED_COMPLETE | `docs/IMPLEMENTATION_BASELINE.md`, git branch `fix/global-market-enrichment` |
| A02 | Stapply | Six-chunk sharding fixed | VERIFIED_COMPLETE | DuckDB count query: 9,205,626 rows, 6 chunks x 1,534,271 |
| A03 | Verified boards | Fail-closed policy | VERIFIED_COMPLETE | Backend test removed with the backend; policy lives in `scripts/fetch_sources.py` |
| A04 | Runtime | Structured statuses/retries/health | VERIFIED_COMPLETE | `scripts/source_runtime.py`, tests pass |
| A05 | Country filter | Upstream `--country` | VERIFIED_COMPLETE | CLI tests pass |
| A06 | Career family | Upstream `--career-family` | VERIFIED_COMPLETE | CLI tests pass |
| A07 | Provenance | Provenance fields in records | VERIFIED_COMPLETE | sync tests pass |
| A08 | Manifest | Real source manifest metrics | VERIFIED_COMPLETE | sync tests pass |
| A09 | CI | Backend CI workflow | REMOVED | Backend deleted on 2026-12-20; see `README.md` |
| A10 | Cleanup | Safety guards | VERIFIED_COMPLETE | cleanup tests pass |
| A11 | Monitoring | Source health + health gate | VERIFIED_COMPLETE | tests pass |
| A12 | Tests | Comprehensive test suite | VERIFIED_COMPLETE | 40 new tests + existing tests pass |
| A13 | Live | Mustakbil | VERIFIED_COMPLETE | 500 records |
| A14 | Live | Canada Job Bank | VERIFIED_COMPLETE | 25 records (bounded) |
| A15 | Live | NAV | EMPTY_VALID | 0 ACTIVE items in tested pages |
| A16 | Live | JobTech | VERIFIED_COMPLETE | 100 records |
| A17 | Live | Arbeitnow | VERIFIED_COMPLETE | 300 records |
| A18 | Live | Remotive | VERIFIED_COMPLETE | 11 records |
| A19 | Live | RemoteOK | VERIFIED_COMPLETE | 100 records |
| A20 | Live | WeWorkRemotely | VERIFIED_COMPLETE | 100 records |
| A21 | Live | Himalayas | VERIFIED_COMPLETE | 20 records |
| A22 | Live | Jobicy | VERIFIED_COMPLETE | 100 records |
| A23 | Live | GetOnBrd | VERIFIED_COMPLETE | 321 records |
| A24 | Live | ATS Greenhouse | VERIFIED_COMPLETE | 25 records |
| A25 | Live | ATS Ashby | VERIFIED_COMPLETE | 7 records |
| A26 | Live | Arbeitsagentur | BLOCKED_EXTERNAL | HTTP 403 |
| A27 | Live | WorkingNomads | BLOCKED_EXTERNAL | HTTP 404 |
| A28 | Live | TheMuse | BLOCKED_EXTERNAL | HTTP 403 |
| A29 | Live | ReliefWeb | BLOCKED_EXTERNAL | HTTP 403 (appname) |
| A30 | Live | USAJOBS | BLOCKED_EXTERNAL | Missing credentials |
| A31 | Live | JobSpy | IMPLEMENTED_NOT_VERIFIED | Not run in this environment |
| A32 | Docs | Required docs | VERIFIED_COMPLETE | This repository |

Note: IDs beyond A30 are supporting items; the final A01-A30 table is in `docs/PHASE_COMPLETION_REPORT.md`.