"""Multi-engine job connectors used by :mod:`backend.app.services.job_search`."""

from .ats_engine import (
    ATS_ENDPOINTS,
    SEED_COMPANIES,
    discover_from_common_crawl,
    fetch_board,
    sync_ats,
)
from .boards_engine import (
    BoardCircuitBreaker,
    linkedin_guest_search,
    parse_linkedin_cards,
    search_boards,
)
from .pro_api_engine import configured_provider, pro_allowed, search_pro
from .public_feeds_engine import (
    FEED_SOURCES,
    fetch_arbeitnow,
    fetch_himalayas,
    fetch_hn_whoishiring,
    fetch_jobicy,
    fetch_public_feeds,
    fetch_remoteok,
    fetch_remotive,
    fetch_weworkremotely,
)
from .web_crawler_engine import crawl_site, extract_jobpostings

__all__ = [
    "ATS_ENDPOINTS",
    "SEED_COMPANIES",
    "BoardCircuitBreaker",
    "configured_provider",
    "crawl_site",
    "discover_from_common_crawl",
    "extract_jobpostings",
    "fetch_arbeitnow",
    "fetch_board",
    "fetch_himalayas",
    "fetch_hn_whoishiring",
    "fetch_jobicy",
    "fetch_public_feeds",
    "fetch_remoteok",
    "fetch_remotive",
    "fetch_weworkremotely",
    "FEED_SOURCES",
    "linkedin_guest_search",
    "parse_linkedin_cards",
    "pro_allowed",
    "search_boards",
    "search_pro",
    "sync_ats",
]
