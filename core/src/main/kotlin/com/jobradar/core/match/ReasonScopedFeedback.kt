package com.jobradar.core.match

/**
 * Deterministic, reason-scoped Rocchio-style token weight update.
 *
 * A dismissal or report carries a stated reason ("Salary", "Location", …).
 * Only the tokens tied to that reason move: positive feedback pulls the reason's
 * vocabulary toward the user's taste, negative feedback pushes it away. Every
 * other token keeps its weight, and weights are clamped to a bounded interval so
 * repeated feedback cannot run away.
 */
object ReasonScopedFeedback {

    /** Rocchio learning rate eta. */
    const val DEFAULT_LEARNING_RATE = 0.2
    const val MIN_WEIGHT = -1.0
    const val MAX_WEIGHT = 1.0

    private val TOKEN = Regex("""[a-z0-9+#-]+""")
    private val SPACE = Regex("""\s+""")

    private val REASON_VOCABULARY: Map<String, Set<String>> = mapOf(
        "role" to setOf("role", "roles", "title", "job", "position"),
        "salary" to setOf("salary", "pay", "compensation", "money", "wage"),
        "location" to setOf("location", "city", "place", "remote"),
        "employer" to setOf("employer", "company", "organisation", "organization"),
        "seniority" to setOf("seniority", "senior", "junior", "level", "grade"),
        "workmode" to setOf("work", "mode", "remote", "hybrid", "onsite", "on-site"),
        "work" to setOf("work", "mode", "remote", "hybrid", "onsite", "on-site"),
        "industry" to setOf("industry", "sector", "domain"),
        "duplicate" to setOf("duplicate", "duplicates", "dup", "repost"),
        "scamsignal" to setOf("scam", "fraud", "fake", "suspicious"),
        "expiredremoved" to setOf("expired", "removed", "closed", "stale"),
        "incorrectemployer" to setOf("employer", "company", "incorrect"),
        "incorrectdetails" to setOf("incorrect", "details", "inaccurate"),
        "other" to setOf("other"),
    )

    /** Lowercase word tokens; multi-word reasons are split the same way. */
    fun tokensOf(value: String): Set<String> =
        TOKEN.findAll(value.lowercase()).map { it.value }.toSet()

    /** Vocabulary tied to a reason, including known synonym variants. */
    fun reasonTokens(reason: String): Set<String> {
        val compact = reason.trim().lowercase().replace(SPACE, "")
        REASON_VOCABULARY[compact]?.let { return it }
        return tokensOf(reason).flatMap { token ->
            REASON_VOCABULARY[token]?.plus(token) ?: setOf(token)
        }.toSet()
    }

    /** Only these tokens are eligible for a weight update for [reason]. */
    fun scopedTokens(reason: String, tokens: Collection<String>): Set<String> {
        val vocabulary = reasonTokens(reason)
        if (vocabulary.isEmpty()) return emptySet()
        return tokens.flatMap { tokensOf(it) }.toSet().intersect(vocabulary)
    }

    /**
     * Rocchio step: w' = w +/- eta for the reason's tokens only, clamped to
     * [MIN_WEIGHT..MAX_WEIGHT]. Tokens absent from [weights] start at zero.
     */
    fun update(
        weights: Map<String, Double>,
        reason: String,
        tokens: Collection<String>,
        positive: Boolean,
        learningRate: Double = DEFAULT_LEARNING_RATE,
    ): Map<String, Double> {
        require(learningRate >= 0.0) { "learningRate must be non-negative" }
        val scoped = scopedTokens(reason, tokens)
        if (scoped.isEmpty()) return weights.toMap()
        val delta = if (positive) learningRate else -learningRate
        return weights.toMutableMap().apply {
            scoped.forEach { token ->
                val current = this[token] ?: 0.0
                this[token] = (current + delta).coerceIn(MIN_WEIGHT, MAX_WEIGHT)
            }
        }
    }

    data class Feedback(val reason: String, val tokens: Set<String>, val positive: Boolean)

    fun update(
        weights: Map<String, Double>,
        feedback: Feedback,
        learningRate: Double = DEFAULT_LEARNING_RATE,
    ): Map<String, Double> = update(weights, feedback.reason, feedback.tokens, feedback.positive, learningRate)

    /** Fold several reason-scoped steps in order. */
    fun apply(
        weights: Map<String, Double>,
        feedbacks: Collection<Feedback>,
        learningRate: Double = DEFAULT_LEARNING_RATE,
    ): Map<String, Double> = feedbacks.fold(weights.toMap()) { acc, feedback ->
        update(acc, feedback, learningRate)
    }
}
