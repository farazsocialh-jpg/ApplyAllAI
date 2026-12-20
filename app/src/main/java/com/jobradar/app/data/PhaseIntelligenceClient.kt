package com.jobradar.app.data

import android.content.SharedPreferences

/**
 * Result of a phase-intelligence request. Failures are values, never exceptions.
 *
 * The former backend calls were removed for the zero-middleman architecture:
 * ranking, trust, eligibility and tailoring now run on the device. These
 * methods stay as typed no-ops so existing call sites keep a single contract.
 */
sealed interface PhaseOutcome<out T> {
    data class Ok<T>(val value: T) : PhaseOutcome<T>
    data class Error(val message: String) : PhaseOutcome<Nothing>
}

/** Evidence-aware match result (computed on-device by [com.jobradar.core.match]). */
data class PhaseMatchResult(
    val overallScore: Double,
    val mandatoryCoverage: Double,
    val preferredCoverage: Double,
    val matchedMandatory: List<String>,
    val missingMandatory: List<String>,
    val matchedPreferred: List<String>,
    val experienceCompatible: Boolean?,
    val seniorityCompatible: Boolean?,
    val locationCompatible: Boolean?,
    val authorizationCompatible: Boolean?,
    val reasons: List<String>,
    val missingSkills: List<String>,
)

/** Sponsorship classification. */
data class PhaseSponsorshipResult(
    val state: String,
    val evidence: List<String>,
    val requiresExistingAuthorisation: Boolean,
)

/** Remote eligibility. */
data class PhaseRemoteResult(
    val arrangement: String?,
    val allowedCountries: List<String>,
    val restricted: Boolean,
    val timeZoneRestrictions: List<String>,
    val residencyRequired: Boolean,
    val relocationRequired: Boolean,
    val worldwide: Boolean,
    val evidence: List<String>,
)

/** Skills-gap analysis. */
data class PhaseSkillsGapResult(
    val targetSkills: List<String>,
    val matched: List<String>,
    val missing: List<String>,
    val extra: List<String>,
    val coverage: Double,
    val learningPriorities: List<String>,
)

object PhaseIntelligenceClient {

    private const val OFFLINE = "Not available on-device."

    suspend fun sourceRegistry(
        preferences: SharedPreferences,
        allowHttp: Boolean,
    ): PhaseOutcome<Int> = PhaseOutcome.Error(OFFLINE)

    suspend fun matchScore(
        preferences: SharedPreferences,
        profileSkills: Map<String, String>,
        jobRequired: List<String>,
        jobPreferred: List<String> = emptyList(),
        allowHttp: Boolean,
    ): PhaseOutcome<PhaseMatchResult> = PhaseOutcome.Error(OFFLINE)

    suspend fun sponsorship(
        preferences: SharedPreferences,
        title: String?,
        description: String?,
        allowHttp: Boolean,
    ): PhaseOutcome<PhaseSponsorshipResult> = PhaseOutcome.Error(OFFLINE)

    suspend fun remote(
        preferences: SharedPreferences,
        text: String?,
        workModeHint: String? = null,
        allowHttp: Boolean,
    ): PhaseOutcome<PhaseRemoteResult> = PhaseOutcome.Error(OFFLINE)

    suspend fun skillsGap(
        preferences: SharedPreferences,
        profileSkills: List<String>,
        targetSkills: List<String>,
        allowHttp: Boolean,
    ): PhaseOutcome<PhaseSkillsGapResult> = PhaseOutcome.Error(OFFLINE)

    suspend fun coverLetter(
        preferences: SharedPreferences,
        candidateName: String,
        jobTitle: String,
        company: String,
        verifiedSkills: List<String>,
        verifiedExperience: List<String> = emptyList(),
        tone: String = "professional",
        allowHttp: Boolean,
    ): PhaseOutcome<String> = PhaseOutcome.Error(OFFLINE)
}
