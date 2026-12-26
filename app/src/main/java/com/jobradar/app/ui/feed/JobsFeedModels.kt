package com.jobradar.app.ui.feed

import com.jobradar.app.data.Listing
import com.jobradar.app.data.RankedListing
import com.jobradar.app.data.seniorityLabel
import com.jobradar.core.match.MatchTier
import com.jobradar.core.match.SkillLink
import java.time.Instant
import java.time.OffsetDateTime

enum class JobsTab(val label: String) {
    MATCHED("Matched"),
    EXPLORE("Explore"),
}

enum class JobsSort(val label: String) {
    BEST_MATCH("Best match"),
    NEWEST("Newest"),
    SALARY("Salary"),
}

data class QuickChipSpec(
    val label: String,
    val selected: Boolean,
    val onClick: () -> Unit,
)

/** Independent filter state for the Matched and Explore tabs. */
data class JobFilterState(
    val query: String = "",
    val minMatch: Int = 0,
    val unreviewedOnly: Boolean = false,
    val remoteOnly: Boolean = false,
    val past24h: Boolean = false,
    val withSalaryOnly: Boolean = false,
    val fullTimeOnly: Boolean = false,
    val directApplyOnly: Boolean = false,
    val postedWithinDays: Int = 0,
    val workModes: Set<String> = emptySet(),
    val employmentTypes: Set<String> = emptySet(),
    val seniorities: Set<String> = emptySet(),
    val minSalary: Int = 0,
    val maxSalary: Int = 300_000,
    val hideWithoutSalary: Boolean = false,
    val location: String = "",
    val selectedCountries: List<String> = emptyList(),
    val selectedCities: List<String> = emptyList(),
    val includeGlobalRemote: Boolean = false,
    val excludeAgencies: Boolean = false,
) {
    val activeFilterCount: Int
        get() = listOf(
            minMatch > 0,
            unreviewedOnly,
            remoteOnly,
            past24h,
            withSalaryOnly,
            fullTimeOnly,
            directApplyOnly,
            postedWithinDays > 0,
            workModes.isNotEmpty(),
            employmentTypes.isNotEmpty(),
            seniorities.isNotEmpty(),
            minSalary > 0 || maxSalary < 300_000,
            hideWithoutSalary,
            location.isNotBlank(),
            selectedCountries.isNotEmpty(),
            selectedCities.isNotEmpty(),
            includeGlobalRemote,
            excludeAgencies,
        ).count { it }

    fun reset(): JobFilterState = JobFilterState(query = query)
}

private const val MATCHED_MIN_SCORE = 40

/** A scored job below the Matched quality floor. Never a primary match. */
fun RankedListing.isWeakMatch(): Boolean {
    if (matchResult.isUnparsed) return false
    if (matchResult.tier == MatchTier.LOW_FIT) return true
    val score = matchResult.overallScore
    return score != null && score < MATCHED_MIN_SCORE
}

/** What the empty hub can offer the user. */
enum class EmptyAction { CLEAR_FILTERS, CLEAR_LOCATION, OPEN_EXPLORE, RETRY }

/** Title, hint and action for an empty Matched or Explore list. */
data class JobsEmptyCopy(
    val title: String,
    val message: String?,
    val action: EmptyAction?,
    val actionLabel: String?,
)

/**
 * Pick the empty-state copy from the real cause: profile missing, filters too
 * strict, no jobs in this location, or nothing to show. Loading is handled by
 * the skeleton before this is called.
 */
