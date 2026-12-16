# Global Market Coverage Report

Generated from live validation on 2026-12-16.

## Live validation summary

- Sources tested: 18
- Operational: 11
- Blocked or failed: 4
- Skipped for configuration: 1
- Empty valid: 1
- Total records: 1,609 (bounded live run)

## Live results

| Source | Status | Records | Notes |
|---|---|---:|---|
| Mustakbil | SUCCESS | 500 | Pakistan RSS |
| Canada Job Bank | SUCCESS_WITH_WARNINGS | 25 | Monthly open data, bounded sample |
| NAV Arbeidsplassen | EMPTY_VALID | 0 | No ACTIVE items in tested pages |
| Arbeitsagentur | BLOCKED_EXTERNAL | 0 | HTTP 403 |
| JobTech | SUCCESS | 100 | Sweden |
| Arbeitnow | SUCCESS | 300 | Germany/Europe |
| Remotive | SUCCESS | 11 | Global remote |
| RemoteOK | SUCCESS | 100 | Global remote |
| WeWorkRemotely | SUCCESS | 100 | Global remote |
| Himalayas | SUCCESS | 20 | Global remote |
| Jobicy | SUCCESS | 100 | Global remote |
| WorkingNomads | FAILED | 0 | HTTP 404 |
| TheMuse | BLOCKED_EXTERNAL | 0 | HTTP 403 |
| GetOnBrd | SUCCESS | 321 | LATAM/remote |
| ReliefWeb | BLOCKED_EXTERNAL | 0 | Needs registered appname |
| USAJOBS | SKIPPED_CONFIGURATION | 0 | Missing credentials |
| ATS Greenhouse | SUCCESS | 25 | Verified board |
| ATS Ashby | SUCCESS | 7 | Verified board |

## Stapply snapshot

- Total rows: 9,205,626
- Chunk size: 1,534,271 rows per chunk
- Six chunks validated by count query

## External blockers

- USAJOBS requires `USAJOBS_API_KEY` and `USAJOBS_USER_AGENT`.
- ReliefWeb requires a registered `RELIEFWEB_APPNAME`.
- Arbeitsagentur returned 403 from this environment.
- WorkingNomads endpoint returned 404.
- TheMuse returned 403.
- NAV returned only INACTIVE items in tested pages.
- NCS India, Rozee.pk, Naukri, Bayt, France Travail, and others have no verified public API.