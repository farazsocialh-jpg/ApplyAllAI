package com.jobradar.app.data

import java.net.URI

/**
 * Groups the listings already cached on the device by company, so the deep dive
 * can show every other open role at the same employer. No network call is made.
 */
data class CompanySnapshot(
    val displayName: String,
    val normalizedKey: String,
    val domain: String?,
    val openRoles: List<RankedListing>,
    val primaryLocation: String?,
    val activeHirer: Boolean,
) {
    /** Roles at this company other than the one on screen. */
    fun others(current: RankedListing): List<RankedListing> =
        openRoles.filter { it.listing.id != current.listing.id }
}

object CompanyAggregator {

    private val suffixes = Regex(
        "\\b(limited|ltd|inc|llc|corp|corporation|pvt|private|pakistan|gmbh)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Job-board hosts say nothing about the employer, so they are ignored. */
    private val aggregatorHosts = setOf(
        "linkedin.com",
        "indeed.com",
        "glassdoor.com",
        "rozee.pk",
        "bayt.com",
        "monster.com",
    )

    fun normalize(name: String): String =
        name.replace(suffixes, "")
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    fun extractHost(url: String?): String? = runCatching {
        val host = URI(url ?: return null).host?.lowercase()?.removePrefix("www.") ?: return null
        if (host in aggregatorHosts) null else host
    }.getOrNull()

    fun buildSnapshot(current: RankedListing, allCached: List<RankedListing>): CompanySnapshot {
        val targetKey = normalize(current.listing.employer)
        val targetHost = extractHost(current.listing.applyUrl)
        val sameCompany = allCached.filter { item ->
            val keyMatch = targetKey.isNotBlank() && normalize(item.listing.employer) == targetKey
            val hostMatch = targetHost != null && extractHost(item.listing.applyUrl) == targetHost
            keyMatch || hostMatch
        }.sortedByDescending { it.percent }

        val topCity = sameCompany
            .mapNotNull { it.listing.location.split(",").firstOrNull()?.trim() }
            .filter { it.isNotBlank() }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key

        return CompanySnapshot(
            displayName = current.listing.employer,
            normalizedKey = targetKey,
            domain = targetHost,
            openRoles = sameCompany,
            primaryLocation = topCity,
            activeHirer = sameCompany.size >= 2,
        )
    }
}
