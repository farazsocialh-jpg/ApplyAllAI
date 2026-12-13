package com.jobradar.core.jobs

class SourceGraph(private val seedPackProvider: SeedPackProvider? = null) {
    fun loadSeeds(region: String): List<UnifiedJob> = emptyList()

    fun deduplicate(jobs: List<UnifiedJob>): List<UnifiedJob> {
        val byKey = linkedMapOf<String, UnifiedJob>()
        for (job in jobs) {
            val key = (job.canonicalUrl.ifBlank { job.directApplyUrl }).lowercase()
            val existing = byKey[key]
            if (existing == null || job.sourceConfidence > existing.sourceConfidence) {
                byKey[key] = job
            }
        }
        // Also dedupe by normalized company+title+location.
        val result = mutableListOf<UnifiedJob>()
        val seen = mutableSetOf<String>()
        for (job in byKey.values) {
            val key = listOf(job.company, job.title, job.location).joinToString("|").lowercase().replace(Regex("\\s+"), " ").trim()
            if (key in seen) continue
            seen += key
            result += job
        }
        return result
    }

    fun applyCountryMix(jobs: List<UnifiedJob>, selectedCountry: String? = null): List<UnifiedJob> {
        if (jobs.isEmpty()) return jobs
        val country = selectedCountry?.trim()?.uppercase()
        val local = if (country.isNullOrBlank()) jobs.filter { it.workMode != "remote" } else jobs.filter { it.country?.uppercase() == country || it.location.uppercase().contains(country) }
        val remote = jobs.filter { it.workMode == "remote" }
        val global = jobs.filter { it !in local && it !in remote }

        val targetLocal = (jobs.size * 0.7).toInt().coerceAtLeast(0)
        val targetRemote = (jobs.size * 0.2).toInt().coerceAtLeast(0)
        val targetGlobal = jobs.size - targetLocal - targetRemote

        val selected = mutableListOf<UnifiedJob>()
        selected += local.take(targetLocal)
        selected += remote.take(targetRemote)
        selected += global.take(targetGlobal)
        // Fill remainder deterministically.
        if (selected.size < jobs.size) {
            for (job in jobs) {
                if (job !in selected) selected += job
                if (selected.size >= jobs.size) break
            }
        }
        return selected.distinctBy { it.canonicalUrl }
    }

    fun pruneDeadLinks(jobs: List<UnifiedJob>): List<UnifiedJob> =
        jobs.filter { it.canonicalUrl.isNotBlank() && it.canonicalUrl != "about:blank" }

    // Aliases
    fun dedupe(jobs: List<UnifiedJob>): List<UnifiedJob> = deduplicate(jobs)
    fun mix(jobs: List<UnifiedJob>, selectedCountry: String? = null): List<UnifiedJob> = applyCountryMix(jobs, selectedCountry)
}
