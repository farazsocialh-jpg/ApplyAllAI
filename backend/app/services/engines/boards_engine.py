"""Best-effort major-board connectors (JobSpy + LinkedIn's public guest API).

These boards are freemium, not contractually scrapable: every call is rate
limited with jitter, cached for 6-12 hours and protected by a per-board circuit
breaker.  A 403/429 opens the breaker and returns an empty list instead of
raising, so a blocked board can never take down ``/jobs/search``.
"""

from __future__ import annotations

import logging
import random
import re
import time
from datetime import datetime, timezone
from typing import Any, Callable, Iterable, Mapping, Sequence
from urllib.parse import quote

from .common import DEFAULT_SEARCH_TTL, get_search_cache, stable_key
try:
    from ..connector_registry import get_connector_registry
except Exception:  # pragma: no cover
    def get_connector_registry():  # type: ignore[misc]
        return None
from ..html_text import html_to_markdown
from ..job_index import (
    NormalizedJob,
    normalize_employment_type,
    normalize_work_mode,
    parse_salary_range,
    strip_html,
)

logger = logging.getLogger(__name__)

BOARDS = ("linkedin", "indeed", "glassdoor", "zip_recruiter", "bayt", "naukri", "seek")

_LINKEDIN_WORK_MODE = {"remote": "2", "onsite": "1", "hybrid": "3"}
_LINKEDIN_JOB_TYPE = {
    "full-time": "F",
    "part-time": "P",
    "contract": "C",
    "internship": "I",
}


class BlockedBoard(RuntimeError):
    """The board replied 403/429 (or otherwise refused the request)."""

    def __init__(self, status_code: int) -> None:
        self.status_code = int(status_code)
        super().__init__(f"board refused request ({self.status_code})")


