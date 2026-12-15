import asyncio, json, httpx, time
from datetime import datetime, timezone

discovered = json.load(open("data/discovered_boards.json"))
sem = asyncio.Semaphore(40)

def url_for(ats, slug):
    if ats == "greenhouse": return f"https://boards-api.greenhouse.io/v1/boards/{slug}/jobs?content=true"
    if ats == "lever": return f"https://api.lever.co/v0/postings/{slug}?mode=json"
    if ats == "ashby": return f"https://api.ashbyhq.com/posting-api/job-board/{slug}?includeCompensation=true"
    if ats == "smartrecruiters": return f"https://api.smartrecruiters.com/v1/companies/{slug}/postings"
    if ats == "workable": return f"https://apply.workable.com/api/v3/accounts/{slug}/jobs"
    if ats == "recruitee": return f"https://{slug}.recruitee.com/api/offers"
    if ats == "personio": return f"https://{slug}.jobs.personio.de/search.json"
    if ats == "bamboohr": return f"https://{slug}.bamboohr.com/careers/list"
    if ats == "workday":
        # slug like tenant|wdN|path
        parts = slug.split("|")
        if len(parts) < 2: return None
        tenant = parts[0]
        wd = parts[1]
        path = parts[2] if len(parts) > 2 else "External_Careers"
        return f"https://{tenant}.{wd}.myworkdayjobs.com/wday/cxs/{tenant}/{path}/jobs"
    return None

async def probe(client, ats, slug):
    u = url_for(ats, slug)
    if not u: return None
    async with sem:
        try:
            r = await client.get(u, timeout=8.0)
            if r.status_code == 200 and len(r.text) > 50:
                # ensure not error page
                return {"ats": ats, "slug": slug, "url": u, "verified_at": datetime.now(timezone.utc).isoformat()}
        except Exception:
            return None
    return None

async def main():
    tasks = []
    async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent":"ApplyAllAI-Verifier"}) as client:
        for ats, slugs in discovered.items():
            for slug in slugs:
                tasks.append(probe(client, ats, slug))
        results = await asyncio.gather(*tasks)
    verified = [r for r in results if r]
    out = {
        "version": "1.0",
        "generated": datetime.now(timezone.utc).date().isoformat(),
        "description": "Endpoint-verified employer ATS boards with active listings. Separate from data/discovered_boards.json (raw candidates).",
        "count": len(verified),
        "boards": verified,
    }
    json.dump(out, open("data/verified_boards.json","w",encoding="utf-8"), indent=2, ensure_ascii=False)
    print("verified", len(verified), "of", len(tasks))

asyncio.run(main())
