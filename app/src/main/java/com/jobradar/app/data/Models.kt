package com.jobradar.app.data

import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.RemoteScope
import com.jobradar.core.contracts.SponsorLicence
import com.jobradar.core.contracts.SponsorshipState
import com.jobradar.core.match.FitResult
import com.jobradar.core.match.FitTier
import com.jobradar.core.match.MatchDna
import com.jobradar.core.match.MatchResult
import com.jobradar.core.match.MatchScore
import com.jobradar.core.match.MatchStatus
import com.jobradar.core.match.MatchTier
import com.jobradar.core.trust.TrustAssessment
import com.jobradar.core.trust.TrustDraft

data class Persona(
    val id: String,
    val name: String,
    val targetTitles: List<String>,
    val seniority: String,
    val location: String,
    val workMode: String,
    val employmentTypes: Set<String>,
    val salaryFloor: Int?,
    val demandSkills: List<String>,
    val exclusions: List<String> = emptyList(),
    /** ISO 4217 code for [salaryFloor]; null means the currency is unstated. */
    val salaryCurrency: String? = null,
    /** Default ISO country codes for the location filter, most preferred first. */
    val preferredCountries: List<String> = emptyList(),
    /** Canonical selected country ISO codes (single source of truth). */
    val selectedCountries: List<String> = emptyList(),
    /** Canonical selected major cities belonging to [selectedCountries]. */
    val selectedCities: List<String> = emptyList(),
    /** Include global remote roles in addition to the selected countries. */
    val includeGlobalRemote: Boolean = false,
)

data class Listing(
    val id: String,
    /** Monotonic listing revision captured in Apply snapshots and drafts. */
    val version: Long = 1L,
    val title: String,
    val employer: String,
    val location: String,
    val remote: Boolean,
    /** Parsed work mode: `remote`, `hybrid`, `onsite` or `unknown`. */
    val workMode: String = if (remote) "remote" else "unknown",
    val employmentType: String,
    val salaryMin: Int?,
    val salaryMax: Int?,
    val description: String,
    val skills: List<String>,
    val postedHoursAgo: Double,
    val sourceTier: Int,
    val sourceLabel: String,
    val sourceName: String = sourceLabel,
    val parseStatus: String = "parsed",
    val parseConfidence: Double = 0.0,
    val parserEnginesRun: List<String> = emptyList(),
    val minYearsExp: Int? = null,
    val visaSponsorship: String = "unknown",
    val requiredSkills: List<String> = emptyList(),
    val preferredSkills: List<String> = emptyList(),
    val domainTags: List<String> = emptyList(),
    val freshnessDays: Int = 0,
    val isTruncated: Boolean = false,
    val applyUrl: String,
    val trust: TrustDraft,
    val requiresLicense: Boolean = false,
    val requiresClearance: Boolean = false,
    val languageRequirement: String? = null,
    /** ISO-8601 instant as published by the source, when it exists. */
    val postedAt: String? = null,
    /** ISO-8601 close date from Schema.org ``validThrough``. */
    val closingAt: String? = null,
    /** ISO 4217 code for the salary band; null when the source stated none. */
    val salaryCurrency: String? = null,
    /**
     * Canonical sponsorship state decided by the backend from the posting text
     * and evidence. Silence stays [SponsorshipState.UNKNOWN]; there is no
     * default `true` anywhere.
     */
    val sponsorship: SponsorshipState = SponsorshipState.UNKNOWN,
    /** Employer-level register hit, separate from this vacancy's statement. */
    val sponsorLicence: SponsorLicence = SponsorLicence.UNKNOWN,
    /** Canonical remote reach and the ISO country codes it covers. */
    val remoteScope: RemoteScope = RemoteScope.UNCLEAR,
    val remoteCountries: List<String> = emptyList(),
    /** Canonical eligibility state with the reasons shown to the user. */
    val eligibility: EligibilityState = EligibilityState.UNCLEAR,
    val eligibilityEvidence: List<String> = emptyList(),
    /** Machine-readable reasons behind the state, for example sponsorship. */
    val eligibilityBlockers: List<String> = emptyList(),
    /** ISO-8601 instant when this client first stored the job. */
    val firstSeenAt: String? = null,
    /** ISO-8601 instant of the last successful re-check; null means never checked. */
    val lastVerifiedAt: String? = null,
    /** Region label for REGION remote scope, for example `EMEA`. */
    val remoteRegion: String? = null,
)

