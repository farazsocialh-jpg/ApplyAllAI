package com.jobradar.core.jobs

import java.time.Instant

data class UnifiedJob(
    val id: String = "",
    val canonicalUrl: String,
    val directApplyUrl: String = canonicalUrl,
    val title: String,
    val company: String,
    val location: String = "",
    val country: String? = null,
    val language: String? = null,
    val workMode: String = "unknown",
    val employmentType: String = "unknown",
    val salaryMin: Double? = null,
    val salaryMax: Double? = null,
    val salaryCurrency: String? = null,
    val description: String = "",
    val descriptionFormatted: String = description,
    val skills: List<String> = emptyList(),
    val sourceProvider: String,
    val sourceConfidence: Double = 0.0,
    val postedAt: Instant? = null,
    val lastSeenAt: Instant? = null,
    val contentHash: String = "",
    val atsProvider: String? = null,
    val atsSlug: String? = null,
    val region: String? = null,
)
