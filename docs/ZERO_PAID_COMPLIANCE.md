# Zero-Paid-API Commercial Compliance (Phase 6)

> **Document history:** This document was written before 2026-12-20. The
> FastAPI backend, Cloudflare Worker/D1, Vercel wrapper, PostgreSQL and Redis
> were removed from this repository on that date. Statements below that
> describe them are a record of the earlier design, not the current
> architecture. See `README.md` for the current design: the Android app reads
> Hugging Face Parquet shards and free public feeds, and keeps all user data on
> the device.

This document audits every job-discovery provider used by ApplyAllAI. It records
what is disabled, what remains, the access limits to respect, and the
infrastructure needed to run the product without paid job APIs.

## 1. Policy and summary

- The discovery system uses **zero paid third-party job APIs**. No paid job API
  key is required at build time or run time.
- JSearch (RapidAPI), SerpAPI (Google Jobs), Jooble, Adzuna and Reed are
  **disabled** in code and removed from scheduled workflows. Legacy keys in the
  environment cannot open the gate.
- Remaining sources are free public feeds, free public/national job APIs,
  direct employer ATS boards, public career-page crawling, best-effort board
  connectors, and the free Hugging Face dataset/catalog.
- `tier="pro"` no longer calls any paid provider. Pro is an application tier
  label only for discovery; all discovery sources are free.
- Direct employer application links win deduplication (`SOURCE_PRIORITY` puts
  `ats_*` above `schema_jsonld` above aggregator mirrors).

## 2. Disabled paid providers

| Provider | Previous role | Status | Evidence |
| --- | --- | --- | --- |
| JSearch (RapidAPI) | Paid Google-for-Jobs gap filler | Disabled | `pro_api_engine.PAID_JOB_APIS_ENABLED = False`; `configured_provider()` returns `None`; `job_search.py` has no paid call |
| SerpAPI Google Jobs | Paid gap filler | Disabled | Same gate; no workflow secret |
| Jooble | Keyed aggregator | Disabled | `fetch_jooble()` returns `[]`; removed from `NATIONAL_SOURCES` and `sync_jobs.yml` |
| Adzuna | Keyed aggregator | Disabled | `fetch_adzuna()` returns `[]`; removed from `NATIONAL_SOURCES` and `sync_jobs.yml` |
| Reed | Keyed UK API | Disabled | `fetch_reed()` returns `[]`; removed from `NATIONAL_SOURCES` and `sync_jobs.yml` |

`sync_jobs.yml` keeps only `USAJOBS_API_KEY`, `USAJOBS_USER_AGENT`,
`RELIEFWEB_APPNAME` and `HF_TOKEN`. USAJOBS is a free official US government API
and ReliefWeb is a free UN OCHA API; neither is a paid commercial job API.

## 3. Active free providers and limits

Rate limits below are operational guidance. Public APIs can change their terms
at any time; keep polling conservative, cache results, and honor `403/429`.

