package com.jobradar.app.data

import com.jobradar.core.audit.ExperienceMath
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.discovery.DuplicateDetector
import com.jobradar.core.discovery.JobDocument
import com.jobradar.core.discovery.MinHash
import com.jobradar.core.match.CandidateFitProfile
import com.jobradar.core.match.FitRanking
import com.jobradar.core.match.FitScorer
import com.jobradar.core.match.FitTier
import com.jobradar.core.match.HardGates
import com.jobradar.core.match.MatchDna
import com.jobradar.core.match.MatchScorer
import com.jobradar.core.match.MatchSignals
import com.jobradar.core.match.RequirementExtractor
import com.jobradar.core.trust.FeedVisibility
import com.jobradar.core.trust.TrustEngine

object RadarRanker {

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
    ): List<RankedListing> {
        val query = search.trim().lowercase()

        val duplicateOf: Map<String, String>
        val duplicateCounts: Map<String, Int>
        run {
            val clusters = DuplicateDetector.clusters(
                listings.map { listing ->
                    JobDocument(
                        id = listing.id,
                        title = listing.title,
                        employer = listing.employer,
                        location = listing.location,
                        description = listing.description,
                    )
                },
            )
            duplicateOf = clusters
                .flatMap { cluster ->
                    cluster.memberIds
                        .filter { id -> id != cluster.canonicalId }
                        .map { id -> id to cluster.canonicalId }
                }
                .toMap()
            duplicateCounts = duplicateOf.values.groupingBy { it }.eachCount()
        }

        val profileTokens = MinHash.tokens(
            profile.bullets.joinToString(" ") + " " + persona.demandSkills.joinToString(" "),
        ).toSet()
        val targetTitleTokens = persona.targetTitles
            .flatMap { MinHash.tokens(it) }
            .toSet()

        val profileYears = yearsOfExperience(profile)
        val candidateSeniorityRank = RequirementExtractor.seniorityRank(persona.seniority)

        return listings.mapNotNull { listing ->
            if (listing.id in duplicateOf) return@mapNotNull null
            val excluded = persona.exclusions.any { ex ->
                ex.isNotBlank() && (
                    listing.employer.contains(ex, ignoreCase = true) ||
                        listing.title.contains(ex, ignoreCase = true) ||
                        listing.description.contains(ex, ignoreCase = true) ||
                        listing.skills.any { it.contains(ex, ignoreCase = true) }
                    )
            }
            if (excluded) return@mapNotNull null

            val trust = TrustEngine.evaluate(listing.trust)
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

            if (query.isNotEmpty() &&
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
            // Eligibility is the backend's decision (Phase 1 authority rule).
            // The client never re-derives it from a defaulted boolean, and an
            // UNCLEAR state is not a rejection: only NOT_ELIGIBLE blocks.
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

            val hits = listing.skills.filter { skill -> profile.skills.any { it.equals(skill, true) } }
            val skillScore = if (listing.skills.isEmpty()) 0.5 else hits.size.toDouble() / listing.skills.size

            // Phase 3: one fit score, tier and reasons from the posting text.
            // This value is both displayed and used for the feed order.
            val fit = FitScorer.score(
                requirements = RequirementExtractor.fromText(
                    title = listing.title,
                    description = listing.description,
                    listingSkills = listing.skills,
                ),
                candidate = CandidateFitProfile(
                    skills = profile.skills,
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
                score.blockedBadge?.let { append(" · ").append(it) }
            }

            val ranked = RankedListing(
                listing = listing,
                score = score,
                trust = trust,
                dna = MatchDna(skills = skillScore, experience = experience, domain = domain),
                whyMatch = why,
                skillHits = hits,
                nearDuplicates = duplicateCounts[listing.id] ?: 0,
                fit = fit,
            )

            val matchesFilter = when (filter) {
                FeedFilter.ALL -> true
                FeedFilter.FULL_TIME -> listing.employmentType == "Full-Time"
                FeedFilter.FRACTIONAL -> listing.employmentType == "Fractional"
                FeedFilter.HIGH_MATCH -> ranked.fit.tier == FitTier.STRONG_FIT
            }
            if (matchesFilter) ranked else null
        }.sortedWith(
            // The displayed value and the order are the same number, so a card
            // can never show a higher score above a lower one.
            FitRanking.byScore<RankedListing> { it.fit }
                .thenBy { it.listing.id },
        )
    }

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
