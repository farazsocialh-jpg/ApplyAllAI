package com.jobradar.core.match

import com.jobradar.core.jobs.SkillLexicon

/**
 * How a candidate skill relates to a stated requirement.
 *
 * Only [EXACT] and [SYNONYM] count as meeting a mandatory requirement. A
 * related skill or a transferable skill gives partial credit in the score but
 * never closes a mandatory gap. That keeps `Spark` from claiming `PySpark`.
 */
enum class SkillLink(val weight: Double) {
    EXACT(1.0),
    SYNONYM(1.0),
    RELATED(0.5),
    TRANSFERABLE(0.3),
    INFERRED(0.5),
    NONE(0.0),
    ;

    /** True when the link fully meets a mandatory requirement. */
    val satisfiesMandatory: Boolean get() = weight >= 1.0

    val isMatch: Boolean get() = weight > 0.0

    // INFERRED never closes a mandatory requirement.
    // (satisfiesMandatory already false because weight 0.5 < 1.0)
}

/** One requirement matched against the best candidate skill. */
data class SkillMatch(
    val requirement: String,
    val candidate: String,
    val link: SkillLink,
)

/**
 * Deterministic skill relationships: exact name, synonym, related skill and
 * transferable skill.
 *
 * The table is data, not a model. Every link has a fixed weight, so the same
 * input always produces the same result and a test can pin it down.
 */
object SkillTaxonomy {

    /** Names that denote the same skill. First entry is the canonical name. */
    private val synonymGroups: List<List<String>> = listOf(
        listOf("PostgreSQL", "postgres", "psql"),
        listOf("Spark", "apache spark"),
        listOf("PySpark", "spark python"),
        listOf("Apache Airflow", "airflow"),
        listOf("BigQuery", "google bigquery", "gcp bigquery"),
        listOf("Power BI", "powerbi"),
        listOf("Kubernetes", "k8s"),
        listOf("CI/CD", "cicd", "continuous integration"),
        listOf("JavaScript", "js"),
        listOf("TypeScript", "ts"),
        listOf("GCP", "google cloud platform"),
        listOf("AWS", "amazon web services"),
        listOf("Azure", "microsoft azure"),
        listOf("Microsoft Fabric", "fabric"),
        listOf("Apache NiFi", "nifi"),
        listOf("Apache Kafka", "kafka"),
    )

    /**
     * Skills from the same family. A candidate with one shows some of the
     * knowledge the other needs, so the requirement gets half credit.
     */
    private val relatedPairs: List<Pair<String, String>> = listOf(
        "SQL" to "PostgreSQL",
        "SQL" to "MySQL",
        "SQL" to "BigQuery",
        "SQL" to "Snowflake",
        "SQL" to "Redshift",
        "Python" to "PySpark",
        "Docker" to "Kubernetes",
        "ETL" to "dbt",
        "ETL" to "Apache NiFi",
        "Data warehouse" to "Snowflake",
    )

    /**
     * Different tools or labels that solve the same problem with a different
     * implementation. The user can learn it quickly, but the skill is not held.
     */
    private val transferablePairs: List<Pair<String, String>> = listOf(
        "Spark" to "PySpark",
        "Apache Airflow" to "orchestration",
        "dbt" to "ETL",
        "Apache Kafka" to "event streaming",
        "Kubernetes" to "container orchestration",
        "Tableau" to "Power BI",
        "Looker" to "Power BI",
    )

    /** Normalised name to canonical name, built from the synonym groups. */
    private val canonicalNames: Map<String, String> = buildMap {
        for (group in synonymGroups) {
            for (name in group) put(normalize(name), group.first())
        }
    }

    private fun normalize(value: String): String = value
        .trim()
        .lowercase()
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '.', ',', ';', ':', '-')

    private val relatedIndex: Map<String, Set<String>> = buildIndex(relatedPairs)
    private val transferableIndex: Map<String, Set<String>> = buildIndex(transferablePairs)

    private fun buildIndex(pairs: List<Pair<String, String>>): Map<String, Set<String>> {
        val map = mutableMapOf<String, MutableSet<String>>()
        for ((left, right) in pairs) {
            val a = canonical(left)
            val b = canonical(right)
            map.getOrPut(a) { mutableSetOf() } += b
            map.getOrPut(b) { mutableSetOf() } += a
        }
        return map
    }

    /** Canonical label for a skill name; unknown names are returned clean. */
    fun canonical(raw: String): String {
        val cleaned = raw.trim().replace(Regex("""\s+"""), " ")
        val known = canonicalNames[normalize(cleaned)]
        if (known != null) return known
        return SkillLexicon.canonical(cleaned)
    }

    private fun groupOf(name: String): String? = canonicalNames[normalize(name)]

    /** Weight of the best link from [candidate] to [requirement]. */
    fun link(requirement: String, candidate: String): SkillLink {
        val req = canonical(requirement)
        val cand = canonical(candidate)
        if (req.equals(cand, ignoreCase = true)) {
            // Same canonical skill: exact only when the words also agree.
            return if (normalize(requirement) == normalize(candidate)) SkillLink.EXACT
            else SkillLink.SYNONYM
        }
        val reqGroup = groupOf(requirement)
        val candGroup = groupOf(candidate)
        if (reqGroup != null && reqGroup == candGroup) return SkillLink.SYNONYM
        if (cand in (relatedIndex[req] ?: emptySet())) return SkillLink.RELATED
        if (cand in (transferableIndex[req] ?: emptySet())) return SkillLink.TRANSFERABLE
        return SkillLink.NONE
    }

    /** All known names, longest first, for whole-word recognition in text. */
    private val recognitionNames: List<Pair<String, String>> = buildList {
        for (group in synonymGroups) for (name in group) add(name)
        for ((left, right) in relatedPairs) {
            add(left); add(right)
        }
        for ((left, right) in transferablePairs) {
            add(left); add(right)
        }
        for (key in SkillLexicon.canonicalMap.keys) add(key)
    }
        .distinctBy { normalize(it) }
        .sortedByDescending { it.length }
        .map { it to canonical(it) }

    /**
     * Skills stated in a free text, in the order they appear. Only known skill
     * names are returned, so headings and employer names cannot become skills.
     */
    fun recognised(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val lower = text.lowercase()
        val found = mutableListOf<Pair<Int, String>>()
        for ((name, canonicalName) in recognitionNames) {
            val needle = name.lowercase()
            var from = 0
            while (true) {
                val index = lower.indexOf(needle, from)
                if (index < 0) break
                val before = if (index == 0) ' ' else lower[index - 1]
                val afterIndex = index + needle.length
                val after = if (afterIndex >= lower.length) ' ' else lower[afterIndex]
                if (!before.isLetterOrDigit() && !after.isLetterOrDigit()) {
                    found += index to canonicalName
                    break
                }
                from = index + 1
            }
        }
        return found.sortedBy { it.first }.map { it.second }.distinctBy { it.lowercase() }
    }
}
