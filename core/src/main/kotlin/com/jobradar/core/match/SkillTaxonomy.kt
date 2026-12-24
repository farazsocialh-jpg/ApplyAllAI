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
        // Cloud & infra
        listOf("Terraform", "hashicorp terraform"),
        listOf("Ansible", "ansible automation"),
        listOf("Prometheus"),
        listOf("Grafana"),
        listOf("Helm", "helm charts"),
        listOf("Istio"),
        // Data & ML
        listOf("dbt", "data build tool"),
        listOf("Airbyte"),
        listOf("Fivetran"),
        listOf("Great Expectations"),
        listOf("MLflow"),
        listOf("Weights & Biases", "wandb", "w&b"),
        listOf("Hugging Face"),
        listOf("LangChain"),
        listOf("LlamaIndex"),
        listOf("PyTorch", "torch"),
        listOf("TensorFlow"),
        listOf("scikit-learn", "sklearn"),
        listOf("Pandas"),
        listOf("NumPy"),
        listOf("Polars"),
        // Backend / languages
        listOf("Go", "golang"),
        listOf("Rust"),
        listOf("C#", "csharp", "c sharp"),
        listOf(".NET", "dotnet", "asp.net"),
        listOf("Spring Boot"),
        listOf("Node.js", "nodejs"),
        listOf("React", "reactjs", "react.js"),
        listOf("Next.js", "nextjs"),
        listOf("Vue", "vuejs", "vue.js"),
        listOf("Angular"),
        // Databases & messaging
        listOf("MongoDB", "mongo"),
        listOf("Redis"),
        listOf("Cassandra"),
        listOf("Elasticsearch"),
        listOf("RabbitMQ"),
        listOf("Pulsar"),
        listOf("ClickHouse"),
        // Observability / security
        listOf("OpenTelemetry", "otel"),
        listOf("Sentry"),
        listOf("Datadog"),
        listOf("Splunk"),
        listOf("OWASP"),
        // ML / AI concepts
        listOf("Machine Learning", "ml"),
        // Tools already in lexicon but grouped for canonicalisation
        listOf("Docker"),
        listOf("GitHub Actions"),
        listOf("GitLab CI"),
    )

    /** Terms that point at a related skill without naming it directly. */
    private val extraAliasGroups: List<Pair<String, List<String>>> = listOf(
        "Data Modelling" to listOf(
            "star schema", "snowflake schema", "star schemas", "snowflake schemas",
            "dimension tables", "fact tables",
        ),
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
        "ETL" to "Apache NiFi",
        "Data warehouse" to "Snowflake",
        // Phase A related (not synonyms)
        "Elasticsearch" to "elk",
        "Elasticsearch" to "elastic stack",
        "Istio" to "service mesh",
        "Hugging Face" to "transformers",
        // Phase A related
        "Python" to "Pandas",
        "Python" to "NumPy",
        "Python" to "scikit-learn",
        "Kubernetes" to "Helm",
        "Kubernetes" to "Istio",
        "SQL" to "dbt",
        "ETL" to "Airbyte",
        "ETL" to "Fivetran",
        "Machine Learning" to "PyTorch",
        "Machine Learning" to "TensorFlow",
        "CI/CD" to "GitHub Actions",
        "CI/CD" to "GitLab CI",
        "AWS" to "Terraform",
        "Docker" to "containerization",
        // Data warehousing: star/snowflake schemas and dimensional modelling are
        // related evidence, not a flat absence of the skill.
        "Data Warehousing" to "Data Modelling",
        "Data Warehousing" to "Snowflake",
        "Data Warehousing" to "Databricks",
        "Data Warehousing" to "BigQuery",
        "Data Warehousing" to "Redshift",
        "Data Warehousing" to "Synapse",
        "Data Quality" to "Data Analysis",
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
        // Phase A transferable
        "PyTorch" to "TensorFlow",
        "React" to "Vue",
        "React" to "Angular",
        "PostgreSQL" to "MySQL",
        "Kafka" to "RabbitMQ",
        "Airflow" to "Prefect",
        "Airflow" to "Dagster",
        "Tableau" to "Looker",
        "Power BI" to "Looker",
    )

    /** Normalised name to canonical name, built from the alias table and synonym groups. */
    private val canonicalNames: Map<String, String> = buildMap {
        for ((canonicalName, aliases) in SkillAliasTable.groups) {
            put(normalize(canonicalName), canonicalName)
            for (alias in aliases) put(normalize(alias), canonicalName)
        }
        for ((canonicalName, aliases) in extraAliasGroups) {
            put(normalize(canonicalName), canonicalName)
            for (alias in aliases) put(normalize(alias), canonicalName)
        }
        // Synonym leaders stay the canonical names for the existing groups.
        for (group in synonymGroups) {
            for (name in group) put(normalize(name), group.first())
        }
    }

    private fun normalize(value: String): String = value
        .trim()
        .lowercase()
        .replace(Regex("""\s+"""), " ")
        .trim(' ', ',', ';', ':', '-')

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

    /** Canonical name plus known aliases for one skill. */
    private val aliasGroups: Map<String, List<String>> = buildMap<String, MutableList<String>> {
        fun add(canonicalName: String, names: Collection<String>) {
            val key = canonical(canonicalName)
            val bucket = getOrPut(key) { mutableListOf() }
            if (bucket.none { it.equals(key, ignoreCase = true) }) bucket += key
            for (name in names) {
                val clean = name.trim()
                if (clean.isNotEmpty() && bucket.none { it.equals(clean, ignoreCase = true) }) bucket += clean
            }
        }
        for (group in synonymGroups) add(group.first(), group)
        for ((canonicalName, aliases) in SkillAliasTable.groups) add(canonicalName, aliases)
        for ((canonicalName, aliases) in extraAliasGroups) add(canonicalName, aliases)
    }

    /** Every name that denotes [raw]: canonical label, synonyms and aliases. */
    fun aliasNames(raw: String): List<String> {
        val canonical = canonical(raw)
        val names = LinkedHashSet<String>()
        names += canonical
        aliasGroups[canonical]?.let { names += it }
        val cleaned = raw.trim()
        if (cleaned.isNotEmpty()) names += cleaned
        return names.filter { it.isNotBlank() }.distinctBy { normalize(it) }
    }

    /**
     * True when [text] mentions [skill] with whole-word boundaries. Matching is
     * case-insensitive, alias-aware and tolerant of punctuation between words,
     * so "data quality" always matches "Data Quality" and "Data-Quality".
     */
    fun mentionedIn(text: String, skill: String): Boolean {
        if (text.isBlank() || skill.isBlank()) return false
        for (name in aliasNames(skill)) {
            val clean = name.trim()
            if (clean.isEmpty()) continue
            val tokens = Regex("""[A-Za-z0-9]+""").findAll(clean).map { it.value }.toList()
            val body = when {
                tokens.isEmpty() -> Regex.escape(clean)
                tokens.size == 1 && clean.any { !it.isLetterOrDigit() } -> Regex.escape(clean)
                else -> tokens.joinToString("[\\s\\-_/.,]+") { Regex.escape(it) }
            }
            val pattern = Regex("(?<![A-Za-z0-9])$body(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
            if (pattern.containsMatchIn(text)) return true
        }
        return false
    }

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
        for (group in synonymGroups) for (name in group) add(name to group.first())
        for ((canonicalName, aliases) in SkillAliasTable.groups) {
            add(canonicalName to canonical(canonicalName))
            for (alias in aliases) add(alias to canonical(canonicalName))
        }
        for ((canonicalName, aliases) in extraAliasGroups) {
            add(canonicalName to canonical(canonicalName))
            for (alias in aliases) add(alias to canonical(canonicalName))
        }
        for ((left, right) in relatedPairs) {
            add(left to canonical(left)); add(right to canonical(right))
        }
        for ((left, right) in transferablePairs) {
            add(left to canonical(left)); add(right to canonical(right))
        }
        for (key in SkillLexicon.canonicalMap.keys) add(key to SkillLexicon.canonical(key))
    }
        .distinctBy { normalize(it.first) }
        .sortedByDescending { it.first.length }

    private val recogniser: AhoCorasick = AhoCorasick.build(recognitionNames)

    // Exposed for invariant tests only.
    fun synonymGroupsForTest(): List<List<String>> = synonymGroups
    fun relatedPairsForTest(): List<Pair<String, String>> = relatedPairs
    fun transferablePairsForTest(): List<Pair<String, String>> = transferablePairs

    /**
     * Skills stated in a free text, in the order they appear. Only known skill
     * names are returned, so headings and employer names cannot become skills.
     */
    fun recognised(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val hits = recogniser.findWholeWords(text)
        return hits.map { it.value }.distinctBy { it.lowercase() }
    }
}
