package com.jobradar.core.trust

/** Spec 1.4 — the three trust dimensions and their states. */
enum class EmployerLegitimacy { CONFIRMED, PROBABLE, UNKNOWN, SUSPICIOUS }

enum class ListingAuthenticity {
    OFFICIAL_DIRECT, CORROBORATED_BOARD, PLAUSIBLE, UNVERIFIED, SUSPICIOUS
}

enum class RecruitmentActivity {
    RECENTLY_VERIFIED_OPEN, PUBLISHED_ACTIVITY_UNKNOWN, STALE, REMOVED, CLOSED
}

enum class ScamSignal(val label: String) {
    UPFRONT_FEE("Upfront fee requested"),
    PAYMENT_OR_EQUIPMENT_TRAP("Payment or equipment purchase trap"),
    OFF_PLATFORM_MESSAGING("Off-platform messaging before application"),
    BROKEN_OR_MALICIOUS_REDIRECT("Broken or malicious redirect"),
}

data class TrustDraft(
    val employer: EmployerLegitimacy,
    val listing: ListingAuthenticity,
    val activity: RecruitmentActivity,
    val scamSignals: Set<ScamSignal> = emptySet(),
    val evidence: List<String> = emptyList(),
)

enum class TrustStatus(val label: String) {
    VERIFIED_DIRECT("Verified Direct"),
    VERIFIED_BOARD_AGENCY("Verified Board / Agency"),
    PLAUSIBLE("Plausible"),
    UNCERTAIN("Uncertain"),
    QUARANTINED("Quarantined"),
    CLOSED_OR_REMOVED("Closed / Removed"),
}

enum class FeedVisibility {
    /** Shown prominently with an evidence drawer. */
    PROMINENT,

    /** Opt-in only, labelled with a caution. */
    OPT_IN_WITH_CAUTION,

    /** Restricted visibility. */
    RESTRICTED,

    /** Hidden from feeds pending admin review. */
    HIDDEN_PENDING_REVIEW,

    /** Leaves active feeds but keeps tracker history. */
    TRACKER_ONLY,
}

data class TrustAssessment(
    val status: TrustStatus,
    val visibility: FeedVisibility,
    val requiresOptIn: Boolean,
    val evidence: List<String>,
    val blockers: List<String>,
) {
    val inFeed: Boolean
        get() = visibility == FeedVisibility.PROMINENT || visibility == FeedVisibility.OPT_IN_WITH_CAUTION
}

object TrustEngine {

    fun evaluate(draft: TrustDraft): TrustAssessment {
        val blockers = buildList {
            addAll(draft.scamSignals.map { it.label })
            if (draft.employer == EmployerLegitimacy.SUSPICIOUS) add("Employer legitimacy is suspicious")
            if (draft.listing == ListingAuthenticity.SUSPICIOUS) add("Listing authenticity is suspicious")
        }
        val evidence = draft.evidence

        if (draft.scamSignals.isNotEmpty() ||
            draft.employer == EmployerLegitimacy.SUSPICIOUS ||
            draft.listing == ListingAuthenticity.SUSPICIOUS
        ) {
            return TrustAssessment(
                status = TrustStatus.QUARANTINED,
                visibility = FeedVisibility.HIDDEN_PENDING_REVIEW,
                requiresOptIn = false,
                evidence = evidence,
                blockers = blockers,
            )
        }

        if (draft.activity == RecruitmentActivity.REMOVED ||
            draft.activity == RecruitmentActivity.CLOSED
        ) {
            return TrustAssessment(
                status = TrustStatus.CLOSED_OR_REMOVED,
                visibility = FeedVisibility.TRACKER_ONLY,
                requiresOptIn = false,
                evidence = evidence,
                blockers = blockers,
            )
        }

        val fresh = draft.activity == RecruitmentActivity.RECENTLY_VERIFIED_OPEN
        val employerTrusted = draft.employer == EmployerLegitimacy.CONFIRMED
        val employerPlausible = draft.employer == EmployerLegitimacy.CONFIRMED ||
            draft.employer == EmployerLegitimacy.PROBABLE

        if (fresh && employerTrusted && draft.listing == ListingAuthenticity.OFFICIAL_DIRECT) {
            return TrustAssessment(
                TrustStatus.VERIFIED_DIRECT, FeedVisibility.PROMINENT, false, evidence, blockers,
            )
        }
        if (fresh && employerPlausible && draft.listing == ListingAuthenticity.CORROBORATED_BOARD) {
            return TrustAssessment(
                TrustStatus.VERIFIED_BOARD_AGENCY, FeedVisibility.PROMINENT, false, evidence, blockers,
            )
        }
        if (employerPlausible && draft.listing == ListingAuthenticity.PLAUSIBLE) {
            return TrustAssessment(
                TrustStatus.PLAUSIBLE, FeedVisibility.OPT_IN_WITH_CAUTION, true, evidence, blockers,
            )
        }
        return TrustAssessment(
            TrustStatus.UNCERTAIN, FeedVisibility.RESTRICTED, false, evidence, blockers,
        )
    }
}
