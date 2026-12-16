# Source Coverage Matrix

This matrix reflects the repository's current implemented and configured coverage after the global market enrichment work. It does not claim live job counts without execution evidence.

## Status legend

- **active/verified**: adapter runs and returned records in live validation.
- **active/unverified**: adapter runs but credentials or network access are missing.
- **empty_valid**: adapter runs and returns zero jobs legitimately.
- **blocked**: adapter exists but external access failed in live validation.
- **registered only**: present in registry/config but not wired as an active fetch adapter.

## Market coverage

| Market | Country/Scope | Verified live sources | Blocked or limited sources | Gap / next safe step |
|---|---|---|---|---|
| Pakistan | PK | Mustakbil RSS (500) | Rozee.pk no public API | Keep Mustakbil; do not scrape Rozee |
| India | IN | Global feeds and JobSpy path | Naukri portal no public API; NCS needs partner approval | Use JobSpy where configured; no direct portal scraper |
| GCC | AE,SA,QA,KW,BH,OM | Global feeds, ReliefWeb if appname set | Bayt portal no public API | Set `RELIEFWEB_APPNAME`; no Bayt scraper |
| Europe | DE,SE,NO and others | Arbeitnow (300), JobTech (100), GetOnBrd (321) | Arbeitsagentur 403; NAV empty_valid | Fix Arbeitsagentur origin/API key; keep NAV filter |
| Canada | CA | Canada Job Bank (25 bounded) | Job Bank is monthly open data; no direct job URL | Use Job Bank search URL as apply URL |
| United States | US | Global feeds and ATS boards | USAJOBS blocked without credentials | Set `USAJOBS_API_KEY` and `USAJOBS_USER_AGENT` |
| Global remote | GLOBAL_REMOTE | Remotive, RemoteOK, WeWorkRemotely, Himalayas, Jobicy | WorkingNomads 404, TheMuse 403 | Update endpoints or disable |
| Employer ATS | Global | Greenhouse (25), Ashby (7) | Verified-board policy fail-closed | 2369 verified boards, generated 2026-12-15 |

## Global snapshot

- Stapply parquet snapshot: 9,205,626 total rows; deterministic six-chunk sharding; 1,534,271 rows per chunk.
- Stapply is the critical source in the health policy.

## Disabled by policy

Jooble, Adzuna, and Reed adapters return `DISABLED` and are not used. No paid API or aggregator is used.

## Provenance

Every normalized record includes `source_id`, `source_name`, `source_url`, `source_job_id`, `first_seen_at`, `last_seen_at`, `ingested_at`, `country_code`, `career_family`, `content_hash`, and `deduplication_key`. Sync writes these columns to parquet.