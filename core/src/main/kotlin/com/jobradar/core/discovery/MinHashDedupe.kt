package com.jobradar.core.discovery

import kotlin.math.min

/** A listing as the deduplicator sees it. */
data class JobDocument(
    val id: String,
    val title: String,
    val employer: String,
    val location: String,
    val description: String,
)

data class DuplicateCluster(val canonicalId: String, val memberIds: List<String>, val similarities: Map<String, Double>)

/**
 * Spec 1.3: 5-shingle MinHash, 128 permutations, b=16 bands, r=8 rows,
 * candidate pairs from band collisions, Jaccard verification before clustering.
 *
 * Shingles are hashed to 32-bit ints so the universal hash functions stay inside
 * `Long` arithmetic (a, x < 2^31-1 => product < 2^62).
 */
object MinHash {

    const val SHINGLE_SIZE = 5
    const val PERMUTATIONS = 128
    const val BANDS = 16
    const val ROWS = PERMUTATIONS / BANDS

    private const val PRIME = 2147483647 // 2^31 - 1
    private const val SEED = 0x5EED5EEDL

    /** Number of non-negative English boilerplate tokens that are dropped before shingling. */
    private val BOILERPLATE = setOf(
        "the", "a", "an", "and", "or", "of", "to", "in", "for", "with", "on", "at", "by",
        "is", "are", "be", "as", "we", "you", "our", "your", "this", "that", "job", "role",
    )

    /** EEO / footer segments that must never create shingles or duplicate matches. */
    private val FOOTER_MARKERS = listOf(
        "equal opportunity", "eeo", "eoe", "all qualified applicants", "privacy policy",
        "apply now", "reasonable accommodation", "background check", "no agencies",
        "sponsorship is not available", "we are an equal", "veteran status",
    )

    /** Strip EEO / footer boilerplate sentence by sentence before hashing. */
    fun stripBoilerplate(text: String): String =
        text.split(Regex("""(?<=[.!?;])\s+|\n+"""))
            .filterNot { segment ->
                FOOTER_MARKERS.any { marker -> segment.contains(marker, ignoreCase = true) }
            }
            .joinToString("\n")
            .ifBlank { text }

    fun tokens(text: String): List<String> =
        text.lowercase()
            .split(Regex("""[^a-z0-9+.#]+"""))
            .filter { it.isNotBlank() && it !in BOILERPLATE }

    fun shingles(text: String, size: Int = SHINGLE_SIZE): Set<Int> {
        val tokens = tokens(stripBoilerplate(text))
        if (tokens.isEmpty()) return emptySet()
        if (tokens.size < size) return setOf(stableHash(tokens.joinToString(" ")))
        return tokens.windowed(size).map { window -> stableHash(window.joinToString(" ")) }.toSet()
    }

    /** FNV-1a 32-bit: stable across processes, unlike String.hashCode on non-JVM platforms. */
    fun stableHash(value: String): Int {
        var hash = -0x7ee3623b // 2166136261
        value.forEach { char ->
            hash = hash xor char.code
            hash *= 16777619
        }
        return hash and 0x7fffffff
    }

    private val permutationA: IntArray = IntArray(PERMUTATIONS)
    private val permutationB: IntArray = IntArray(PERMUTATIONS)

    init {
        var state = SEED
        fun next(): Int {
            // xorshift64* => deterministic permutations for every device.
            state = state xor (state ushr 12)
            state = state xor (state shl 25)
            state = state xor (state ushr 27)
            val value = (state * 2685821657736338717L) ushr 33
            return (value % (PRIME - 2) + 1).toInt()
        }
        for (i in 0 until PERMUTATIONS) {
            permutationA[i] = next()
            permutationB[i] = next()
        }
    }

    fun signature(shingles: Set<Int>): IntArray {
        if (shingles.isEmpty()) return IntArray(PERMUTATIONS) { PRIME }
        val signature = IntArray(PERMUTATIONS) { PRIME }
        shingles.forEach { shingle ->
            val x = shingle.toLong()
            for (i in 0 until PERMUTATIONS) {
                val value = ((permutationA[i].toLong() * x + permutationB[i]) % PRIME).toInt()
                if (value < signature[i]) signature[i] = value
            }
        }
        return signature
    }

