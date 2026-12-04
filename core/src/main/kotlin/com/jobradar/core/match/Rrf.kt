package com.jobradar.core.match

data class WeightedRanking(val weight: Double, val orderedIds: List<String>)

/**
 * RRF(d) = Sum_i w_i / (k + rank_i(d)), k = 60 (spec 1.5 step 2).
 * Ranks are 1-based; a document missing from a ranking contributes nothing.
 */
object ReciprocalRankFusion {

    const val K = 60

    fun fuse(rankings: List<WeightedRanking>, k: Int = K): List<Pair<String, Double>> {
        require(k > 0) { "k must be positive" }
        val scores = linkedMapOf<String, Double>()
        rankings.forEach { ranking ->
            ranking.orderedIds.forEachIndexed { index, id ->
                val rank = index + 1
                scores[id] = (scores[id] ?: 0.0) + ranking.weight / (k + rank).toDouble()
            }
        }
        return scores.entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .map { it.key to it.value }
    }
}
