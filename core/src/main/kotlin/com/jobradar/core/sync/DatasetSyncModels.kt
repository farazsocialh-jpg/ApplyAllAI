package com.jobradar.core.sync

enum class RemoteEligibilityCode {
    ONSITE,
    HYBRID,
    REMOTE_COUNTRY_RESTRICTED,
    REMOTE_REGION_RESTRICTED,
    REMOTE_WORLDWIDE,
    REMOTE_UNSPECIFIED,
    UNKNOWN
}

enum class SponsorshipEvidenceCode {
    SPONSORSHIP_EXPLICITLY_AVAILABLE,
    SPONSORSHIP_NOT_AVAILABLE,
    WORK_AUTHORIZATION_REQUIRED,
    COUNTRY_RESTRICTED,
    UNKNOWN
}

data class DatasetShardMeta(
    val shardId: String,
    val countryCode: String,
    val recordCount: Int,
    val relativePath: String,
    val sha256: String,
    val sizeBytes: Long
)

data class DatasetManifestMeta(
    val datasetVersion: String,
    val schemaVersion: String,
    val minAndroidSchemaVersion: Int,
    val builtAt: String,
    val totalActiveJobs: Int,
    val totalExpiredJobs: Int,
    val shards: List<DatasetShardMeta>
)

data class CandidateEligibilityInput(
    val eligibleCountriesIso2: Set<String>,
    val allowWorldwideRemote: Boolean,
    val allowCountryRestrictedRemote: Boolean
)

data class JobEligibilityDecision(
    val eligible: Boolean,
    val reasons: List<String>
)

fun evaluateHardEligibility(
    jobCountryIso2: String?,
    allowedCountriesIso2: List<String>,
    remoteEligibility: RemoteEligibilityCode,
    candidate: CandidateEligibilityInput
): JobEligibilityDecision {
    val reasons = mutableListOf<String>()
    val normalizedJobCountry = jobCountryIso2?.trim()?.uppercase()
    val normalizedAllowed = allowedCountriesIso2.map { it.trim().uppercase() }.filter { it.isNotEmpty() }

    return when (remoteEligibility) {
        RemoteEligibilityCode.REMOTE_WORLDWIDE -> {
            if (candidate.allowWorldwideRemote) {
                JobEligibilityDecision(true, listOf("Worldwide remote allowed"))
            } else {
                reasons += "Worldwide remote disabled in candidate preferences"
                JobEligibilityDecision(false, reasons)
            }
        }
        RemoteEligibilityCode.REMOTE_COUNTRY_RESTRICTED -> {
            if (!candidate.allowCountryRestrictedRemote) {
                reasons += "Country-restricted remote disabled in candidate preferences"
                return JobEligibilityDecision(false, reasons)
            }
            val overlap = normalizedAllowed.intersect(candidate.eligibleCountriesIso2)
            if (overlap.isNotEmpty()) {
                JobEligibilityDecision(true, listOf("Eligible for restricted remote countries: ${overlap.joinToString()}"))
            } else {
                reasons += "Candidate not eligible for restricted remote countries: ${normalizedAllowed.joinToString()}"
                JobEligibilityDecision(false, reasons)
            }
        }
        RemoteEligibilityCode.ONSITE,
        RemoteEligibilityCode.HYBRID,
        RemoteEligibilityCode.REMOTE_REGION_RESTRICTED,
        RemoteEligibilityCode.REMOTE_UNSPECIFIED,
        RemoteEligibilityCode.UNKNOWN -> {
            if (normalizedJobCountry != null && normalizedJobCountry in candidate.eligibleCountriesIso2) {
                JobEligibilityDecision(true, listOf("Eligible in country $normalizedJobCountry"))
            } else {
                reasons += "Country ${normalizedJobCountry ?: "UNKNOWN"} not in eligible set"
                JobEligibilityDecision(false, reasons)
            }
        }
    }
}
