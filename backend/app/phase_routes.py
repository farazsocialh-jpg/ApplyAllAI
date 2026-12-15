"""Optional FastAPI routes exposing the Phase 1-6 backend intelligence.

FastAPI stays optional: these routes are only registered when ``create_app``
runs.  All heavy imports are deferred so importing this module never requires
FastAPI or the optional service dependencies.
"""
from __future__ import annotations

from typing import Any

try:  # pragma: no cover - fastapi optional
    from fastapi import Request as _Request
except Exception:  # pragma: no cover
    _Request = None  # type: ignore[assignment]


def register(app: Any) -> None:
    """Register phase routes on ``app``."""
    try:
        from fastapi import Depends, HTTPException, Request
    except ImportError:  # pragma: no cover
        return

    import json as _json

    # Late imports of the host module helpers to avoid circular imports.
    from . import main as _main

    _require_auth = _main._require_auth
    _optional_auth = _main._optional_auth
    _enforce_rate_limit = _main._enforce_rate_limit

    @app.post("/api/v1/match/score")
    async def phase_match_score(request: _Request, caller: str = Depends(_require_auth)) -> dict[str, Any]:
        _enforce_rate_limit(caller)
        try:
            payload = await request.json()
        except Exception:
            payload = {}
        if not isinstance(payload, dict):
            payload = {}
        from .services import job_matching as _jm
        profile_skills = payload.get("profile_skills")
        if profile_skills is None:
            raise HTTPException(status_code=400, detail="profile_skills is required")
        result = _jm.match_skills(
            profile_skills=profile_skills,
            job_required=payload.get("job_required") or [],
            job_preferred=payload.get("job_preferred") or [],
            experience_compatible=bool(payload.get("experience_compatible", True)),
            seniority_compatible=bool(payload.get("seniority_compatible", True)),
            location_compatible=bool(payload.get("location_compatible", True)),
            authorization_compatible=bool(payload.get("authorization_compatible", True)),
        )
        return result.to_dict()

    @app.post("/api/v1/jobs/sponsorship")
    async def phase_sponsorship(request: _Request, caller: str | None = Depends(_optional_auth)) -> dict[str, Any]:
        try:
            payload = await request.json()
        except Exception:
            payload = {}
        if not isinstance(payload, dict):
            payload = {}
        from .services import sponsorship as _sp
        state, evidence, requires_auth = _sp.classify_sponsorship(
            title=payload.get("title"),
            description=payload.get("description"),
            source_url=payload.get("source_url"),
            observed_at=payload.get("observed_at"),
        )
        return {
            "sponsorship": state,
            "sponsorship_evidence": evidence,
            "requires_existing_authorisation": requires_auth,
        }

    @app.post("/api/v1/jobs/remote")
    async def phase_remote(request: _Request, caller: str | None = Depends(_optional_auth)) -> dict[str, Any]:
        try:
            payload = await request.json()
        except Exception:
            payload = {}
        if not isinstance(payload, dict):
            payload = {}
        from .services import remote_eligibility as _re
        el = _re.classify_remote(payload.get("text"), payload.get("work_mode_hint"))
        return {
            "arrangement": getattr(el, "arrangement", None),
            "allowed_countries": getattr(el, "allowed_countries", []),
            "restricted": getattr(el, "restricted", False),
            "time_zone_restrictions": getattr(el, "time_zone_restrictions", []),
            "residency_required": getattr(el, "residency_required", False),
            "relocation_required": getattr(el, "relocation_required", False),
            "worldwide": getattr(el, "worldwide", False),
            "evidence": getattr(el, "evidence", []),
        }

    @app.post("/api/v1/career/skills-gap")
    async def phase_skills_gap(request: _Request, caller: str | None = Depends(_optional_auth)) -> dict[str, Any]:
        try:
            payload = await request.json()
        except Exception:
            payload = {}
        if not isinstance(payload, dict):
            payload = {}
        from .services import career as _career
        return {"result": _career.skills_gap(payload.get("profile_skills") or [], payload.get("target_skills") or [])}

    @app.post("/api/v1/career/transferable")
    async def phase_transferable(request: _Request, caller: str | None = Depends(_optional_auth)) -> dict[str, Any]:
        try:
            payload = await request.json()
        except Exception:
            payload = {}
        if not isinstance(payload, dict):
            payload = {}
        from .services import career as _career
        return {"result": _career.transferable_skills(payload.get("profile_skills") or [], payload.get("target_skills") or [], payload.get("aliases"))}

    @app.post("/api/v1/career/family")
    async def phase_family(request: _Request, caller: str | None = Depends(_optional_auth)) -> dict[str, Any]:
        try:
            payload = await request.json()
        except Exception:
            payload = {}
        if not isinstance(payload, dict):
            payload = {}
        from .services import career as _career
        return {"result": _career.career_family_explore(payload.get("profile_skills") or [], payload.get("families") or {})}

    @app.post("/api/v1/cover-letter/generate")
    async def phase_cover_letter(request: _Request, caller: str | None = Depends(_optional_auth)) -> dict[str, Any]:
        try:
            payload = await request.json()
        except Exception:
            payload = {}
        if not isinstance(payload, dict):
            payload = {}
        from .services import cover_letter as _cl
        letter = _cl.generate_cover_letter(
            candidate_name=str(payload.get("candidate_name") or "Candidate"),
            job_title=str(payload.get("job_title") or ""),
            company=str(payload.get("company") or ""),
            verified_skills=payload.get("verified_skills") or [],
            verified_experience=payload.get("verified_experience") or [],
            tone=str(payload.get("tone") or "professional"),
        )
        return {"cover_letter": letter}

    @app.get("/api/v1/sources/registry")
    async def phase_sources(caller: str | None = Depends(_optional_auth)) -> dict[str, Any]:
        from .services import source_registry as _sr
        states = getattr(_sr, "SOURCE_STATES", None)
        return {"states": sorted(states) if states else []}
