# Source Coverage Matrix

This matrix reflects the repository's **current implemented and configured** coverage after Phase 1 hardening. It does not claim live job counts without execution evidence.

## Status legend
- **active/implemented**: adapter/fetch path exists in code and is wired.
- **registered/configured**: present in registry/config but not wired as a dedicated active fetch adapter in `scripts/fetch_sources.py` (or access/terms not verified).
- **search_only/manual_only/blocked**: not integrated for automated ingestion.

## Priority markets

| Market | Country/Scope | Existing wired sources | Configured/registered sources | Gap / next safe step |
|---|---|---|---|---|
| Pakistan | PK | Global ATS boards (verified/discovered), Remotive/RemoteOK/WWR/Himalayas/Jobicy/WorkingNomads/TheMuse via global feeds, JobSpy (Indeed/LinkedIn) regional run | Rozee.pk, Mustakbil (registry only) | Verify public/ToS-compliant access before adding adapters; improve PK location normalization and employer ATS discovery. |
| India | IN | Global ATS, JobSpy (Naukri/Indeed/LinkedIn), global remote feeds | Naukri portal registry entry (portal adapter not wired; JobSpy uses Naukri board) | Avoid duplicate Naukri adapter; only add direct API/feed if legally/technically verified. |
| GCC | AE,SA,QA,KW,BH,OM (+MENA region) | JobSpy (Bayt/Indeed/LinkedIn where mapped), ReliefWeb, global ATS/remote feeds | Bayt registry entry (JobSpy board used) | Add country-specific official portals only after access/ToS verification; keep country-level mappings explicit. |
| Europe | UK/IE/DE/FR/NL/BE/CH/AT/Nordics/PL/CZ/RO/GR/HU/ES/IT/PT | Arbeitnow, JobSpy (where enabled), Arbeitsagentur (DE), JobTech (SE), EURES via Stapply snapshot, global ATS/remote feeds | Bundesagentur/France Travail/Reed registry entries (direct API adapters not all wired; Arbeitsagentur wired) | Do not duplicate Stapply/EURES; add direct national APIs only when they provide incremental freshness/fields and access is confirmed. |
| Canada | CA | Global ATS/remote feeds, JobSpy mapping available; Stapply snapshot may include CA jobs | No dedicated Job Bank adapter wired | Confirm Job Bank coverage in Stapply before adding direct integration; add only if incremental and permitted. |
| United States | US | USAJOBS API (wired; runs when US region/feed selected or americas region), global ATS/remote feeds, Stapply snapshot | USAJOBS source configured in registry | USAJOBS requires `USAJOBS_API_KEY` + `USAJOBS_USER_AGENT`; JobSpy remains skipped for US by config. Actual record counts not verified in this environment (no live credentials/run). |

## Global/remote sources (wired)
- Stapply parquet snapshot (`stapply_parquet`) - global snapshot layer.
- ATS: Greenhouse, Lever, Ashby, Workable, SmartRecruiters, Workday, Personio, Recruitee, BambooHR.
- Public feeds: Remotive, Arbeitnow, RemoteOK, WeWorkRemotely RSS, GetOnBrd, ReliefWeb.
- National/global APIs wired: Arbeitsagentur (DE), JobTech (SE), MyCareersFuture (SG), Himalayas, Jobicy, Working Nomads, The Muse.
- Disabled by zero-paid policy: Jooble, Adzuna, Reed API adapters (kept as explicit disabled stubs).

## Registry-only / not yet safely wired
Rozee.pk, Mustakbil, Bdjobs, Naukri portal, Bayt portal, SEEK, Hello Work, Work24, France Travail, Reed portal, PhilJobNet, schema_jsonld crawler. These remain registered/configured but are not claimed as active ingestion adapters.

## Dedup/provenance
- Ingestion dedup uses deterministic keys (source+job id/URL hash in fetch normalization) and sync dedup/canonical merge in `scripts/sync_hf_jobs.py`.
- Original `apply_url`/source URL retained by normalizers.
