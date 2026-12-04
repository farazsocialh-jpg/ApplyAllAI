package com.jobradar.app.data

import com.jobradar.core.match.MatchDna
import com.jobradar.core.match.MatchScore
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
)

data class Listing(
    val id: String,
    /** Monotonic listing revision captured in Apply snapshots and drafts. */
    val version: Long = 1L,
    val title: String,
    val employer: String,
    val location: String,
    val remote: Boolean,
    val employmentType: String,
    val salaryMin: Int?,
    val salaryMax: Int?,
    val description: String,
    val skills: List<String>,
    val postedHoursAgo: Double,
    val sourceTier: Int,
    val sourceLabel: String,
    val applyUrl: String,
    val trust: TrustDraft,
    val visaSponsorship: Boolean = true,
    val requiresLicense: Boolean = false,
    val requiresClearance: Boolean = false,
    val languageRequirement: String? = null,
)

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
)

/** The review-screen self-check counts, persisted so restarts keep the fix queue. */
data class ReviewDraft(
    val bullets: List<String> = emptyList(),
    val contactEmail: String = "",
    val languages: String = "English",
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
) {
    val percent: Int get() = score.percent
}

enum class FeedFilter(val label: String) {
    ALL("All"),
    FULL_TIME("Full-Time"),
    FRACTIONAL("Fractional"),
    HIGH_MATCH("85%+"),
}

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