class BoardCircuitBreaker:
    """Per-board, process-local breaker.

    Authentication blocks (403/429) open immediately; ordinary transport errors
    open after ``failure_threshold`` consecutive failures.
    """

    def __init__(
        self,
        *,
        failure_threshold: int = 3,
        open_seconds: float = 900.0,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.failure_threshold = max(1, int(failure_threshold))
        self.open_seconds = max(0.0, float(open_seconds))
        self._clock = clock
        self._failures: dict[str, int] = {}
        self._open_until: dict[str, float] = {}

    def is_open(self, board: str) -> bool:
        until = self._open_until.get(board)
        if until is None:
            return False
        if self._clock() >= until:
            self._open_until.pop(board, None)
            self._failures[board] = 0
            return False
        return True

    def record_success(self, board: str) -> None:
        self._failures[board] = 0
        self._open_until.pop(board, None)

    def record_failure(self, board: str, *, blocked: bool = False) -> None:
        failures = self._failures.get(board, 0) + 1
        self._failures[board] = failures
        if blocked or failures >= self.failure_threshold:
            self._open_until[board] = self._clock() + self.open_seconds

    def reset(self) -> None:
        self._failures.clear()
        self._open_until.clear()


BREAKER = BoardCircuitBreaker()


def _date(value: Any) -> datetime | None:
    if value in (None, ""):
        return None
    text = str(value).strip().replace("Z", "+00:00")[:10] if not isinstance(value, (int, float)) else None
    if text is None:
        return None
    try:
        parsed = datetime.fromisoformat(text)
    except ValueError:
        return None
    return parsed.replace(tzinfo=timezone.utc) if parsed.tzinfo is None else parsed.astimezone(timezone.utc)


def _jobspy_row(source: str, row: Mapping[str, Any]) -> NormalizedJob | None:
    def clean(key: str) -> Any:
        value = row.get(key)
        if value is None:
            return None
        if isinstance(value, float) and value != value:  # NaN
            return None
        return value

    title = strip_html(clean("title"))[:300]
    url = str(clean("job_url") or "").strip()
    company = strip_html(clean("company"))[:200]
    if not title or not url:
        return None
    location = str(clean("location") or "").strip()
    description = html_to_markdown(clean("description"))
    min_salary, max_salary, currency = parse_salary_range(
        clean("min_amount"), clean("max_amount"), clean("currency")
    )
    remote = clean("is_remote")
    return NormalizedJob(
        source=source,
        source_job_id=str(clean("id") or "").strip() or None,
        title=title,
        company=company or "Unspecified employer",
        location_text=location or None,
        country=str(clean("country") or "").strip().upper()[:2] or None,
        work_mode=normalize_work_mode(
            "remote" if remote is True else None,
            location=location,
            title=title,
            description=description,
        ),
        employment_type=normalize_employment_type(clean("job_type"), description=description),
        salary_min=min_salary,
        salary_max=max_salary,
        salary_currency=currency,
        description=description or None,
        posted_at=_date(clean("date_posted")),
        job_url=url,
        raw={key: value for key, value in row.items() if isinstance(key, str)},
    )


def _scrape_with_jobspy(
    *,
    query: str,
    location: str,
    boards: Sequence[str],
    results_wanted: int,
    hours_old: int,
    proxies: Any = None,
) -> list[NormalizedJob]:
    from jobspy import scrape_jobs  # type: ignore[import-not-found]  # lazy, optional

    frame = scrape_jobs(
        site_name=list(boards),
        search_term=query,
        location=location or None,
        results_wanted=max(1, int(results_wanted)),
        hours_old=int(hours_old),
        proxies=proxies or None,
        verbose=0,
    )
    rows = frame.to_dict("records") if hasattr(frame, "to_dict") else []
    jobs: list[NormalizedJob] = []
    for row in rows:
        if not isinstance(row, Mapping):
            continue
        site = str(row.get("site") or "").strip().lower() or "linkedin"
        source = f"jobspy_{site}" if site in BOARDS else "jobspy_linkedin"
        job = _jobspy_row(source, row)
        if job is not None:
            jobs.append(job)
    return jobs


def _curl_get(url: str) -> str:
    try:
        from curl_cffi import requests as curl_requests  # type: ignore[import-not-found]  # lazy

        response = curl_requests.get(url, impersonate="chrome", timeout=20)
    except ImportError:  # pragma: no cover - curl_cffi is a declared dependency
        import httpx

        response = httpx.get(url, timeout=20, follow_redirects=True)
    status = getattr(response, "status_code", 0)
    if status in (403, 429):
        raise BlockedBoard(status)
    if status and status >= 400:
        raise RuntimeError(f"linkedin responded {status}")
    return getattr(response, "text", "")


def parse_linkedin_cards(html: str) -> list[NormalizedJob]:
    from bs4 import BeautifulSoup  # lazy

    soup = BeautifulSoup(html or "", "lxml")
    jobs: list[NormalizedJob] = []
    for card in soup.select("li"):
        title_el = card.select_one("h3.base-search-card__title")
        link_el = card.select_one("a.base-card__full-link")
        if title_el is None or link_el is None:
            continue
        company_el = card.select_one("h4.base-search-card__subtitle")
        location_el = card.select_one("span.job-search-card__location")
        time_el = card.select_one("time")
        title = title_el.get_text(" ", strip=True)
        url = (link_el.get("href") or "").strip()
        if not title or not url:
            continue
        location = location_el.get_text(" ", strip=True) if location_el else ""
        job = NormalizedJob(
            source="jobspy_linkedin",
            source_job_id=(card.get("data-entity-urn") or "").split(":")[-1] or None,
            title=title[:300],
            company=(company_el.get_text(" ", strip=True) if company_el else "Unspecified employer")[:200],
            location_text=location or None,
            country=("GB" if re.search(r"\b(united kingdom|uk|london)\b", location, re.I) else None),
            work_mode=normalize_work_mode(None, location=location, title=title),
            employment_type="unknown",
            posted_at=_date((time_el.get("datetime") if time_el else None)),
            job_url=url,
            raw={"board": "linkedin_guest"},
        )
        jobs.append(job)
    return jobs


def linkedin_guest_search(
    query: str,
    location: str = "",
    *,
    work_mode: str | None = None,
    employment_type: str | None = None,
    limit: int = 25,
    pages: int = 1,
    fetch_text: Callable[[str], str] | None = None,
) -> list[NormalizedJob]:
    fetch = fetch_text or _curl_get
    jobs: list[NormalizedJob] = []
    for page in range(max(1, min(int(pages), 3))):
        params = [f"keywords={quote(query or '')}", f"start={page * 25}"]
        if location:
            params.append(f"location={quote(location)}")
        if work_mode and work_mode.lower() in _LINKEDIN_WORK_MODE:
            params.append(f"f_WT={_LINKEDIN_WORK_MODE[work_mode.lower()]}")
        if employment_type and employment_type.lower() in _LINKEDIN_JOB_TYPE:
            params.append(f"f_JT={_LINKEDIN_JOB_TYPE[employment_type.lower()]}")
        url = "https://www.linkedin.com/jobs-guest/jobs/api/seeMoreJobPostings/search?" + "&".join(params)
        html = fetch(url)
        found = parse_linkedin_cards(html)
        jobs.extend(found)
        if len(jobs) >= limit or not found:
            break
    return jobs[:limit]


def search_boards(
    query: str,
    location: str = "",
    *,
    work_mode: str | None = None,
    employment_type: str | None = None,
    boards: Sequence[str] = BOARDS,
    results_wanted: int = 25,
    hours_old: int = 72,
    proxies: Any = None,
    cache: Any | None = None,
    breaker: BoardCircuitBreaker | None = None,
    jitter: tuple[float, float] = (2.0, 5.0),
    sleeper: Callable[[float], None] = time.sleep,
    jobspy_runner: Callable[..., list[NormalizedJob]] | None = None,
    linkedin_fetch: Callable[[str], str] | None = None,
    registry: Any = None,
) -> list[NormalizedJob]:
    """Search major boards, honouring cache, rate limits and the breaker."""
    if registry is None:
        try:
            registry = get_connector_registry()
        except Exception:  # noqa: BLE001
            registry = None
    breaker = breaker or BREAKER
    cache = cache if cache is not None else get_search_cache()
    active = [board for board in boards if not breaker.is_open(board)]
    if registry is not None and hasattr(registry, "get"):
        active = [
            board
            for board in active
            if not (registry.get(board) is not None and getattr(registry.get(board), "enabled", True) is False)
        ]
    if not active:
        return []

    cache_key = stable_key("boards", query, location, work_mode, employment_type, ",".join(active), results_wanted)
    cached = cache.get(cache_key)
    if isinstance(cached, list):
        return [NormalizedJob(**item) for item in cached]

    jobs: list[NormalizedJob] = []

    # 1) JobSpy batch (covers every board it supports in one call).
    jobspy_boards = [board for board in active if board != "linkedin"]
    if jobspy_boards:
        runner = jobspy_runner or _scrape_with_jobspy
        try:
            jobs.extend(
                runner(
                    query=query,
                    location=location,
                    boards=jobspy_boards,
                    results_wanted=results_wanted,
                    hours_old=hours_old,
                    proxies=proxies,
                )
            )
            for board in jobspy_boards:
                breaker.record_success(board)
            if registry is not None and hasattr(registry, "record_success"):
                for board in jobspy_boards:
                    try:
                        registry.record_success(board)
                    except Exception:  # noqa: BLE001
                        pass
        except BlockedBoard as exc:  # pragma: no cover - jobspy reports its own errors
            for board in jobspy_boards:
                breaker.record_failure(board, blocked=exc.status_code in (403, 429))
            if registry is not None and hasattr(registry, "record_failure"):
                for board in jobspy_boards:
                    try:
                        registry.record_failure(board)
                    except Exception:  # noqa: BLE001
                        pass
        except Exception as exc:  # noqa: BLE001 - missing jobspy, transport error, bad payload
            for board in jobspy_boards:
                breaker.record_failure(board)
            if registry is not None and hasattr(registry, "record_failure"):
                for board in jobspy_boards:
                    try:
                        registry.record_failure(board)
                    except Exception:  # noqa: BLE001
                        pass
            logger.debug("jobspy_failed error=%s", type(exc).__name__)

    # 2) LinkedIn's public guest endpoint, with jitter and a breaker.
    if "linkedin" in active:
        low, high = jitter
        if high > 0:
            sleeper(random.uniform(max(0.0, low), max(0.0, high)))
        try:
            jobs.extend(
                linkedin_guest_search(
                    query,
                    location,
                    work_mode=work_mode,
                    employment_type=employment_type,
                    limit=results_wanted,
                    fetch_text=linkedin_fetch,
                )
            )
            breaker.record_success("linkedin")
            if registry is not None and hasattr(registry, "record_success"):
                try:
                    registry.record_success("linkedin")
                except Exception:  # noqa: BLE001
                    pass
        except BlockedBoard as exc:
            breaker.record_failure("linkedin", blocked=True)
            if registry is not None and hasattr(registry, "record_failure"):
                try:
                    registry.record_failure("linkedin")
                except Exception:  # noqa: BLE001
                    pass
            logger.warning("board_blocked board=linkedin status=%s", exc.status_code)
        except Exception as exc:  # noqa: BLE001 - never let one board crash search
            breaker.record_failure("linkedin")
            if registry is not None and hasattr(registry, "record_failure"):
                try:
                    registry.record_failure("linkedin")
                except Exception:  # noqa: BLE001
                    pass
            logger.debug("board_failed board=linkedin error=%s", type(exc).__name__)

    if jobs:
        cache.set(cache_key, [job.model_dump(mode="json") for job in jobs], ttl=DEFAULT_SEARCH_TTL)
    return jobs


def board_sources(jobs: Iterable[NormalizedJob]) -> list[str]:
    return sorted({job.source for job in jobs if job.source.startswith("jobspy_")})
