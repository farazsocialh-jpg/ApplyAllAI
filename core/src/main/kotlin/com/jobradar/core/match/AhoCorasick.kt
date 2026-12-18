package com.jobradar.core.match

/**
 * Deterministic multi-pattern matcher built once from a fixed dictionary.
 *
 * Used by [SkillTaxonomy.recognised] so recognition stays O(text length +
 * matches) as the skill dictionary grows, instead of O(patterns x text).
 *
 * Matching is case-insensitive. Callers enforce whole-word boundaries after
 * each hit so "SQL" is not reported inside "PostgreSQL".
 *
 * When several patterns end at the same character, the longest is preferred.
 * Output is ordered by first appearance in the text.
 */
internal class AhoCorasick private constructor(
    private val root: Node,
) {
    data class Hit(
        /** Inclusive start index in the original (lowercased) text. */
        val start: Int,
        /** Exclusive end index. */
        val end: Int,
        /** Payload attached when the pattern was inserted (canonical skill). */
        val value: String,
        /** Pattern length; used to prefer the longest match at a position. */
        val length: Int,
    )

    private class Node {
        val next = HashMap<Char, Node>(4)
        var fail: Node? = null
        /** Patterns that end at this node: (length, value). Longer first. */
        val outputs = ArrayList<Pair<Int, String>>(0)
    }

    /**
     * Scan [text] (already lowercased) and return every pattern occurrence.
     * Does not apply word-boundary rules; the caller does.
     */
    fun findAll(text: String): List<Hit> {
        if (text.isEmpty()) return emptyList()
        val hits = ArrayList<Hit>()
        var node = root
        for (i in text.indices) {
            val c = text[i]
            while (node !== root && c !in node.next) {
                node = node.fail ?: root
            }
            node = node.next[c] ?: root
            for ((len, value) in node.outputs) {
                val start = i - len + 1
                if (start >= 0) hits += Hit(start, i + 1, value, len)
            }
        }
        return hits
    }

    /**
     * Whole-word hits only, longest match wins on overlap, ordered by start.
     *
     * Boundary rule matches the previous linear scanner: the character before
     * the match and the character after must both be non-letter, non-digit
     * (or the string edge).
     */
    fun findWholeWords(text: String): List<Hit> {
        if (text.isEmpty()) return emptyList()
        val lower = text.lowercase()
        val raw = findAll(lower)
        if (raw.isEmpty()) return emptyList()

        fun isBoundary(index: Int): Boolean {
            if (index < 0 || index >= lower.length) return true
            return !lower[index].isLetterOrDigit()
        }

        val valid = raw.filter { hit ->
            isBoundary(hit.start - 1) && isBoundary(hit.end)
        }
        if (valid.isEmpty()) return emptyList()

        // Prefer longer matches; then earlier start. Greedy non-overlapping.
        val ordered = valid.sortedWith(
            compareBy<Hit> { it.start }.thenByDescending { it.length },
        )
        val accepted = ArrayList<Hit>()
        var lastEnd = -1
        for (hit in ordered) {
            if (hit.start >= lastEnd) {
                accepted += hit
                lastEnd = hit.end
            }
        }
        return accepted
    }

    companion object {
        /**
         * Build an automaton from (pattern, value) pairs.
         * Patterns are matched case-insensitively; empty patterns are ignored.
         * When the same lowercased pattern maps to several values, the first
         * wins (dictionary order is the caller's responsibility).
         */
        fun build(patterns: List<Pair<String, String>>): AhoCorasick {
            val root = Node()
            for ((pattern, value) in patterns) {
                val p = pattern.lowercase().trim()
                if (p.isEmpty()) continue
                var node = root
                for (c in p) {
                    node = node.next.getOrPut(c) { Node() }
                }
                // Keep longest-first within a node for stable preference.
                val entry = p.length to value
                if (node.outputs.none { it.first == entry.first }) {
                    node.outputs += entry
                    node.outputs.sortByDescending { it.first }
                }
            }
            buildFailureLinks(root)
            return AhoCorasick(root)
        }

        private fun buildFailureLinks(root: Node) {
            val queue = ArrayDeque<Node>()
            for (child in root.next.values) {
                child.fail = root
                queue.add(child)
            }
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                for ((c, child) in current.next) {
                    queue.add(child)
                    var f = current.fail
                    while (f != null && c !in f.next) {
                        f = f.fail
                    }
                    child.fail = f?.next?.get(c) ?: root
                    if (child.fail === child) child.fail = root
                    // Inherit outputs so a match reports every suffix pattern.
                    val failOutputs = child.fail?.outputs
                    if (!failOutputs.isNullOrEmpty()) {
                        for (o in failOutputs) {
                            if (child.outputs.none { it.first == o.first && it.second == o.second }) {
                                child.outputs += o
                            }
                        }
                        child.outputs.sortByDescending { it.first }
                    }
                }
            }
        }
    }
}
