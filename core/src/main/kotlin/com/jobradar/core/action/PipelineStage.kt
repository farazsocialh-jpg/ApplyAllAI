package com.jobradar.core.action

/**
 * Stages of one application in the local Action Hub pipeline.
 *
 * The stage machine is deterministic and lives in :core so the Room layer and
 * the UI agree on which moves are legal. A stage can always move to itself
 * (a no-op save).
 */
enum class PipelineStage(val label: String) {
    SAVED("Saved"),
    PREPARING("Preparing"),
    APPLIED("Applied"),
    FOLLOW_UP("Follow-Up"),
    INTERVIEW("Interview"),
    OFFER("Offer"),
    CLOSED("Closed");

    /** Open stages still receive follow-up reminders. */
    val isActive: Boolean get() = this != OFFER && this != CLOSED

    val isTerminal: Boolean get() = this == CLOSED

    val nextStages: Set<PipelineStage>
        get() = when (this) {
            SAVED -> setOf(PREPARING, CLOSED)
            PREPARING -> setOf(SAVED, APPLIED, CLOSED)
            APPLIED -> setOf(FOLLOW_UP, INTERVIEW, CLOSED)
            FOLLOW_UP -> setOf(INTERVIEW, OFFER, CLOSED)
            INTERVIEW -> setOf(FOLLOW_UP, OFFER, CLOSED)
            OFFER -> setOf(CLOSED)
            CLOSED -> emptySet()
        }

    fun canTransitionTo(target: PipelineStage): Boolean =
        target == this || target in nextStages

    companion object {
        /**
         * Chip order on the Pipeline tab. OFFER stays reachable in the flow
         * but has no filter chip in the row.
         */
        val chipOrder: List<PipelineStage> =
            listOf(SAVED, PREPARING, APPLIED, FOLLOW_UP, INTERVIEW, CLOSED)

        /** Tolerant parser for values read back from Room or a deep link. */
        fun fromStorage(raw: String?): PipelineStage? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

/** Follow-up reminder rules shared by the UI badges and the local worker. */
object PipelinePolicy {

    /** True when a follow-up date is due or overdue and the entry is still open. */
    fun isFollowUpDue(
        stage: PipelineStage,
        nextFollowUpAt: Long?,
        nowMillis: Long,
    ): Boolean = stage.isActive && nextFollowUpAt != null && nextFollowUpAt <= nowMillis

    /**
     * Same rule as the worker query:
     * `nextFollowUpAt <= :endOfToday AND stage NOT IN ('OFFER','CLOSED')`.
     */
    fun isReminderDue(
        stage: PipelineStage,
        nextFollowUpAt: Long?,
        endOfTodayMillis: Long,
    ): Boolean = stage.isActive && nextFollowUpAt != null && nextFollowUpAt <= endOfTodayMillis
}
