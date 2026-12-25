package com.jobradar.app.data

import com.jobradar.core.audit.ExperienceMath
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.SponsorshipState
import com.jobradar.core.discovery.DuplicateDetector
import com.jobradar.core.discovery.JobDocument
import com.jobradar.core.discovery.MinHash
import com.jobradar.core.match.CandidateFitProfile
import com.jobradar.core.match.FitRanking
import com.jobradar.core.match.FitScorer
import com.jobradar.core.match.FitTier
import com.jobradar.core.match.HardGates
import com.jobradar.core.match.MatchDna
import com.jobradar.core.match.MatchEngine
import com.jobradar.core.match.MatchScorer
import com.jobradar.core.match.MatchSignals
import com.jobradar.core.match.RequirementExtractor
import com.jobradar.core.trust.FeedVisibility
import com.jobradar.core.trust.TrustEngine

object RadarRanker {

    /** Report a real scoring tick every this many listings. */
    private const val SCORE_PROGRESS_BATCH = 50

    private const val PREF_EMPLOYMENT = 0.4
    private const val PREF_SALARY = 0.3
    private const val PREF_LOCATION = 0.3

    fun rank(
        listings: List<Listing>,
        persona: Persona,
        profile: Profile,
        search: String,
        filter: FeedFilter,
        showPlausible: Boolean,
        preferredCity: String = "",
        exploreMode: Boolean = false,
        strictEligibility: Boolean = false,
        applyDedupe: Boolean = true,
        applyFilters: Boolean = true,
        onProgress: ((processed: Int, total: Int) -> Unit)? = null,
        onScoringDone: (() -> Unit)? = null,
        onPartial: ((List<RankedListing>) -> Unit)? = null,
    ): List<RankedListing> {
        val query = search.trim().lowercase()

        val urlDeduped: MutableList<Listing> = if (applyDedupe) {
            // Always-on O(N) dedupe by normalized apply URL (host + path) and
            // (employer | title) fingerprint. Higher SOURCE_PRIORITY wins, then
            // fuller description, then fresher last_seen_at.
            val ordered = listings.sortedWith(
                compareBy<Listing> { it.sourceTier }
                    .thenByDescending { it.description.length }
                    .thenByDescending { it.lastVerifiedAt ?: "" },
            )
            val seenUrls = mutableSetOf<String>()
            val seenFingerprints = mutableSetOf<String>()
            val result = mutableListOf<Listing>()
            for (listing in ordered) {
                val urlKey = normalizeApplyUrl(listing.applyUrl)
                val fpKey = fingerprint(listing)
                if (urlKey in seenUrls || fpKey in seenFingerprints) continue
                seenUrls += urlKey
                seenFingerprints += fpKey
                result += listing
            }
            result
        } else {
            listings.toMutableList()
        }

        val duplicateOf: Map<String, String>
        val duplicateCounts: Map<String, Int>
        if (applyDedupe) {
            val clusters = if (urlDeduped.size <= 120) {
                DuplicateDetector.clusters(
                    urlDeduped.map { listing ->
                        JobDocument(
                            id = listing.id,
                            title = listing.title,
                            employer = listing.employer,
                            location = listing.location,
                            description = listing.description,
                        )
                    },
                )
            } else {
                emptyList()
            }
            duplicateOf = clusters
                .flatMap { cluster ->
                    cluster.memberIds
                        .filter { id -> id != cluster.canonicalId }
                        .map { id -> id to cluster.canonicalId }
                }
                .toMap()
            duplicateCounts = duplicateOf.values.groupingBy { it }.eachCount()
        } else {
            duplicateOf = emptyMap()
            duplicateCounts = emptyMap()
        }

        // Only skills backed by CV evidence are used for matching. Inferred
        // skills stay out of the score; they are advice only.
        val confirmedSkills = profile.verifiedSkills.ifEmpty { profile.skills }
        val profileTokens = MinHash.tokens(
            profile.bullets.joinToString(" ") + " " + confirmedSkills.joinToString(" ") + " " +
                profile.careerDomain + " " + persona.demandSkills.joinToString(" "),
        ).toSet()
        val targetTitleTokens = persona.targetTitles
            .flatMap { MinHash.tokens(it) }
            .toSet()

        val profileYears = yearsOfExperience(profile)
        val candidateSeniorityRank = RequirementExtractor.seniorityRank(persona.seniority)

        val totalListings = urlDeduped.size
        val partialScored = mutableListOf<RankedListing>()
        val sortComparator = if (exploreMode) {
            compareBy<RankedListing> { cityDistanceKm(preferredCity, it.listing.location) }
                .then(FitRanking.byScore<RankedListing> { it.fit })
                .thenBy { it.listing.id }
        } else {
            FitRanking.byScore<RankedListing> { it.fit }
                .thenBy { cityDistanceKm(preferredCity, it.listing.location) }
                .thenBy { it.listing.id }
        }
        val scored = urlDeduped.withIndex().mapNotNull { (index, listing) ->
            val processed = index + 1
            if (onProgress != null && (processed % SCORE_PROGRESS_BATCH == 0 || processed == totalListings)) {
                onProgress(processed, totalListings)
            }
            if (listing.id in duplicateOf) return@mapNotNull null
            if (applyFilters && strictEligibility && listing.eligibility == EligibilityState.UNCLEAR) return@mapNotNull null
            val excluded = persona.exclusions.any { ex ->
                ex.isNotBlank() && (
                    listing.employer.contains(ex, ignoreCase = true) ||
                        listing.title.contains(ex, ignoreCase = true) ||
                        listing.description.contains(ex, ignoreCase = true) ||
                        listing.skills.any { it.contains(ex, ignoreCase = true) }
                    )
            }
            if (applyFilters && excluded) return@mapNotNull null

            val trust = TrustEngine.evaluate(listing.trust)
            if (applyFilters) {
                when (trust.visibility) {
                    FeedVisibility.HIDDEN_PENDING_REVIEW,
                    FeedVisibility.TRACKER_ONLY -> return@mapNotNull null

                    // Spec 1.4: "Plausible requires user opt-in with caution label;
                    // Uncertain has restricted visibility" — both are hidden by default
                    // and only shown when the user explicitly opts in.
                    FeedVisibility.RESTRICTED,
                    FeedVisibility.OPT_IN_WITH_CAUTION,
                    -> if (!showPlausible) return@mapNotNull null

                    FeedVisibility.PROMINENT -> Unit
                }
            }

            if (applyFilters && query.isNotEmpty() &&
                !listing.title.lowercase().contains(query) &&
                !listing.employer.lowercase().contains(query) &&
                !listing.description.lowercase().contains(query) &&
                listing.skills.none { it.lowercase().contains(query) }
            ) {
                return@mapNotNull null
            }

            // Hard gates mark the listing; they never remove it from the ranked feed.
            // MatchScoring keeps the blended suitability score and exposes blockers +
            // blockedBadge so the card can render blocked roles separately.
            //
            // Eligibility comes from the publisher's stated facts in the dataset.
            // The client never re-derives it from a defaulted boolean, and an
            // UNCLEAR state is not a rejection: only NOT_ELIGIBLE blocks. It is
            // still shown on the card, so unclear never looks eligible.
            val gates = HardGates(
                eligibilityMet = listing.eligibility != EligibilityState.NOT_ELIGIBLE,
                // The backend sends the reason codes; the badge shows them
                // instead of a fixed work-authorisation message.
                eligibilityBlockers = listing.eligibilityBlockers,
                mandatoryLicenseMet = !listing.requiresLicense || profile.holdsLicense,
                languageRequirementMet = listing.languageRequirement == null ||
                    profile.languages.any { it.equals(listing.languageRequirement, ignoreCase = true) },
                clearanceRequirementMet = !listing.requiresClearance || profile.holdsClearance,
            )

            val hits = listing.skills.filter { skill -> confirmedSkills.any { it.equals(skill, true) } }
            val skillScore = if (listing.skills.isEmpty()) 0.0 else hits.size.toDouble() / listing.skills.size

            // Phase 3: one fit score, tier and reasons from the posting text.
            // This value is both displayed and used for the feed order.
            val fit = FitScorer.score(
                requirements = RequirementExtractor.fromText(
                    title = listing.title,
                    description = listing.description,
                    listingSkills = listing.skills,
                ),
                candidate = CandidateFitProfile(
                    skills = confirmedSkills,
                    inferredSkills = profile.inferredSkills,
                    yearsOfExperience = profileYears,
                    seniorityRank = candidateSeniorityRank,
                ),
                requiredYears = RequirementExtractor.requiredYears(listing.description),
                jobSeniorityRank = RequirementExtractor.seniorityRank(listing.title),
            )

            val jobTokens = MinHash.tokens("${listing.title} ${listing.description}").toSet()
            val rerank = MatchScorer.localRerankProxy(
                targetTitles = persona.targetTitles,
                jobTitle = listing.title,
                descriptionTokens = jobTokens,
                profileTokens = profileTokens,
            )

            val preference = preferenceScore(listing, persona)
            val score = MatchScorer.score(gates, MatchSignals(rerank, skillScore, listing.postedHoursAgo, preference))

            val titleLower = listing.title.lowercase()
            val experience = when {
                titleLower.contains(persona.seniority.lowercase()) -> 1.0
                listOf("senior", "staff", "lead", "principal", "head", "director")
                    .any { titleLower.contains(it) } -> 0.6
                else -> 0.3
            }
            val domain = if (targetTitleTokens.isEmpty()) 0.0 else
                targetTitleTokens.count { it in jobTokens }.toDouble() / targetTitleTokens.size

            val why = buildString {
                append(fit.label)
                if (fit.mandatoryGaps.isNotEmpty()) {
                    append(" · missing ").append(fit.mandatoryGaps.take(3).joinToString(", "))
                }
                append(" · ")
                append(trust.status.label)
                // A candidate who needs a visa must see when sponsorship is unstated.
                if (profile.needsSponsorship && listing.sponsorship != SponsorshipState.PROVIDED) {
                    append(" · ")
                    append(
                        if (listing.sponsorship == SponsorshipState.NOT_PROVIDED) {
                            "no sponsorship stated"
                        } else {
                            "sponsorship not stated"
                        },
                    )
                }
                score.blockedBadge?.let { append(" · ").append(it) }
            }

            val matchResult = MatchEngine.match(
                parseStatus = listing.parseStatus,
                requiredSkills = listing.requiredSkills,
                preferredSkills = listing.preferredSkills,
                domainTags = listing.domainTags,
                minYearsExp = listing.minYearsExp,
                cvSkills = confirmedSkills,
                cvYearsExp = profileYears,
                cvDomains = listOfNotNull(profile.careerDomain.takeIf { it.isNotBlank() }),
                eligibility = listing.eligibility,
            )

            val ranked = RankedListing(
                listing = listing,
                score = score,
                trust = trust,
                dna = MatchDna(skills = skillScore, experience = experience, domain = domain),
                whyMatch = why,
                skillHits = hits,
                nearDuplicates = duplicateCounts[listing.id] ?: 0,
                fit = fit,
                matchResult = matchResult,
            )

            val matchesFilter = when (filter) {
                FeedFilter.ALL -> true
                FeedFilter.FULL_TIME -> listing.employmentType == "Full-Time"
                FeedFilter.FRACTIONAL -> listing.employmentType == "Fractional"
                FeedFilter.HIGH_MATCH -> ranked.fit.tier == FitTier.STRONG_FIT
            }
            val result = if (applyFilters) {
                if (matchesFilter) ranked else null
            } else {
                ranked
            }
            if (result != null) {
                partialScored += result
                if (onPartial != null && (processed % SCORE_PROGRESS_BATCH == 0 || processed == totalListings)) {
                    onPartial(partialScored.sortedWith(sortComparator))
                }
            }
            result
        }
        // Sorting and the caller's atomic commit are the real step 4 work.
        onScoringDone?.invoke()
        return scored.sortedWith(sortComparator)
    }