/** One structured employment entry (spec 1.1 step 6: employer, title, dated interval). */
data class ExperienceEntry(
    val employer: String = "",
    val title: String = "",
    /** `YYYY-MM`; blank entries are ignored by the chronology maths. */
    val startYm: String = "",
    /** `YYYY-MM`; blank means "current role". */
    val endYm: String = "",
    val bullets: List<String> = emptyList(),
) {
    /** Human-readable range recovered by the parser ("Jan 2020 - Present"). */
    val dateRange: String
        get() = listOf(startYm.trim(), endYm.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" - ")
}

data class EducationEntry(
    val institution: String = "",
    val credential: String = "",
    val startYm: String = "",
    val endYm: String = "",
) {
    val dateRange: String
        get() = listOf(startYm.trim(), endYm.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" - ")
}

data class Profile(
    val fullName: String,
    val contactEmail: String,
    val bullets: List<String>,
    val persona: Persona,
    val skills: List<String>,
    val languages: List<String>,
    val needsSponsorship: Boolean,
    val holdsLicense: Boolean,
    val holdsClearance: Boolean,
    val experiences: List<ExperienceEntry> = emptyList(),
    val education: List<EducationEntry> = emptyList(),
    val certifications: List<String> = emptyList(),
    val projects: List<String> = emptyList(),
    // Optional structured identity fields, kept with defaults so all existing
    // positional callers and the persisted codec stay source-compatible.
    val phone: String = "",
    val linkedinUrl: String = "",
    val location: String = "",
    val summary: String = "",
    /** Skills confirmed by the user or backed by source evidence. Match scoring uses these. */
    val verifiedSkills: List<String> = emptyList(),
    /** Related or inferred skills kept for advice only; never treated as confirmed. */
    val inferredSkills: List<String> = emptyList(),
    /** Skills that could not be verified from the CV. */
    val uncertainSkills: List<String> = emptyList(),
    /** Reconciled career domain id, for example ENVIRONMENTAL_HSE. */
    val careerDomain: String = "",
    /** Field-level evidence from the reconciled CV profile. */
    val fieldEvidence: List<FieldProvenance> = emptyList(),
    /** NER model version used for this profile. */
    val nerModelVersion: String = "",
    /** Reconciliation engine version used for this profile. */
    val reconciliationVersion: String = "",
    /** User confirmation or rejection decisions for reviewed fields. */
    val userDecisions: List<String> = emptyList(),
    /** OCR quality score, when OCR was used. */
    val ocrQuality: Float? = null,
    /** Parser version that produced the confirmed profile. */
    val parserVersion: String = "",
    /** Stages that did not complete when the profile was confirmed. */
    val degradedStages: List<String> = emptyList(),
)

/** Whether a field was printed in the CV or derived by the parser. */
enum class FieldOrigin { EXPLICIT, INFERRED }

/** Reconciliation decision for one field. */
enum class ReconciliationStatus {
    AGREED,
    FAST_ONLY,
    NER_ONLY,
    EVIDENCE_RESOLVED,
    UNRESOLVED,
    INSUFFICIENT_EVIDENCE,
}

/** Explicit state of one reconciled field. */
enum class FieldValidationStatus {
    VERIFIED,
    HIGH_CONFIDENCE,
    NEEDS_REVIEW,
    CONFLICT,
    NOT_FOUND,
}

/**
 * Where one extracted field came from. The review screen shows this so a user
 * can judge a value instead of trusting it blindly.
 */