    /** Fraction of the 16 bands that are identical — the MinHash Jaccard estimate. */
    fun estimatedJaccard(a: IntArray, b: IntArray): Double {
        var matches = 0
        for (band in 0 until BANDS) {
            val start = band * ROWS
            var same = true
            for (row in 0 until ROWS) {
                if (a[start + row] != b[start + row]) {
                    same = false
                    break
                }
            }
            if (same) matches++
        }
        return matches.toDouble() / BANDS
    }

    fun jaccard(a: Set<Int>, b: Set<Int>): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        val intersection = a.count { it in b }
        val union = a.size + b.size - intersection
        return if (union == 0) 0.0 else intersection.toDouble() / union
    }

    fun bandKeys(signature: IntArray): List<Long> = (0 until BANDS).map { band ->
        var key = 0L
        for (row in 0 until ROWS) {
            key = key * 31 + signature[band * ROWS + row]
        }
        key
    }
}

object DuplicateDetector {

    const val DEFAULT_THRESHOLD = 0.7

    fun clusters(
        documents: List<JobDocument>,
        threshold: Double = DEFAULT_THRESHOLD,
    ): List<DuplicateCluster> {
        if (documents.size < 2) return emptyList()

        // Spec 1.3 hashes the description (description_hash); title formatting such as
        // "(m/f/d)" must not prevent an otherwise identical listing from clustering.
        val shingleSets = documents.map { MinHash.shingles(it.description) }
        val signatures = shingleSets.map { MinHash.signature(it) }

        // Bucket candidate pairs by identical band keys.
        val buckets = HashMap<Long, MutableList<Int>>()
        signatures.forEachIndexed { index, signature ->
            if (shingleSets[index].isEmpty()) return@forEachIndexed // never bucket empty descriptions
            MinHash.bandKeys(signature).forEach { key ->
                buckets.getOrPut(key) { mutableListOf() }.add(index)
            }
        }

        val candidates = sortedSetOf(
            compareBy<Pair<Int, Int>>({ it.first }, { it.second }),
        )
        buckets.values.forEach { members ->
            for (i in members.indices) {
                for (j in i + 1 until members.size) {
                    val left = min(members[i], members[j])
                    val right = maxOf(members[i], members[j])
                    candidates.add(left to right)
                }
            }
        }

        // Union-find over Jaccard-verified pairs.
        val parent = IntArray(documents.size) { it }
        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) root = parent[root]
            return root
        }
        val verified = linkedMapOf<Pair<Int, Int>, Double>()
        candidates.forEach { (left, right) ->
            val estimate = MinHash.estimatedJaccard(signatures[left], signatures[right])
            if (estimate < threshold * 0.5) return@forEach
            val exact = MinHash.jaccard(shingleSets[left], shingleSets[right])
            if (exact >= threshold &&
                documents[left].employer.equals(documents[right].employer, ignoreCase = true)
            ) {
                verified[left to right] = exact
                val rootLeft = find(left)
                val rootRight = find(right)
                if (rootLeft != rootRight) parent[rootRight] = rootLeft
            }
        }

        val groups = linkedMapOf<Int, MutableList<Int>>()
        documents.indices.forEach { index -> groups.getOrPut(find(index)) { mutableListOf() }.add(index) }

        return groups.values
            .filter { it.size > 1 }
            .map { members ->
                val canonical = members.minBy { documents[it].id }
                val similarities = linkedMapOf<String, Double>()
                members.filter { it != canonical }.forEach { member ->
                    val pair = min(canonical, member) to maxOf(canonical, member)
                    similarities[documents[member].id] = verified[pair] ?: 0.0
                }
                DuplicateCluster(
                    canonicalId = documents[canonical].id,
                    memberIds = members.map { documents[it].id },
                    similarities = similarities,
                )
            }
    }
}
