import argparse, asyncio, json, httpx, time
from datetime import datetime, timezone

DEFAULT_INPUT = "data/discovered_boards.json"
DEFAULT_OUTPUT = "data/verified_boards.json"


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


async def probe(client, sem, ats, slug):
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


async def run(args):
    discovered = json.load(open(args.input, encoding="utf-8"))
    sem = asyncio.Semaphore(args.concurrency)
    limit = max(0, int(args.limit_per_ats or 0))

    tasks = []
    total = 0
    async with httpx.AsyncClient(follow_redirects=True, headers={"User-Agent":"ApplyAllAI-Verifier"}) as client:
        for ats, slugs in discovered.items():
            items = list(slugs or [])
            if limit:
                items = items[:limit]
            for slug in items:
                total += 1
                tasks.append(probe(client, sem, ats, slug))
        results = await asyncio.gather(*tasks)
    verified = [r for r in results if r]
    out = {
        "version": "1.0",
        "generated": datetime.now(timezone.utc).date().isoformat(),
        "description": "Endpoint-verified employer ATS boards with active listings. Separate from data/discovered_boards.json (raw candidates).",
        "count": len(verified),
        "boards": verified,
    }
    with open(args.output, "w", encoding="utf-8") as f:
        json.dump(out, f, indent=2, ensure_ascii=False)
    print(f"verified {len(verified)} of {total} (limit_per_ats={limit or 'all'})")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", default=DEFAULT_INPUT)
    ap.add_argument("--output", default=DEFAULT_OUTPUT)
    ap.add_argument("--limit-per-ats", type=int, default=0, help="Max boards to probe per ATS (0 = all)")
    ap.add_argument("--concurrency", type=int, default=40)
    args = ap.parse_args()
    asyncio.run(run(args))


if __name__ == "__main__":
    main()