| Provider | Category | Cost / key | Limits and restrictions | Infrastructure / control |
| --- | --- | --- | --- | --- |
| Greenhouse, Lever, Ashby, Workable, SmartRecruiters, Recruitee | Direct employer ATS boards | Free public board APIs, no key | Free but fair-use; poll only known company slugs, avoid hammering a single board | `sync_ats` uses bounded concurrency (24 workers); increase cooldown if a board returns 429 |
| Personio, BambooHR, Workday | Direct employer career APIs/RSS | Free public endpoints, no key | Per-employer endpoints; respect public XML/JSON limits; no bulk scraping beyond published board | Scheduled fetch with small concurrency and per-source isolation |
| Schema.org JSON-LD career pages / web crawler | Direct employer pages | Free HTTP, no key | Respect `robots.txt`, site terms and crawl politeness; only public career pages; SSRF guard blocks private addresses | `web_crawler_engine` with URL guard and timeouts |
| Remotive | Free public remote job API | Free, no key | Free API; use reasonable polling (6-hour sync, 100-item pages) and keep attribution/labels | `public_feeds_engine`, shared cache |
| Arbeitnow | Free public job board API | Free, no key | Public API, no key; fair-use polling and page limits (100 rows per sync) | `public_feeds_engine`, shared cache |
| RemoteOK | Free public API | Free, no key | Public API; fair-use; respect rate/attribution expectations | `public_feeds_engine`, 100 rows per sync |
| We Work Remotely RSS | Public RSS | Free, no key | Public RSS feed; poll at most every few hours | `public_feeds_engine` RSS parser |
| Himalayas, Jobicy, Working Nomads, The Muse, GetOnBrd | Free remote/regional job APIs | Free, no key | Public APIs with undocumented fair-use limits; bounded page sizes and scheduled polling | `public_feeds_engine` and `fetch_sources.py`; failures isolated per source |
| ReliefWeb (UN OCHA) | Free humanitarian API | Free; app name string | Free API with `appname`; undocumented rate limits, bounded limit/offset | `fetch_sources.py` scheduled sync |
| USAJOBS | Free official US government API | Free API key + required User-Agent | Official API requires key and User-Agent; obey usage limits | GitHub Actions secret, scheduled sync |
| Arbeitsagentur (Germany) | Free public government API | Free, no key | Public API, polite polling | Scheduled national sync |
| JobTech Dev (Sweden) | Free public labour-market API | Free, no key | Public API, bounded page size | Scheduled national sync |
| MyCareersFuture (Singapore) | Free public government API | Free, no key | Public API, bounded page size | Scheduled national sync |
| LinkedIn guest API / JobSpy boards (Indeed, Glassdoor, ZipRecruiter, Bayt, Naukri, Seek) | Best-effort public board connectors | Free scraping/freemium, no paid key | **No contractual scraping permission.** Sites may block or change markup; ToS can restrict automated access. Keep disabled or best-effort only | `boards_engine`: jitter, cache, per-board circuit breaker opens on 403/429; failures return empty |
| Hugging Face dataset `Ferax12/applyallai-jobs` + datasets-server | Free hosted catalog / Parquet search | Free, optional `HF_TOKEN` for Hub access | Hosted infrastructure has fair-use and rate limits; DuckDB memory capped at 64 MB and 1 thread; one partition per query; 25 s timeout; query results cached | `DiscoveryClient` HF guard; no paid API |
| Stapply global snapshot Parquet (scheduled sync) | Free public dataset snapshot | Free, no key | Public dataset; bounded lookback days and chunked fetch | `fetch_sources.py` chunked GitHub Actions sync |

## 4. Operational costs and infrastructure dependencies

- **Paid job API spend: $0.** No paid provider is configured, called or billed.
- **Server side: none.** The FastAPI backend, PostgreSQL, Redis, the Cloudflare
  Worker/D1 and the Vercel wrapper were removed. Discovery runs as scheduled
  GitHub Actions jobs that write the free Hugging Face dataset; the Android app
  reads the shards directly.
- **Discovery sync**: GitHub Actions scheduled workflow (free tier for public
  repositories; private repositories consume Actions minutes) writes a free
  Hugging Face dataset artifact and shards. Hugging Face Hub storage is free
  for public datasets.
- **Android client**: on-device CV parsing, ONNX embeddings/NER, Room +
  SQLCipher. No paid server API is required: the app reads the free Hugging
  Face shards and free public feeds.
- **Embeddings/ranking**: default local CPU model, no paid LLM or embedding
  API for discovery. Optional local model files increase app size only.
- **Egress/compute**: the only recurring costs are GitHub Actions minutes and
  bandwidth for scheduled sync and Hugging Face dataset reads. No per-request
  job API metering exists.

## 5. Source URL policy

- ATS and Schema.org sources are tagged as direct employer sources and always
  win duplicate resolution over aggregators and mirrors
  (`scripts/fetch_sources.py`, `SOURCE_PRIORITY`).
- The original `job_url` / `apply_url` from the employer source is preserved;
  canonicalization strips tracking parameters but does not replace the
  application host.
- The dedupe rule is implemented in the ingestion scripts in `scripts/`. The
  Python service tests were removed with the backend.
- Aggregator rows are the fallback only when no direct employer listing exists;
  disabled paid aggregators cannot be a fallback.

## Phase 1 hardening notes (2026-12-16)
- USAJOBS is a public API but requires a registered API key/user-agent; it is only called when configured and is never exposed to unrelated publish steps.
- Verified ATS board ingestion now prefers endpoint-verified boards (`data/verified_boards.json`) over raw discovered candidates.
- Coverage reporting uses a small manifest (counts/metadata only), not full job descriptions or secrets.
- No paid aggregators, CAPTCHA bypass, proxy evasion, or unauthorized private endpoints were added.
