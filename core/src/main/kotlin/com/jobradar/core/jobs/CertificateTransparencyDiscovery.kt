package com.jobradar.core.jobs

object CertificateTransparencyDiscovery {
    val interestingPrefixes = listOf("jobs", "careers", "apply", "talent", "recruit")

    fun discoverSubdomains(crtShJson: String): List<String> {
        val result = linkedSetOf<String>()
        val regex = Regex("\"name_value\"\\s*:\\s*\"([^\"]+)\"")
        for (match in regex.findAll(crtShJson)) {
            for (line in match.groupValues[1].split("\\n")) {
                val host = line.trim().lowercase().removePrefix("*.")
                if (host.isBlank()) continue
                if (interestingPrefixes.any { host.startsWith("$it.") || host == it }) {
                    result += host
                }
            }
        }
        return result.toList()
    }
}