    /**
     * Score every listing without dropping any row. Used by Explore so the
     * paginated shard keeps all of its jobs while still showing match pills.
     */
    fun scoreOnly(
        listings: List<Listing>,
        persona: Persona,
        profile: Profile,
        preferredCity: String = "",
    ): List<RankedListing> = rank(
        listings = listings,
        persona = persona,
        profile = profile,
        search = "",
        filter = FeedFilter.ALL,
        showPlausible = true,
        preferredCity = preferredCity,
        exploreMode = true,
        strictEligibility = false,
        applyDedupe = false,
        applyFilters = false,
    )

    private val CITY_COORDS: Map<String, Pair<Double, Double>> = mapOf(
        "doha" to (25.2854 to 51.5310), "al wakrah" to (25.1715 to 51.6034), "lusail" to (25.4195 to 51.4906),
        "dubai" to (25.2048 to 55.2708), "abu dhabi" to (24.4539 to 54.3773), "sharjah" to (25.3463 to 55.4209),
        "riyadh" to (24.7136 to 46.6753), "jeddah" to (21.4858 to 39.1925), "manama" to (26.2285 to 50.5860),
        "kuwait city" to (29.3759 to 47.9774), "muscat" to (23.5880 to 58.3829),
        "rawalpindi" to (33.5651 to 73.0169), "islamabad" to (33.6844 to 73.0479),
        "lahore" to (31.5204 to 74.3587), "karachi" to (24.8607 to 67.0011),
        "bangalore" to (12.9716 to 77.5946), "mumbai" to (19.0760 to 72.8777), "delhi" to (28.7041 to 77.1025),
        "london" to (51.5072 to -0.1276), "manchester" to (53.4808 to -2.2426),
        "berlin" to (52.5200 to 13.4050), "munich" to (48.1351 to 11.5820), "frankfurt" to (50.1109 to 8.6821),
        "amsterdam" to (52.3676 to 4.9041), "paris" to (48.8566 to 2.3522), "dublin" to (53.3498 to -6.2603),
        "new york" to (40.7128 to -74.0060), "san francisco" to (37.7749 to -122.4194),
        "toronto" to (43.6532 to -79.3832), "singapore" to (1.3521 to 103.8198), "sydney" to (-33.8688 to 151.2093),
    )