data class FieldProvenance(
    val field: String,
    /** PDF/DOCX page the source line is on; null when no source line was found. */
    val page: Int? = null,
    val section: String = "",
    val pass: String = "",
    val origin: FieldOrigin = FieldOrigin.EXPLICIT,
    /** Normalised value kept by the reconciled profile. */
    val value: String = "",
    /** 0..1 field confidence from reconciliation. */
    val confidence: Float? = null,
    val validationStatus: FieldValidationStatus = FieldValidationStatus.HIGH_CONFIDENCE,
    /** Parser names that proposed this field, for example fast and ner. */
    val parsers: List<String> = emptyList(),
    /** Short source excerpt that supports the value. Empty when unsupported. */
    val evidence: String = "",
    /** Values that disagreed and were not combined. */
    val conflictingValues: List<String> = emptyList(),
    /** Plain-language reason for a review, conflict or missing state. */
    val issue: String = "",
    /** Reconciliation decision for this field. */
    val reconciliationStatus: ReconciliationStatus = ReconciliationStatus.UNRESOLVED,
)

/**
 * Structured CV data shared by the local text parser and the backend import
 * client. Nothing here is a raw pasted header/contact line: every field is a
 * typed, user-confirmable value.
 */
data class StructuredCvProfile(
    val fullName: String = "",
    val contactEmail: String = "",
    val phone: String = "",
    val location: String = "",
    val linkedinUrl: String = "",
    val summary: String = "",
    val experiences: List<ExperienceEntry> = emptyList(),
    val education: List<EducationEntry> = emptyList(),
    val certifications: List<String> = emptyList(),
    val projects: List<String> = emptyList(),
    val skills: List<String> = emptyList(),
    val bullets: List<String> = emptyList(),
    val diagnostics: List<String> = emptyList(),
    /** Optional profile links recovered by the deterministic parser. */
    val githubUrl: String = "",
    /** Kept apart from certifications so the review screen never mixes them. */
    val achievements: List<String> = emptyList(),
    /** Target role / tagline printed under the name in the header. */
    val headline: String = "",
    /** Per-field evidence: page, section, parser pass, explicit or inferred. */
    val provenance: List<FieldProvenance> = emptyList(),
    val verifiedSkills: List<String> = emptyList(),
    val inferredSkills: List<String> = emptyList(),
    val uncertainSkills: List<String> = emptyList(),
    /** Reconciled career domain id, for example ENVIRONMENTAL_HSE. */
    val careerDomain: String = "",
    val nerModelVersion: String = "",
    val reconciliationVersion: String = "",
    val ocrQuality: Float? = null,
    /** Pages whose text came from OCR. Empty when the file had selectable text. */
    val ocrPages: List<Int> = emptyList(),
    /** OCR lines below the 0.70 confidence threshold. */
    val ocrLowConfidenceLines: Int = 0,
    val languages: List<String> = emptyList(),
    val memberships: List<String> = emptyList(),
    val publications: List<String> = emptyList(),
    val teaching: List<String> = emptyList(),
    val research: List<String> = emptyList(),
    val funding: List<String> = emptyList(),
    /** Stages that were unavailable or failed, for example "ner". */
    val degradedStages: List<String> = emptyList(),
    /** Measured wall-clock time for each completed stage, in milliseconds. */
    val stageTimingsMs: Map<String, Long> = emptyMap(),
    val parserVersion: String = "",
)

