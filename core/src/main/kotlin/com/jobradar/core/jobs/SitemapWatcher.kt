package com.jobradar.core.jobs

data class SitemapEntry(val url: String, val lastModified: String? = null)

object SitemapWatcher {
    fun parseEntries(xml: String): List<SitemapEntry> {
        val entries = mutableListOf<SitemapEntry>()
        val locRegex = Regex("<loc>(.*?)</loc>", RegexOption.IGNORE_CASE)
        val lastmodRegex = Regex("<lastmod>(.*?)</lastmod>", RegexOption.IGNORE_CASE)
        val blocks = Regex("<url>(.*?)</url>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(xml)
        for (block in blocks) {
            val body = block.groupValues[1]
            val loc = locRegex.find(body)?.groupValues?.get(1)?.trim().orEmpty()
            if (loc.isBlank()) continue
            entries += SitemapEntry(loc, lastmodRegex.find(body)?.groupValues?.get(1)?.trim())
        }
        // urlset-less sitemap index entries
        if (entries.isEmpty()) {
            for (match in locRegex.findAll(xml)) {
                entries += SitemapEntry(match.groupValues[1].trim())
            }
        }
        return entries
    }

    fun diff(previous: List<SitemapEntry>, current: List<SitemapEntry>): List<SitemapEntry> {
        val previousUrls = previous.map { it.url }.toSet()
        return current.filter { it.url !in previousUrls }
    }
}
