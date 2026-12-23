package com.jobradar.app.data

/**
 * Resolves the default location token using the priority order:
 * 1. last explicitly saved manual/GPS location selection
 * 2. country/location parsed from the uploaded resume/CV
 * 3. country/location selected during onboarding
 * 4. fallback (Remote/Global) when none of the above exist
 *
 * The result is a short location token such as a country code (\"PK\"), \"Remote\",
 * or \"All\" (global). No country is ever hardcoded here.
 */
object DefaultLocationResolver {

    fun resolve(
        saved: String?,
        resume: String?,
        onboarding: String?,
        fallback: String = "All",
    ): String {
        normalize(saved)?.let { return it }
        normalize(resume)?.let { return it }
        normalize(onboarding)?.let { return it }
        return fallback.trim().ifBlank { "All" }
    }

    private fun normalize(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val lower = value.lowercase()
        return when (lower) {
            "remote" -> "Remote"
            "global", "all", "worldwide" -> "All"
            else -> DiscoveryClient.residenceCountryFromLocation(value)?.uppercase() ?: value
        }
    }
}

fun resolveDefaultLocation(
    saved: String?,
    resume: String?,
    onboarding: String?,
    fallback: String = "All",
): String = DefaultLocationResolver.resolve(saved, resume, onboarding, fallback)