/** The review-screen self-check counts, persisted so restarts keep the fix queue. */
data class ReviewDraft(
    val bullets: List<String> = emptyList(),
    val contactEmail: String = "",
    /** Structured review fields; all are provenance=user-confirmed once shown. */
    val fullName: String = "",
    val phone: String = "",
    val location: String = "",
    val linkedinUrl: String = "",
    val summary: String = "",
    /** Normalised skill labels (trimmed, lowercased), comma separated for editing. */
    val skills: String = "",
    val languages: String = "English",
    /** Skills the user adds explicitly because text extraction cannot infer them. */
    val extraSkills: String = "",
    val needsSponsorship: Boolean = false,
    val holdsLicense: Boolean = false,
    val holdsClearance: Boolean = false,
    val scannedPdf: Boolean = false,
    val scrambledColumns: Boolean = false,
    val nonStandardHeaders: Int = 0,
    val missingContact: Boolean = false,
    val inconsistentDates: Int = 0,
    val brokenLinks: Int = 0,
    val duplicates: Int = 0,
    val spellingErrors: Int = 0,
    val experiences: List<ExperienceEntry> = emptyList(),
    val education: List<EducationEntry> = emptyList(),
    val certifications: String = "",
    val projects: String = "",
)

data class RankedListing(
    val listing: Listing,
    val score: MatchScore,
    val trust: TrustAssessment,
    val dna: MatchDna,
    val whyMatch: String,
    val skillHits: List<String>,
    /** Near-identical listings collapsed by the MinHash dedupe before ranking. */
    val nearDuplicates: Int = 0,
    /**
     * One deterministic fit score with its tier and reasons (Phase 3).
     * This value is both what the user sees and the feed order key.
     */
    val fit: FitResult = FitResult(score = 0.0, tier = FitTier.POSSIBLE_FIT, scored = false),
    /** Single source of truth for the score, tier, matched and missing skills. */
    val matchResult: MatchResult = MatchResult(
        status = MatchStatus.UNPARSED,
        overallScore = null,
        tier = MatchTier.SCORE_UNAVAILABLE,
        skillsScore = null,
        experienceScore = null,
        domainScore = null,
    ),
) {
    /** Legacy ordering percent for the legacy feed; matched tabs use matchResult. */
    val percent: Int get() = fit.percent
}

enum class FeedFilter(val label: String) {
    ALL("All"),
    FULL_TIME("Full-Time"),
    FRACTIONAL("Fractional"),
    HIGH_MATCH("Strong fit"),
}

/** Whether the Jobs feed browses profile-matched postings or the whole catalog. */
enum class JobBrowseMode(val label: String) {
    FOR_YOU("For You"),
    ALL_JOBS("All Jobs"),
}

/** Display label for the seniority implied by a job title (or "Unspecified"). */
fun seniorityLabel(title: String): String {
    val lower = title.lowercase()
    val options = listOf(
        "intern" to "Intern",
        "graduate" to "Graduate",
        "junior" to "Junior",
        "mid" to "Mid",
        "intermediate" to "Mid",
        "senior" to "Senior",
        "staff" to "Staff",
        "lead" to "Lead",
        "principal" to "Principal",
        "head" to "Head",
        "director" to "Director",
        "chief" to "Chief",
        "vp" to "VP",
    )
    val ranks = mapOf(
        "intern" to 0, "graduate" to 1, "junior" to 1, "mid" to 2, "intermediate" to 2,
        "senior" to 3, "staff" to 4, "lead" to 4, "principal" to 5, "head" to 6,
        "director" to 6, "chief" to 7, "vp" to 7,
    )
    val best = options.filter { (word, _) ->
        Regex("""\b${Regex.escape(word)}\b""").containsMatchIn(lower)
    }.maxByOrNull { (word, _) -> ranks[word] ?: 0 }
    return best?.second ?: "Unspecified"
}

// Compatibility aliases for callers/tests that use shorter names.
typealias JobMode = JobBrowseMode
typealias JobsMode = JobBrowseMode
typealias JobViewMode = JobBrowseMode

/** Result of the pre-apply link revalidation (spec 1.5 / 1.6). */
data class UrlCheck(val ok: Boolean, val detail: String)

enum class IssueStatus { PENDING, ACCEPTED, SKIPPED }

/** Local UI state for one Fix Queue card: answer, proposal and status. */
data class FixCardState(
    val status: IssueStatus = IssueStatus.PENDING,
    val answer: String = "",
    val proposal: String? = null,
    val edited: String? = null,
    val questionOpen: Boolean = false,
)

