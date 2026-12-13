package com.jobradar.core.jobs.jsonld

import com.jobradar.core.jobs.UnifiedJob

object JobPostingParser {
    fun parse(jsonLd: String): UnifiedJob? {
        val text = jsonLd.trim()
        if (text.isBlank() || !text.contains("JobPosting", ignoreCase = true)) return null
        val title = stringField(text, "title").ifBlank { stringField(text, "name") }
        val company = nestedField(text, "hiringOrganization", "name")
        val url = stringField(text, "url").ifBlank { stringField(text, "sameAs") }
        val location = nestedField(text, "jobLocation", "addressLocality")
            .ifBlank { nestedField(text, "jobLocation", "address", "addressLocality") }
        val description = stringField(text, "description")
        return UnifiedJob(
            canonicalUrl = url.ifBlank { "about:blank" },
            directApplyUrl = url.ifBlank { "about:blank" },
            title = title.ifBlank { "Untitled role" },
            company = company.ifBlank { "Unknown" },
            location = location,
            description = description,
            descriptionFormatted = formatDescription(description),
            sourceProvider = "jsonld",
        )
    }

    fun parseJobPosting(jsonLd: String): UnifiedJob? = parse(jsonLd)

    fun extractJobPostings(html: String): List<String> {
        val result = mutableListOf<String>()
        val regex = Regex("""<script[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>(.*?)</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (match in regex.findAll(html)) {
            val body = match.groupValues[1].trim()
            if (body.contains("JobPosting", ignoreCase = true)) result += body
        }
        return result
    }

    fun formatDescription(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var text = html
        text = text.replace(Regex("<h[1-6][^>]*>(.*?)</h[1-6]>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n\n$1\n\n")
        text = text.replace(Regex("<li[^>]*>(.*?)</li>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n• $1")
        text = text.replace(Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n\n$1\n\n")
        text = text.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        text = text.replace(Regex("<[^>]+>"), "")
        text = htmlDecode(text)
        return text.replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    private fun stringField(json: String, field: String): String {
        val regex = Regex("\"" + Regex.escape(field) + "\"\\s*:\\s*\"((?:\\\\.|[^\"])*)\"")
        return regex.find(json)?.groupValues?.get(1)?.let { unescape(it) }.orEmpty()
    }

    private fun nestedField(json: String, parent: String, vararg fields: String): String {
        // Find the parent object's span, then extract the requested field inside it.
        val parentRegex = Regex("\"" + Regex.escape(parent) + "\"\\s*:\\s*\\{([^}]*)\\}", RegexOption.DOT_MATCHES_ALL)
        val parentBody = parentRegex.find(json)?.groupValues?.get(1) ?: return ""
        var current = parentBody
        for (field in fields.dropLast(1)) {
            val nestedRegex = Regex("\"" + Regex.escape(field) + "\"\\s*:\\s*\\{([^}]*)\\}", RegexOption.DOT_MATCHES_ALL)
            current = nestedRegex.find(current)?.groupValues?.get(1) ?: return ""
        }
        return stringField("{" + current + "}", fields.last())
    }

    private fun unescape(value: String): String =
        value.replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")

    private fun htmlDecode(value: String): String =
        value.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
}
