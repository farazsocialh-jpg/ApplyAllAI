# Source Adapter Guide

## Goal
Add or improve sources without duplication, without paid APIs, and without breaking existing ingestion.

## Before adding a source
1. Check `data/source_registry.json`, `scripts/fetch_sources.py`, `scripts/sync_hf_jobs.py`, and docs for existing coverage.
2. Confirm the source gives **incremental** coverage (market, freshness, fields, or reliability).
3. Confirm access method is permitted (public API/RSS/official feed/explicitly allowed pages). Do not bypass auth/CAPTCHAs/robots/rate limits.
4. Document status: `registered | implemented | verified | active | degraded | blocked | disabled | search_only`.

## Adapter shape (current codebase convention)
`scripts/fetch_sources.py` uses async fetch functions returning normalized records:
- `fetch_<source>()` / ATS-specific functions.
- Normalize via `normalize_record(...)`.
- Isolate failures (log and return empty/partial; never crash whole run).
- Respect timeouts, pagination limits, and retry/backoff where used.

If refactoring, keep compatibility with current callers (`fetch_region_async`, `fetch_portals`, ATS loaders).

## Required metadata
Add/update `data/source_registry.json` with: `source_id`, `source_name`, `category`, `country_coverage`, `method`, `auth_required`, `terms_reference`, `robots_txt_status`, `collection_frequency`, `active`, `verified`, `reliability_score`.

## Normalized fields
Preserve existing fields and populate when available:
`job_id, title, company, country, category, location, remote, description_text, salary_min/max, posted_at, closing_date, apply_url, source`.
Keep source provenance (`source`) and original application URL.

## Safety rules
- No secrets in git.
- No paid/unauthorized endpoints.
- No synthetic jobs.
- Do not mark active without real fetch evidence.
- Add tests with mocked HTTP/fixtures; no live dependency in default tests.
