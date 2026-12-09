package com.jobradar.core.audit

import java.util.Calendar

data class MonthIndex(val year: Int, val month: Int) : Comparable<MonthIndex> {
    val index: Int get() = year * 12 + (month - 1)
    override fun compareTo(other: MonthIndex): Int = index.compareTo(other.index)
}

data class ExperienceInterval(val start: MonthIndex, val end: MonthIndex)

data class ExperienceGap(val start: MonthIndex, val end: MonthIndex, val months: Int)

data class ExperienceSummary(
    val totalMonths: Int,
    val mergedIntervals: List<ExperienceInterval>,
    val gaps: List<ExperienceGap>,
)

object ExperienceMath {

    private val YM = Regex("""(\d{4})-(\d{2})""")

    fun parseYm(value: String?): MonthIndex? {
        if (value.isNullOrBlank()) return null
        val match = YM.find(value.trim()) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        if (month !in 1..12) return null
        return MonthIndex(year, month)
    }

    fun parseInterval(startYm: String, endYm: String?): ExperienceInterval? {
        val start = parseYm(startYm) ?: return null
        val end = if (endYm.isNullOrBlank()) MonthIndex(Calendar.getInstance().get(Calendar.YEAR), Calendar.getInstance().get(Calendar.MONTH) + 1) else parseYm(endYm)
        if (end == null || end < start) return null
        return ExperienceInterval(start, end)
    }

    fun merge(intervals: List<ExperienceInterval>): List<ExperienceInterval> {
        if (intervals.isEmpty()) return emptyList()
        val sorted = intervals.sortedBy { it.start.index }
        val merged = mutableListOf<ExperienceInterval>()
        var current = sorted.first()
        for (next in sorted.drop(1)) {
            if (next.start.index <= current.end.index + 1) {
                current = ExperienceInterval(current.start, maxOf(current.end, next.end))
            } else {
                merged += current
                current = next
            }
        }
        merged += current
        return merged
    }

    fun totalMonths(intervals: List<ExperienceInterval>): Int =
        merge(intervals).sumOf { it.end.index - it.start.index + 1 }

    /**
     * Informational chronology context only. Long gaps are surfaced to the user
     * but must never be turned into a CHRONOLOGY_GAP penalty or score deduction.
     */
    fun gaps(intervals: List<ExperienceInterval>, thresholdMonths: Int = 6): List<ExperienceGap> {
        val merged = merge(intervals)
        val result = mutableListOf<ExperienceGap>()
        for (i in 0 until merged.size - 1) {
            val gapMonths = merged[i + 1].start.index - merged[i].end.index - 1
            if (gapMonths > thresholdMonths) {
                result += ExperienceGap(merged[i].end, merged[i + 1].start, gapMonths)
            }
        }
        return result
    }

    fun summarize(intervals: List<ExperienceInterval>): ExperienceSummary {
        val merged = merge(intervals)
        return ExperienceSummary(
            totalMonths = merged.sumOf { it.end.index - it.start.index + 1 },
            mergedIntervals = merged,
            gaps = gaps(intervals),
        )
    }

    private fun maxOf(a: MonthIndex, b: MonthIndex): MonthIndex = if (a >= b) a else b
}