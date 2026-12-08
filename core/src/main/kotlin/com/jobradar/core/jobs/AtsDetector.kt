package com.jobradar.core.jobs

object AtsDetector {
    val providers = listOf("greenhouse", "lever", "ashby", "workable", "smartrecruiters", "recruitee", "jsonld_sitemap", "html_careers", "rss")

    private val patterns = mapOf(
        "greenhouse" to listOf("boards.greenhouse.io", "greenhouse.io", "grnh.se"),
        "lever" to listOf("jobs.lever.co", "lever.co"),
        "ashby" to listOf("jobs.ashbyhq.com", "ashbyhq.com"),
        "workable" to listOf("apply.workable.com", "workable.com"),
        "smartrecruiters" to listOf("jobs.smartrecruiters.com", "smartrecruiters.com"),
        "recruitee" to listOf("recruitee.com"),
    )

    fun detect(url: String? = null, html: String? = null, text: String? = null): String? {
        val haystack = (url.orEmpty() + "\n" + html.orEmpty() + "\n" + text.orEmpty()).lowercase()
        for ((provider, needles) in patterns) {
            if (needles.any { haystack.contains(it) }) return provider
        }
        if (html.orEmpty().contains("application/ld+json", ignoreCase = true) &&
            html.orEmpty().contains("\"JobPosting\"", ignoreCase = true)) {
            return "jsonld_sitemap"
        }
        if (html.orEmpty().contains("<rss", ignoreCase = true) || html.orEmpty().contains("application/rss+xml", ignoreCase = true)) {
            return "rss"
        }
        if (html.orEmpty().contains("careers", ignoreCase = true) || html.orEmpty().contains("jobs", ignoreCase = true)) {
            return "html_careers"
        }
        return null
    }

    fun detectProvider(url: String? = null, html: String? = null, text: String? = null): String? = detect(url, html, text)
    fun classify(url: String? = null, html: String? = null, text: String? = null): String? = detect(url, html, text)
    fun detectAts(url: String? = null, html: String? = null, text: String? = null): String? = detect(url, html, text)

    fun atsSlug(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val path = url.substringAfter("://", "").substringAfter("/", "").trimEnd('/')
        return path.split("/").firstOrNull()?.takeIf { it.isNotBlank() }
    }
}
