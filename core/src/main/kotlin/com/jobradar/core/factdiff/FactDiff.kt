package com.jobradar.core.factdiff

/** The kinds of claims the guard treats as facts that must be entailed. */
enum class ClaimKind(val label: String) {
    NUMBER("number or metric"),
    DATE("date"),
    TOOL("tool"),
    PROPER_NOUN("proper noun"),
    CAUSAL("causal claim"),
}

data class ExtractedClaim(val value: String, val normalized: String, val kind: ClaimKind)

data class AcceptedClaim(val value: String, val kind: ClaimKind, val evidence: String)

data class RejectedClaim(val value: String, val kind: ClaimKind, val reason: String)

data class ClarificationQuestion(val id: String, val claim: String, val question: String)

data class FactDiffResult(
    val accepted: List<AcceptedClaim>,
    val rejected: List<RejectedClaim>,
    val questions: List<ClarificationQuestion>,
) {
    /** True when every claim in the proposal is entailed by the supplied evidence. */
    val supported: Boolean get() = rejected.isEmpty()
}

/**
 * Patched spec 1.2 Fact-Diff.
 *
 * Stage (a) is a cheap entity/token diff over proper nouns, employers, titles,
 * dates, numbers, currencies, tools and certificates. Stage (b) checks every
 * number, date, tool and causal claim against the specific source bullet and the
 * user's Fix Queue answer that is offered as evidence, so a rewrite can never add
 * a metric or a causal link that the source does not state.
 */
object ClaimExtractor {

    private val DATE = Regex(
        """\b(?:q[1-4]\s?\d{4}|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\.?\s?\d{4}|\d{4}|\d{1,2}/\d{4}|\d{1,2}/\d{1,2}/\d{2,4})\b""",
        RegexOption.IGNORE_CASE,
    )

    private val NUMBER = Regex(
        """(?<![\w.])(?:[€$£]\s?)?\d[\d,]*(?:\.\d+)?\s?(?:%|percent|x|k|m|bn|ms|s|h|hrs?|hours?|days?|weeks?|months?|years?)?(?![\w])""",
        RegexOption.IGNORE_CASE,
    )

    /** Dots are kept out so sentence punctuation cannot become part of a name. */
    private val TOKEN = Regex("""[A-Za-z][A-Za-z0-9+#-]*""")

