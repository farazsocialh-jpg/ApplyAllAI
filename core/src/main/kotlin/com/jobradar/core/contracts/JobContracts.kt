package com.jobradar.core.contracts

/**
 * Canonical job data contracts shared by the Android client and the FastAPI
 * backend. Wire values are stable strings; this file is the Kotlin half of the
 * contract and `backend/app/contracts.py` is the Python half. A contract test
 * compares the two vocabularies.
 *
 * Rule: an unknown or missing value never becomes a positive answer. Every
 * `fromWire` overload falls back to the neutral state (`UNKNOWN` / `UNCLEAR`).
 */

/** Whether the user may take this job, with evidence. */
enum class EligibilityState(val wire: String) {
    ELIGIBLE("ELIGIBLE"),
    UNCLEAR("UNCLEAR"),
    NOT_ELIGIBLE("NOT_ELIGIBLE"),
    ;

    companion object {
        fun fromWire(value: String?): EligibilityState =
            entries.firstOrNull { it.wire == value?.trim()?.uppercase() } ?: UNCLEAR
    }
}

/**
 * Whether the employer is on a sponsor register. This is an employer fact, not
 * a statement that this vacancy sponsors.
 */
enum class SponsorLicence(val wire: String) {
    LICENSED("LICENSED"),
    NOT_LISTED("NOT_LISTED"),
    UNKNOWN("UNKNOWN"),
    ;

    companion object {
        fun fromWire(value: String?): SponsorLicence =
            entries.firstOrNull { it.wire == value?.trim()?.uppercase() } ?: UNKNOWN
    }
}

/** Sponsorship stated by the vacancy. Never inferred from silence. */
enum class SponsorshipState(val wire: String) {
    PROVIDED("PROVIDED"),
    NOT_PROVIDED("NOT_PROVIDED"),
    UNKNOWN("UNKNOWN"),
    ;

    companion object {
        fun fromWire(value: String?): SponsorshipState =
            entries.firstOrNull { it.wire == value?.trim()?.uppercase() } ?: UNKNOWN
    }
}

/** Reach of a remote role. `REGION` keeps its region name in [RemoteEligibility]. */
enum class RemoteScope(val wire: String) {
    WORLDWIDE("WORLDWIDE"),
    REGION("REGION"),
    COUNTRY("COUNTRY"),
    UNCLEAR("UNCLEAR"),
    ;

    companion object {
        fun fromWire(value: String?): RemoteScope =
            entries.firstOrNull { it.wire == value?.trim()?.uppercase() } ?: UNCLEAR
    }
}

/** Canonical work arrangement. Wire values stay lowercase for API compatibility. */
enum class WorkArrangement(val wire: String) {
    REMOTE("remote"),
    HYBRID("hybrid"),
    ONSITE("onsite"),
    UNKNOWN("unknown"),
    ;

    companion object {
        fun fromWire(value: String?): WorkArrangement =
            entries.firstOrNull { it.wire == value?.trim()?.lowercase() } ?: UNKNOWN
    }
}

/** Canonical employment type. Hyphenated values match the backend index. */
enum class EmploymentTypeCanonical(val wire: String) {
    FULL_TIME("full-time"),
    PART_TIME("part-time"),
    CONTRACT("contract"),
    FRACTIONAL("fractional"),
    INTERNSHIP("internship"),
    UNKNOWN("unknown"),
    ;

    companion object {
        fun fromWire(value: String?): EmploymentTypeCanonical =
            entries.firstOrNull { it.wire == value?.trim()?.lowercase() } ?: UNKNOWN
    }
}

/** Where a fact came from. `DERIVED` means computed, not read from the source. */
enum class FactSource(val wire: String) {
    SOURCE("SOURCE"),
    USER_CONFIRMED("USER_CONFIRMED"),
    DERIVED("DERIVED"),
    UNKNOWN("UNKNOWN"),
    ;

    companion object {
        fun fromWire(value: String?): FactSource =
            entries.firstOrNull { it.wire == value?.trim()?.uppercase() } ?: UNKNOWN
    }
}