    private fun cityDistanceKm(preferredCity: String, jobLocation: String): Double {
        val target = preferredCity.trim().lowercase()
        if (target.isEmpty()) return 0.0
        val jobLoc = jobLocation.trim().lowercase()
        if (jobLoc.contains(target)) return 0.0
        val (lat1, lon1) = CITY_COORDS[target] ?: return 100_000.0
        val matched = CITY_COORDS.entries.firstOrNull { (name, _) -> jobLoc.contains(name) }?.value
            ?: return 50_000.0
        val (lat2, lon2) = matched
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
            kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        return 6371.0 * 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
    }

    internal fun normalizeApplyUrl(url: String): String {
        return try {
            val uri = java.net.URI(url.trim())
            ((uri.host ?: "").lowercase()) + (uri.path ?: "").trimEnd('/')
        } catch (e: Exception) {
            url.trim().lowercase()
        }
    }

    internal fun fingerprint(listing: Listing): String =
        (listing.employer.trim() + "|" + listing.title.trim()).lowercase().replace(Regex("""\s+"""), " ")

    private fun yearsOfExperience(profile: Profile): Int? {
        val intervals = profile.experiences.mapNotNull { entry ->
            ExperienceMath.parseInterval(entry.startYm, entry.endYm)
        }
        if (intervals.isEmpty()) return null
        return ExperienceMath.totalMonths(intervals) / 12
    }

    private fun preferenceScore(listing: Listing, persona: Persona): Double {
        var score = 0.0
        if (listing.employmentType in persona.employmentTypes) score += PREF_EMPLOYMENT
        val floor = persona.salaryFloor
        if (floor != null && listing.salaryMax != null) {
            if (listing.salaryMax >= floor) score += PREF_SALARY
        } else {
            score += PREF_SALARY / 2 // incomplete information, partial credit
        }
        if (listing.remote || persona.location.contains(listing.location, ignoreCase = true)) {
            score += PREF_LOCATION
        }
        return score.coerceIn(0.0, 1.0)
    }
}
