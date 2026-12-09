package com.jobradar.core.jobs

object CareerPageDetector {
    fun isCareerPage(url: String? = null, html: String? = null): Boolean {
        val haystack = (url.orEmpty() + "\n" + html.orEmpty()).lowercase()
        return listOf("careers", "jobs", "join-us", "join_us", "open-roles", "open_roles", "vacancies")
            .any { haystack.contains(it) }
    }

    fun classify(url: String? = null, html: String? = null): String? = AtsDetector.detect(url, html)
}