fun jobsEmptyCopy(
    tab: JobsTab,
    hasProfile: Boolean,
    hasError: Boolean,
    activeFilterCount: Int,
    locationFiltered: Boolean,
): JobsEmptyCopy {
    val title = if (tab == JobsTab.MATCHED && hasProfile) "No strong matches yet" else "Nothing on the radar"
    if (hasError) {
        return JobsEmptyCopy(title = title, message = null, action = EmptyAction.RETRY, actionLabel = "Retry")
    }
    if (!hasProfile) {
        return JobsEmptyCopy(
            title = title,
            message = "Confirm your Master Profile first.",
            action = null,
            actionLabel = null,
        )
    }
    if (activeFilterCount > 0) {
        return JobsEmptyCopy(
            title = title,
            message = "No jobs match these filters.",
            action = EmptyAction.CLEAR_FILTERS,
            actionLabel = "Clear filters",
        )
    }
    if (tab == JobsTab.EXPLORE && locationFiltered) {
        return JobsEmptyCopy(
            title = title,
            message = "No jobs in this location.",
            action = EmptyAction.CLEAR_LOCATION,
            actionLabel = "Clear location",
        )
    }
    if (tab == JobsTab.MATCHED) {
        return JobsEmptyCopy(
            title = title,
            message = "No strong matches yet — try Explore.",
            action = EmptyAction.OPEN_EXPLORE,
            actionLabel = "Open Explore",
        )
    }
    return JobsEmptyCopy(
        title = title,
        message = "No listings match this filter.",
        action = null,
        actionLabel = null,
    )
}

private val AGENCY_WORDS = listOf(
    "staffing", "recruiting", "recruitment", "talent", "agency", "consultancy", "manpower",
)

fun Listing.isAgencyPosting(): Boolean {
    val text = "$employer $title $sourceLabel".lowercase()
    return AGENCY_WORDS.any { text.contains(it) }
}

/** Direct apply means the posting links to the employer page, not a major aggregator. */
fun Listing.isDirectApply(): Boolean {
    val url = applyUrl.lowercase()
    if (url.isBlank()) return false
    val aggregators = listOf("linkedin.com", "indeed.com", "glassdoor.", "ziprecruiter.")
    return aggregators.none { url.contains(it) }
}

internal fun hasRoleTie(ranked: RankedListing, targetTitles: List<String>): Boolean {
    if (ranked.skillHits.isNotEmpty() || ranked.fit.matches.any { it.link != SkillLink.NONE }) {
        return true
    }
    val titleLower = ranked.listing.title.lowercase()
    val stopWords = setOf(
        "senior", "junior", "lead", "global", "manager", "associate", "remote", "usa", "pakistan",
    )
    val roleWords = targetTitles
        .flatMap { it.lowercase().split(Regex("""[^a-z0-9]+""")) }
        .filter { it.length >= 4 && it !in stopWords }
        .toSet()
    return roleWords.any { titleLower.contains(it) }
}

private fun parsePostedAt(value: String?): Instant? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { Instant.parse(text) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
}

private fun Listing.ageHours(): Double {
    val instant = parsePostedAt(postedAt)
    if (instant != null) {
        val hours = java.time.Duration.between(instant, Instant.now()).seconds / 3600.0
        return hours.coerceAtLeast(0.0)
    }
    return postedHoursAgo
}

/**
 * Filter the ranked feed locally for the selected hub tab. Matched keeps roles
 * tied to the profile and applies its own local query. Explore keeps the whole
 * loaded catalog; its query is searched and paged on the server.
 */