/** Mandatory vs preferred requirement. Unknown is not mandatory. */
enum class RequirementStrength(val wire: String) {
    MANDATORY("MANDATORY"),
    PREFERRED("PREFERRED"),
    UNKNOWN("UNKNOWN"),
    ;

    companion object {
        fun fromWire(value: String?): RequirementStrength =
            entries.firstOrNull { it.wire == value?.trim()?.uppercase() } ?: UNKNOWN
    }
}

/** One piece of evidence behind a classification. */
data class FieldEvidence(
    /** Where the fact came from, for example `posting_text` or `uk_sponsor_register`. */
    val source: String,
    val sourceUrl: String? = null,
    /** ISO-8601 instant when the source was read. */
    val observedAt: String? = null,
    /** 0..1 confidence, or null when the source is a direct statement. */
    val confidence: Double? = null,
    val method: FactSource = FactSource.UNKNOWN,
    /** The exact words that decided the fact, when they came from text. */
    val quote: String? = null,
    /** Where the words were found, for example `description` or `title`. */
    val location: String? = null,
) {
    init {
        require(source.isNotBlank()) { "evidence needs a source" }
        require(confidence == null || confidence in 0.0..1.0) {
            "evidence confidence must be within 0..1"
        }
    }
}

/** Salary band with its currency. A band without a currency is not comparable. */
data class SalaryRange(
    val min: Int? = null,
    val max: Int? = null,
    /** ISO 4217 code, or null when the source did not state one. */
    val currency: String? = null,
) {
    init {
        require(currency == null || (currency.length == 3 && currency.all { it.isLetter() })) {
            "salary currency must be a 3-letter ISO 4217 code"
        }
        require(min == null || max == null || min <= max) { "salary min must not exceed max" }
    }

    /** True only when both bands name a currency and it is the same currency. */
    fun comparableWith(other: SalaryRange): Boolean =
        currency != null && other.currency != null && currency == other.currency

    companion object {
        val UNKNOWN = SalaryRange()
    }
}

/** Sponsorship decision plus the evidence that produced it. */
data class Sponsorship(
    val state: SponsorshipState = SponsorshipState.UNKNOWN,
    val evidence: List<FieldEvidence> = emptyList(),
) {
    init {
        // A positive or negative decision needs at least one piece of evidence.
        require(state == SponsorshipState.UNKNOWN || evidence.isNotEmpty()) {
            "a stated sponsorship decision needs evidence"
        }
    }

    val isDecided: Boolean get() = state != SponsorshipState.UNKNOWN

    companion object {
        val UNKNOWN = Sponsorship()
    }
}

/** Remote reach of a job: worldwide, a region, or named countries. */
data class RemoteEligibility(
    val scope: RemoteScope = RemoteScope.UNCLEAR,
    /** Uppercase ISO 3166-1 alpha-2 codes covered by the role. */
    val countries: Set<String> = emptySet(),
    /** Region label such as `EMEA`; never expanded into a country list here. */
    val region: String? = null,
    val evidence: List<FieldEvidence> = emptyList(),
) {
    init {
        require(scope != RemoteScope.COUNTRY || countries.isNotEmpty()) {
            "COUNTRY scope needs at least one country"
        }
    }

    companion object {
        val UNCLEAR = RemoteEligibility()
    }
}

/** Eligibility decision with blocked reasons and evidence. */
data class Eligibility(
    val state: EligibilityState = EligibilityState.UNCLEAR,
    val blockers: List<String> = emptyList(),
    val evidence: List<FieldEvidence> = emptyList(),
) {
    init {
        require(state != EligibilityState.NOT_ELIGIBLE || blockers.isNotEmpty()) {
            "NOT_ELIGIBLE requires at least one blocker"
        }
    }

    val isEligible: Boolean get() = state == EligibilityState.ELIGIBLE

    companion object {
        val UNCLEAR = Eligibility()
    }
}

/** When the client first saw a job and when it last confirmed it is open. */
data class Provenance(
    val firstSeenAt: String? = null,
    /** Null means the posting was never re-checked, not that it is fresh. */
    val lastVerifiedAt: String? = null,
    val sourceLabel: String? = null,
) {
    val isVerified: Boolean get() = !lastVerifiedAt.isNullOrBlank()
}
