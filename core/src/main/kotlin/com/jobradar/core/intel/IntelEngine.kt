package com.jobradar.core.intel

data class SalaryQuantiles(
    val sampleSize: Int,
    val p25: Int,
    val p50: Int,
    val p75: Int,
)

data class SkillRoiResult(
    val skill: String,
    val unlockedJobs: Int,
    val deltaMedianSalary: Int,
)

data class FunnelCounts(
    val applied: Int,
    val screening: Int,
    val interview: Int,
    val offer: Int,
)

object IntelEngine {
    fun quantiles(salaries: List<Int>): SalaryQuantiles {
        val sorted = salaries.filter { it > 0 }.sorted()
        if (sorted.isEmpty()) return SalaryQuantiles(0, 0, 0, 0)
        fun q(p: Double): Int {
            val idx = (p * (sorted.size - 1)).toInt().coerceIn(0, sorted.lastIndex)
            return sorted[idx]
        }
        return SalaryQuantiles(sorted.size, q(0.25), q(0.50), q(0.75))
    }

    fun skillRoi(
        ownedSkills: Set<String>,
        jobSkillsAndSalaries: List<Pair<Set<String>, Int?>>,
        candidateSkill: String,
    ): SkillRoiResult {
        val owned = ownedSkills.map { it.lowercase() }.toSet()
        val target = candidateSkill.trim().lowercase()
        val baseSals = jobSkillsAndSalaries.mapNotNull { (req, sal) ->
            if (req.map { it.lowercase() }.toSet().subtract(owned).isEmpty()) sal else null
        }
        var unlocked = 0
        val newSals = baseSals.toMutableList()
        jobSkillsAndSalaries.forEach { (req, sal) ->
            val lower = req.map { it.lowercase() }.toSet()
            if (target in lower && (lower - target - owned).isEmpty()) {
                unlocked += 1
                if (sal != null) newSals += sal
            }
        }
        val delta = quantiles(newSals).p50 - quantiles(baseSals).p50
        return SkillRoiResult(candidateSkill, unlocked, delta)
    }
}