/** Canonical location selection shared by onboarding, CV merge and Explore filters. */
data class LocationSelection(
    val selectedCountries: List<String> = emptyList(),
    val selectedCities: List<String> = emptyList(),
    val includeGlobalRemote: Boolean = false,
) {
    val countries: List<String> get() = selectedCountries
    val cities: List<String> get() = selectedCities
    val countryCodes: List<String> get() = selectedCountries
    val cityNames: List<String> get() = selectedCities
    val matchedCountries: List<String> get() = selectedCountries
    val matchedCities: List<String> get() = selectedCities
}

/** One autocomplete suggestion for the canonical location dropdown. */
data class LocationSuggestion(
    val type: String,
    val code: String,
    val name: String,
    val countryCode: String = code,
    val countryName: String = code,
)

/** Toggle a Work Mode chip. Empty result means "All". */
fun toggleWorkMode(current: Set<String>, mode: String): Set<String> {
    val trimmed = mode.trim()
    if (trimmed.equals("All", ignoreCase = true) || trimmed.equals("all", ignoreCase = true)) {
        return emptySet()
    }
    val normalized = when (trimmed.lowercase().replace(" ", "").replace("-", "")) {
        "remote" -> "remote"
        "hybrid" -> "hybrid"
        "onsite", "onsite" -> "onsite"
        else -> trimmed.lowercase()
    }
    val next = current.map { it.lowercase() }.toMutableSet()
    next.remove("all")
    if (normalized in next) next.remove(normalized) else next.add(normalized)
    if (next.contains("remote") && next.contains("hybrid") && next.contains("onsite")) return emptySet()
    if (next.isEmpty()) return emptySet()
    return next
}

fun toggleWorkModeFilter(current: Set<String>, mode: String): Set<String> = toggleWorkMode(current, mode)
fun applyWorkModeToggle(current: Set<String>, mode: String): Set<String> = toggleWorkMode(current, mode)
fun toggleWorkModes(current: Set<String>, mode: String): Set<String> = toggleWorkMode(current, mode)

object WorkModeToggle {
    fun toggle(current: Set<String>, mode: String): Set<String> = toggleWorkMode(current, mode)
}

/** Add a city and ensure its parent country is selected. */
fun addLocationCity(
    countries: List<String>,
    cities: List<String>,
    city: String,
    countryCode: String,
): Pair<List<String>, List<String>> {
    val nextCountries = countries.toMutableList()
    val nextCities = cities.toMutableList()
    val code = countryCode.trim().uppercase()
    if (code.isNotBlank() && code !in nextCountries) nextCountries += code
    val c = city.trim()
    if (c.isNotBlank() && c !in nextCities) nextCities += c
    return nextCountries.distinct() to nextCities.distinct()
}

fun addSelectedCity(countries: List<String>, cities: List<String>, city: String, countryCode: String) =
    addLocationCity(countries, cities, city, countryCode)

fun selectLocationCity(countries: List<String>, cities: List<String>, city: String, countryCode: String) =
    addLocationCity(countries, cities, city, countryCode)

/** Remove a country and any cities that belong to it. */
fun removeLocationCountry(
    countries: List<String>,
    cities: List<String>,
    countryCode: String,
    citiesInCountry: List<String> = emptyList(),
): Pair<List<String>, List<String>> {
    val code = countryCode.trim().uppercase()
    val nextCountries = countries.filterNot { it.equals(code, ignoreCase = true) }
    val toRemove = (if (citiesInCountry.isEmpty()) DiscoveryClient.MAJOR_CITIES[code].orEmpty() else citiesInCountry).map { it.trim() }.toSet()
    val nextCities = if (toRemove.isEmpty()) cities else cities.filterNot { it in toRemove }
    return nextCountries to nextCities
}

fun removeSelectedCountry(countries: List<String>, cities: List<String>, countryCode: String) =
    removeLocationCountry(countries, cities, countryCode)
