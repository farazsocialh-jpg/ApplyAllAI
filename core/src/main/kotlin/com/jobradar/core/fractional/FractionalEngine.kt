package com.jobradar.core.fractional

enum class ConflictVerdict(val label: String) {
    NO_CONFLICT("No identified conflict from available information"),
    POTENTIAL_REVIEW("Potential conflict — review required"),
    EXPLICIT_CONFLICT("Explicit restriction identified"),
}

data class FractionalEngagement(
    val id: String,
    val clientName: String,
    val weeklyHours: Double,
    val industry: String = "",
    val product: String = "",
    val exclusive: Boolean = false,
)

data class CapacitySummary(
    val budgetHours: Double,
    val bufferedCommittedHours: Double,
    val remainingHours: Double,
) {
    val overCapacity: Boolean get() = remainingHours < 0.0
}

object FractionalEngine {
    const val BUFFER_MULTIPLIER = 1.15 // Spec 5.2: 15% admin & context-switch buffer

    fun capacity(budgetHours: Double, engagements: List<FractionalEngagement>): CapacitySummary {
        val committed = engagements.sumOf { it.weeklyHours.coerceAtLeast(0.0) * BUFFER_MULTIPLIER }
        return CapacitySummary(
            budgetHours = budgetHours,
            bufferedCommittedHours = committed,
            remainingHours = budgetHours - committed,
        )
    }

    fun reviewConflict(candidate: FractionalEngagement, active: List<FractionalEngagement>): ConflictVerdict {
        if (candidate.exclusive || active.any { it.exclusive }) return ConflictVerdict.EXPLICIT_CONFLICT
        val overlap = active.any {
            candidate.industry.isNotBlank() && it.industry.equals(candidate.industry, ignoreCase = true) &&
                candidate.product.isNotBlank() && it.product.equals(candidate.product, ignoreCase = true)
        }
        return if (overlap) ConflictVerdict.POTENTIAL_REVIEW else ConflictVerdict.NO_CONFLICT
    }
}
