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
)

data class Listing(
    val id: String,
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

data class RankedListing(
    val listing: Listing,
    val score: MatchScore,
    val trust: TrustAssessment,
    val dna: MatchDna,
    val whyMatch: String,
    val skillHits: List<String>,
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