fun filterJobs(
    feed: List<RankedListing>,
    tab: JobsTab,
    filter: JobFilterState,
    targetTitles: List<String>,
    reviewedIds: Set<String>,
    strictEligibility: Boolean,
    sort: JobsSort,
): List<RankedListing> {
    val query = filter.query.trim().lowercase()
    val days = maxOf(filter.postedWithinDays, if (filter.past24h) 1 else 0)
    val filtered = feed.filter { ranked ->
        val listing = ranked.listing
        val workMode = listing.workMode.trim().lowercase()
        val hasSalary = listing.salaryMin != null || listing.salaryMax != null

        if (tab == JobsTab.MATCHED) {
            if (!hasRoleTie(ranked, targetTitles)) return@filter false
            // Keep low-confidence matches out of the primary Matched list.
            if (ranked.matchResult.tier == MatchTier.LOW_FIT) return@filter false
            val overall = ranked.matchResult.overallScore
            if (overall != null && overall < MATCHED_MIN_SCORE) return@filter false
            // An unparsed posting with no skill evidence is a title-only guess.
            if (ranked.matchResult.isUnparsed && ranked.skillHits.isEmpty()) return@filter false
        }

        if (tab == JobsTab.MATCHED && query.isNotEmpty()) {
            val haystack = buildString {
                append(listing.title).append(' ')
                append(listing.employer).append(' ')
                append(listing.location).append(' ')
                append(listing.skills.joinToString(" "))
            }.lowercase()
            if (!haystack.contains(query)) return@filter false
        }
        val matchScore = if (tab == JobsTab.MATCHED) ranked.matchResult.overallScore else ranked.percent
        if ((matchScore ?: 0) < filter.minMatch) return@filter false
        if (filter.unreviewedOnly && listing.id in reviewedIds) return@filter false
        if (filter.remoteOnly && !(listing.remote || workMode == "remote")) return@filter false
        if (days > 0 && listing.ageHours() > days * 24.0) return@filter false
        if ((filter.withSalaryOnly || filter.hideWithoutSalary) && !hasSalary) return@filter false
        if (filter.fullTimeOnly && !listing.employmentType.equals("Full-time", ignoreCase = true)) {
            return@filter false
        }
        if (filter.directApplyOnly && !listing.isDirectApply()) return@filter false
        if (filter.excludeAgencies && listing.isAgencyPosting()) return@filter false
        if (filter.workModes.isNotEmpty() && workMode !in filter.workModes) return@filter false
        if (
            filter.employmentTypes.isNotEmpty() &&
            filter.employmentTypes.none { it.equals(listing.employmentType, ignoreCase = true) }
        ) return@filter false
        if (
            filter.seniorities.isNotEmpty() &&
            seniorityLabel(listing.title) !in filter.seniorities
        ) return@filter false
        val hasCanonicalLocation =
            filter.selectedCountries.isNotEmpty() || filter.selectedCities.isNotEmpty() || filter.includeGlobalRemote
        if (hasCanonicalLocation) {
            val listingSelection = com.jobradar.app.data.DiscoveryClient.matchRawLocation(listing.location)
            val countryMatch = filter.selectedCountries.isEmpty() ||
                listingSelection.selectedCountries.any { it in filter.selectedCountries }
            val cityMatch = filter.selectedCities.isEmpty() ||
                listingSelection.selectedCities.any { it in filter.selectedCities }
            val remoteMatch = filter.includeGlobalRemote &&
                (listing.remote || listing.workMode.trim().equals("remote", ignoreCase = true))
            if (!((countryMatch && cityMatch) || remoteMatch)) return@filter false
        } else if (filter.location.isNotBlank()) {
            val needle = filter.location.trim().lowercase()
            val hay = "${listing.location} ${listing.employer}".lowercase()
            if (!hay.contains(needle)) return@filter false
        }
        if (hasSalary && (filter.minSalary > 0 || filter.maxSalary < 300_000)) {
            val low = listing.salaryMin ?: listing.salaryMax ?: 0
            val high = listing.salaryMax ?: listing.salaryMin ?: 0
            if (high < filter.minSalary || low > filter.maxSalary) return@filter false
        }
        if (tab == JobsTab.MATCHED && strictEligibility && listing.eligibility.name == "NOT_ELIGIBLE") return@filter false
        true
    }
    val sorted = when (sort) {
        JobsSort.BEST_MATCH -> if (tab == JobsTab.MATCHED) {
            filtered.sortedWith(
                compareByDescending<RankedListing> { it.matchResult.overallScore ?: -1 }
                    .thenBy { it.listing.freshnessDays.takeIf { days -> days > 0 } ?: Int.MAX_VALUE }
                    .thenByDescending { it.percent },
            )
        } else {
            filtered.sortedByDescending { it.percent }
        }
        JobsSort.NEWEST -> filtered.sortedBy { it.listing.ageHours() }
        JobsSort.SALARY -> filtered.sortedByDescending {
            it.listing.salaryMax ?: it.listing.salaryMin ?: 0
        }
    }
    if (tab != JobsTab.MATCHED) return sorted
    // Unparsed jobs never crowd the top of Matched; they stay at the bottom.
    val (scored, unparsed) = sorted.partition { !it.matchResult.isUnparsed }
    return scored + unparsed
}

fun formatSalary(value: Int): String = when {
    value >= 1000 -> "$${value / 1000}k"
    else -> "$$value"
}
