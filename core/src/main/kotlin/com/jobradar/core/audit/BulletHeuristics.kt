package com.jobradar.core.audit

import kotlin.math.max

/**
 * Deterministic, explainable bullet checks. Everything here is a simple rule the
 * user can see and disagree with — no model, no hidden scoring.
 */
object BulletHeuristics {

    const val MAX_BULLET_WORDS = 35

    private val NUMBER = Regex("""\d""")

    private val SCOPE = Regex(
        """\b(team|teams|stakeholders?|cross[- ]functional|company[- ]wide|org(anization)?|department|managers?|directors?|mentor\w*|customers?|users?|clients?|partners?)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val PASSIVE = Regex(
        """\b(was|were|been|being|is|are)\s+(\w+ed|done|made|built|written|given|taken|led|driven|run)\b""",
        RegexOption.IGNORE_CASE,
    )

    val CLICHES: List<String> = listOf(
        "responsible for", "assisted with", "helped with", "worked on", "duties included",
        "team player", "results-driven", "detail-oriented", "hard-working", "go-getter",
        "synergy", "utilized", "leverage", "dynamic environment", "passionate about",
    )

    val ACTION_VERBS: Set<String> = setOf(
        "led", "built", "shipped", "designed", "launched", "reduced", "increased", "improved",
        "delivered", "owned", "drove", "migrated", "automated", "negotiated", "mentored",
        "scaled", "cut", "analysed", "analyzed", "implemented", "created", "managed",
        "architected", "streamlined", "grew", "consolidated", "rewrote", "introduced",
        "coordinated", "hired", "coached", "audited", "forecast", "rebuilt", "unblocked",
    )

    fun isQuantified(bullet: String): Boolean = NUMBER.containsMatchIn(bullet)

    fun mentionsScopeOrStakeholders(bullet: String): Boolean = SCOPE.containsMatchIn(bullet)

    fun isPassiveVoice(bullet: String): Boolean = PASSIVE.containsMatchIn(bullet)

    fun clicheMatches(bullet: String): List<String> = CLICHES.filter { cliche ->
        Regex("""\b${Regex.escape(cliche)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(bullet)
    }

    fun startsWithActionVerb(bullet: String): Boolean {
        val first = bullet.trim().split(Regex("""\s+""")).firstOrNull() ?: return false
        return first.lowercase().trim(',', '.', ':', ';', '-', '•') in ACTION_VERBS
    }

    fun wordCount(bullet: String): Int =
        bullet.trim().split(Regex("""\s+""")).count { it.isNotBlank() }

    fun isOverlong(bullet: String): Boolean = wordCount(bullet) > MAX_BULLET_WORDS
}

data class BulletAnalysis(
    val totalBullets: Int,
    val quantified: Int,
    val scopeWithoutMetric: Int,
    val passiveVoice: Int,
    val cliches: Int,
    val missingActionVerb: Int,
    val overlong: Int,
    val clicheExamples: List<String>,
) {
    fun impact(): ImpactSignals =
        ImpactSignals(totalBullets, quantified, scopeWithoutMetric)

    fun language(): LanguageSignals =
        LanguageSignals(totalBullets, passiveVoice, cliches, missingActionVerb, overlong)
}

fun analyseBullets(bullets: List<String>): BulletAnalysis {
    val cleaned = bullets.map { it.trim() }.filter { it.isNotEmpty() }
    var quantified = 0
    var scopeWithoutMetric = 0
    var passive = 0
    var cliches = 0
    var missingVerb = 0
    var overlong = 0
    val examples = linkedSetOf<String>()

    cleaned.forEach { bullet ->
        val hasNumber = BulletHeuristics.isQuantified(bullet)
        if (hasNumber) quantified++
        if (!hasNumber && BulletHeuristics.mentionsScopeOrStakeholders(bullet)) scopeWithoutMetric++
        if (BulletHeuristics.isPassiveVoice(bullet)) passive++
        val matches = BulletHeuristics.clicheMatches(bullet)
        if (matches.isNotEmpty()) {
            cliches++
            examples.addAll(matches.take(3))
        }
        if (!BulletHeuristics.startsWithActionVerb(bullet)) missingVerb++
        if (BulletHeuristics.isOverlong(bullet)) overlong++
    }

    return BulletAnalysis(
        totalBullets = max(0, cleaned.size),
        quantified = quantified,
        scopeWithoutMetric = scopeWithoutMetric,
        passiveVoice = passive,
        cliches = cliches,
        missingActionVerb = missingVerb,
        overlong = overlong,
        clicheExamples = examples.take(6),
    )
}