    private val CAUSAL = Regex(
        """\b(because|as a result|resulting in|resulted in|led to|due to|so that|therefore|which drove|driving)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val SENTENCE_BREAK = Regex("""(?<=[.!?;])\s+""")

    /** Capitalised sentence openings and verbs are not proper nouns. */
    private val NOT_PROPER = setOf(
        "i", "i'm", "i've", "the", "a", "an", "and", "but", "or", "for", "with", "without",
        "in", "on", "at", "by", "to", "from", "my", "we", "our", "you", "your", "this", "that",
        "these", "those", "as", "of", "is", "are", "was", "were", "be", "been", "after", "before",
        "across", "over", "under", "into", "through", "while", "when", "where", "which", "who",
        "how", "own", "owned", "owning", "led", "lead", "leading", "built", "build", "shipped",
        "ship", "designed", "design", "launched", "launch", "reduced", "reduce", "increased",
        "increase", "improved", "improve", "delivered", "deliver", "drove", "drive", "migrated",
        "migrate", "automated", "automate", "negotiated", "negotiate", "mentored", "mentor",
        "scaled", "scale", "cut", "analysed", "analyzed", "analyse", "analyze", "implemented",
        "implement", "created", "create", "managed", "manage", "architected", "architect",
        "streamlined", "streamline", "grew", "grow", "consolidated", "consolidate", "rewrote",
        "rewrite", "introduced", "introduce", "coordinated", "coordinate", "hired", "hire",
        "coached", "coach", "audited", "audit", "forecast", "rebuilt", "rebuild", "unblocked",
        "unblock", "helped", "help", "worked", "work", "responsible", "partnered", "partner",
        "collaborated", "collaborate", "established", "establish", "supported", "support",
        "section", "experience", "education", "skills", "summary", "profile", "employer", "role",
        "current", "previous", "present", "recently", "today", "those", "there",
    )

    private val TOOLS = setOf(
        "kotlin", "java", "go", "golang", "typescript", "javascript", "python", "rust", "swift",
        "react", "android", "ios", "postgresql", "postgres", "mysql", "kubernetes", "docker",
        "terraform", "kafka", "aws", "gcp", "azure", "graphql", "rest", "redis", "spark",
        "iceberg", "pandas", "figma", "snowflake", "dbt", "airflow", "jenkins", "git", "linux",
        "sql", "nosql", "node", "nodejs", "spring", "django", "flask", "grpc", "kinesis",
        "datadog", "grafana", "prometheus", "temporal", "rabbitmq", "s3", "ecs", "eks", "helm",
        "ansible", "openapi", "swagger", "jira", "confluence",
    )

    private val CACHE = java.util.concurrent.ConcurrentHashMap<String, List<ExtractedClaim>>()

    fun normalize(value: String): String = value
        .lowercase()
        .replace("percent", "%")
        .replace(Regex("""\s+"""), "")
        .trim(',', '.', ':', ';')

    fun sentences(text: String): List<String> =
        text.split(SENTENCE_BREAK).map { it.trim() }.filter { it.isNotEmpty() }

    fun hasCausalConnector(text: String): Boolean = CAUSAL.containsMatchIn(text)

    fun causalConnector(text: String): String? =
        CAUSAL.find(text)?.value?.lowercase()

    /** Extract every claim in [text], deduplicated by kind + normalised value. */
    fun claims(text: String): List<ExtractedClaim> {
        if (text.isBlank()) return emptyList()
        CACHE[text]?.let { return it }

        val claims = mutableListOf<ExtractedClaim>()
        val ranges = mutableListOf<IntRange>()

        DATE.findAll(text).forEach { match ->
            claims += ExtractedClaim(match.value.trim(), normalize(match.value), ClaimKind.DATE)
            ranges += match.range
        }

        NUMBER.findAll(text).forEach { match ->
            val overlapsDate = ranges.any { range -> match.range.first in range }
            if (overlapsDate) return@forEach
            claims += ExtractedClaim(match.value.trim(), normalize(match.value), ClaimKind.NUMBER)
            ranges += match.range
        }

        TOKEN.findAll(text).forEach { match ->
            val token = match.value
            val lower = token.lowercase()
            when {
                token.length < 2 -> Unit
                lower in TOOLS -> {
                    if (!claims.any { it.kind == ClaimKind.TOOL && it.normalized == lower }) {
                        claims += ExtractedClaim(token, lower, ClaimKind.TOOL)
                    }
                }
                token.first().isUpperCase() && lower !in NOT_PROPER -> {
                    if (!claims.any { it.kind == ClaimKind.PROPER_NOUN && it.normalized == lower }) {
                        claims += ExtractedClaim(token, lower, ClaimKind.PROPER_NOUN)
                    }
                }
            }
        }

        val result = claims.distinctBy { claim -> claim.kind to claim.normalized }
        CACHE[text] = result
        return result
    }

    /** Entities (numbers, dates, tools, proper nouns) used inside one sentence. */
    fun sentenceEntities(sentence: String): Set<Pair<ClaimKind, String>> =
        claims(sentence)
            .filter { claim ->
                claim.kind == ClaimKind.NUMBER || claim.kind == ClaimKind.DATE ||
                    claim.kind == ClaimKind.TOOL || claim.kind == ClaimKind.PROPER_NOUN
            }
            .map { claim -> claim.kind to claim.normalized }
            .toSet()
}

object FactDiffGuard {

    /**
     * Two-stage verification of [proposal] against [sourceBullets], the user's
     * Fix Queue [answers] and any confirmed [extraEvidence] (skills, target role).
     */
    fun verify(
        proposal: String,
        sourceBullets: List<String>,
        answers: List<String> = emptyList(),
        extraEvidence: List<String> = emptyList(),
    ): FactDiffResult {
        val evidence = (sourceBullets + answers + extraEvidence)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val evidenceClaims = evidence.flatMap { ClaimExtractor.claims(it) }
        val evidenceIndex = evidenceClaims.associateBy { claim -> claim.kind to claim.normalized }
        val proposalText = proposal.trim()

        val accepted = mutableListOf<AcceptedClaim>()
        val rejected = mutableListOf<RejectedClaim>()
        val questions = mutableListOf<ClarificationQuestion>()

        fun reject(claim: ExtractedClaim, reason: String) {
            if (rejected.any { it.kind == claim.kind && it.value == claim.value }) return
            rejected += RejectedClaim(claim.value, claim.kind, reason)
            questions += ClarificationQuestion(
                id = "q-${claim.kind.name.lowercase()}-${questions.size}",
                claim = claim.value,
                question = "Where is the source for \"${claim.value}\" (${claim.kind.label})? " +
                    "Add it to your profile or answer the fix question before it can go into the CV.",
            )
        }

        // Stage (a): fast entity diff — every proposal entity must exist in the evidence.
        ClaimExtractor.claims(proposalText).forEach { claim ->
            val key = claim.kind to claim.normalized
            if (evidenceIndex.containsKey(key)) {
                accepted += AcceptedClaim(claim.value, claim.kind, "source")
            } else {
                reject(claim, "Not found in the source CV, your fix answers or the confirmed profile.")
            }
        }

        // Stage (b): causal claims must be entailed by one evidence sentence that
        // carries a causal connector and every entity the proposal sentence names.
        ClaimExtractor.sentences(proposalText).forEach { sentence ->
            val connector = ClaimExtractor.causalConnector(sentence) ?: return@forEach
            val entities = ClaimExtractor.sentenceEntities(sentence)
            val supported = evidence.any { evidenceText ->
                ClaimExtractor.hasCausalConnector(evidenceText) &&
                    entities.all { entity -> entity in ClaimExtractor.sentenceEntities(evidenceText) }
            }
            if (!supported) {
                val claim = ExtractedClaim(connector, connector, ClaimKind.CAUSAL)
                rejected += RejectedClaim(
                    claim.value,
                    claim.kind,
                    "The causal link \"$connector\" is not stated in the source bullet or your answers.",
                )
                questions += ClarificationQuestion(
                    id = "q-causal-${questions.size}",
                    claim = connector,
                    question = "The source bullet does not state that \"$connector\". " +
                        "What did the evidence actually connect? Answer the fix question or remove the causal claim.",
                )
            }
        }

        return FactDiffResult(accepted, rejected, questions)
    }
}
