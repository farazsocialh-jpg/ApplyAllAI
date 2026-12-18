package com.jobradar.core.factdiff

/** The kinds of claims the guard treats as facts that must be entailed. */
enum class ClaimKind(val label: String) {
    NUMBER("number or metric"),
    DATE("date"),
    TOOL("tool"),
    PROPER_NOUN("proper noun"),
    CAUSAL("causal claim"),
    LEADERSHIP("leadership claim"),
    SENIORITY("seniority claim"),
}

/**
 * The 18 strategic claim categories. [ClaimKind] stays the small extraction
 * grammar; the category says what kind of fact the claim is in a CV.
 */
enum class ClaimCategory(val label: String) {
    NUMBER("number"),
    PERCENTAGE("percentage"),
    FINANCIAL_VALUE("financial value"),
    DATE("date"),
    EMPLOYMENT_PERIOD("employment period"),
    JOB_TITLE("job title"),
    EMPLOYER_NAME("employer name"),
    EDUCATION("education"),
    CERTIFICATION("certification"),
    TECHNICAL_SKILL("technical skill"),
    TOOL("tool or platform"),
    LEADERSHIP("leadership responsibility"),
    TEAM_SIZE("team size"),
    PROJECT_OWNERSHIP("project ownership"),
    BUSINESS_IMPACT("business impact"),
    CAUSAL("causal claim"),
    SCOPE_SCALE("scope or scale"),
    ACHIEVEMENT("achievement"),
}

/** Claim-level verdict. Unsupported and contradicted claims block export. */
enum class ClaimStatus { SUPPORTED, UNSUPPORTED, AMBIGUOUS, CONTRADICTED }

enum class EvidenceOrigin { SOURCE_BULLET, FIX_ANSWER, CONFIRMED_PROFILE }

/** Evidence with a stable id, so every accepted claim points at its source. */
data class EvidenceItem(
    val id: String,
    val text: String,
    val origin: EvidenceOrigin,
    val index: Int,
)

data class ExtractedClaim(
    val value: String,
    val normalized: String,
    val kind: ClaimKind,
    val category: ClaimCategory = ClaimCategory.NUMBER,
)

data class AcceptedClaim(
    val value: String,
    val kind: ClaimKind,
    val evidence: String,
    val status: ClaimStatus = ClaimStatus.SUPPORTED,
    val evidenceIds: List<String> = emptyList(),
    val category: ClaimCategory = ClaimKindCategory.of(kind, value),
)

data class RejectedClaim(
    val value: String,
    val kind: ClaimKind,
    val reason: String,
    val status: ClaimStatus = ClaimStatus.UNSUPPORTED,
    val category: ClaimCategory = ClaimKindCategory.of(kind, value),
)

data class ClarificationQuestion(val id: String, val claim: String, val question: String)

data class FactDiffResult(
    val accepted: List<AcceptedClaim>,
    val rejected: List<RejectedClaim>,
    val questions: List<ClarificationQuestion>,
) {
    /** True when every claim in the proposal is entailed by the supplied evidence. */
    val supported: Boolean get() = rejected.isEmpty()

    val ambiguous: List<AcceptedClaim> get() = accepted.filter { it.status == ClaimStatus.AMBIGUOUS }

    val contradicted: List<RejectedClaim> get() = rejected.filter { it.status == ClaimStatus.CONTRADICTED }

    /** Export is blocked while any unsupported or contradicted claim is unresolved. */
    val exportAllowed: Boolean get() = rejected.isEmpty()

    val exportBlockers: List<String>
        get() = rejected.map { claim -> "${claim.value}: ${claim.reason}" }
}

/** Fallback category for a claim built without sentence context. */
internal object ClaimKindCategory {
    private val SKILL_WORDS = setOf(
        "kotlin", "java", "go", "golang", "typescript", "javascript", "python", "rust", "swift",
        "sql", "nosql", "postgresql", "postgres", "mysql", "react", "graphql", "rest", "spark",
        "pandas", "dbt", "airflow", "spring", "django", "flask", "grpc", "kafka", "redis",
        "tableau", "looker", "excel", "qlik", "sas", "powerbi", "snowflake", "datadog",
        "grafana", "prometheus", "terraform", "kubernetes", "docker", "git", "linux",
    )

    fun of(kind: ClaimKind, value: String): ClaimCategory = when (kind) {
        ClaimKind.CAUSAL -> ClaimCategory.CAUSAL
        ClaimKind.LEADERSHIP -> ClaimCategory.LEADERSHIP
        ClaimKind.SENIORITY -> ClaimCategory.JOB_TITLE
        ClaimKind.DATE -> ClaimCategory.DATE
        ClaimKind.TOOL -> if (value.lowercase() in SKILL_WORDS) {
            ClaimCategory.TECHNICAL_SKILL
        } else {
            ClaimCategory.TOOL
        }
        ClaimKind.NUMBER -> when {
            value.contains("%") || value.lowercase().contains("percent") -> ClaimCategory.PERCENTAGE
            value.any { it in "€$£¥₹" } -> ClaimCategory.FINANCIAL_VALUE
            else -> ClaimCategory.NUMBER
        }
        ClaimKind.PROPER_NOUN -> ClaimCategory.EMPLOYER_NAME
    }

    /** Category classifier that also reads the surrounding sentence context. */
    fun classify(kind: ClaimKind, value: String, context: String): ClaimCategory {
        val lower = value.lowercase()
        val ctx = context.lowercase()
        return when (kind) {
            ClaimKind.CAUSAL -> ClaimCategory.CAUSAL
            ClaimKind.LEADERSHIP -> {
                if (lower in ACHIEVEMENT_CUES) ClaimCategory.ACHIEVEMENT else ClaimCategory.LEADERSHIP
            }
            ClaimKind.SENIORITY -> ClaimCategory.JOB_TITLE
            ClaimKind.DATE -> {
                val hasRange = Regex("""\b(?:19|20)\d{2}\s*(?:[-–—]|to)\s*((?:19|20)\d{2}|present|current|now)\b""")
                    .containsMatchIn(ctx) || ctx.contains("present") || ctx.contains("–")
                if (hasRange) ClaimCategory.EMPLOYMENT_PERIOD else ClaimCategory.DATE
            }
            ClaimKind.TOOL -> {
                val isSkill = lower in skills || ctx.contains("skill") || ctx.contains("proficient")
                if (isSkill) ClaimCategory.TECHNICAL_SKILL else ClaimCategory.TOOL
            }
            ClaimKind.NUMBER -> when {
                value.contains("%") || lower.contains("percent") -> ClaimCategory.PERCENTAGE
                value.any { it in "€$£¥₹" } || Regex("""\b(usd|eur|gbp|inr|salary|revenue|budget|cost|saved|savings|arr|mrr|roi)\b""")
                    .containsMatchIn(ctx) -> ClaimCategory.FINANCIAL_VALUE
                Regex("""\b(team of|direct reports?|headcount)\b""").containsMatchIn(ctx) ||
                    Regex("""^\d[\d,]*\s*(people|persons?|engineers?|developers?|reports?|ftes?)\b""")
                        .containsMatchIn(lower) -> ClaimCategory.TEAM_SIZE
                Regex("""\b(users?|sessions?|customers?|accounts?|requests?|transactions?|records?|orders?|stores?|markets?|countries|endpoints?|pages?)\b""")
                    .containsMatchIn(ctx) -> ClaimCategory.SCOPE_SCALE
                Regex("""\b(revenue|cost|savings?|conversion|churn|uptime|retention|growth|roi|latency|throughput)\b""")
                    .containsMatchIn(ctx) -> ClaimCategory.BUSINESS_IMPACT
                else -> ClaimCategory.NUMBER
            }
            ClaimKind.PROPER_NOUN -> when {
                ACHIEVEMENT_CUES.any { cue -> Regex("""\b$cue\b""").containsMatchIn(ctx) } ->
                    ClaimCategory.ACHIEVEMENT
                Regex("""\b(inc|inc\.|ltd|llc|gmbh|corp|corporation|plc|technologies|labs|systems|bank|group)\b""")
                    .containsMatchIn(ctx) ||
                    Regex("""\bat\s+$""").containsMatchIn(ctx.takeLast(12)) -> ClaimCategory.EMPLOYER_NAME
                Regex("""\b(bsc|msc|ba|ma|phd|mba|bachelor|master|doctorate|university|college|institute)\b""")
                    .containsMatchIn(ctx) -> ClaimCategory.EDUCATION
                Regex("""\b(certified|certificate|certification|pmp|scrum|cka|ckad|cpa|cfa)\b""")
                    .containsMatchIn(ctx) -> ClaimCategory.CERTIFICATION
                Regex("""\b(engineer|developer|analyst|designer|consultant|manager|director|lead|intern|scientist|architect|specialist|officer|head|vp)\b""")
                    .containsMatchIn(ctx) -> ClaimCategory.JOB_TITLE
                lower in EMPLOYERS_KNOWN -> ClaimCategory.EMPLOYER_NAME
                else -> ClaimCategory.PROJECT_OWNERSHIP
            }
        }
    }

    private val ACHIEVEMENT_CUES = setOf("awarded", "promoted", "won", "recognized", "shortlisted")
    private val EMPLOYERS_KNOWN = setOf("globex", "acme", "initech", "umbrella", "stark", "wayne")
    private val skills = setOf(
        "kotlin", "java", "go", "golang", "typescript", "javascript", "python", "rust", "swift",
        "sql", "nosql", "postgresql", "postgres", "mysql", "react", "graphql", "rest", "spark",
        "pandas", "dbt", "airflow", "spring", "django", "flask", "grpc", "kafka", "redis",
        "tableau", "looker", "excel", "qlik", "sas", "powerbi", "snowflake", "datadog",
        "grafana", "prometheus", "terraform", "kubernetes", "docker", "git", "linux",
    )
}

/**
 * Patched spec 1.2 Fact-Diff, extended for the strategic contract.
 *
 * Stage (a) is an entity/token diff over numbers, dates, tools, proper nouns,
 * leadership verbs and seniority words. Stage (b) checks every entity and
 * causal claim against the specific source bullet so a rewrite can never add a
 * metric or a causal link that the source does not state. Semantic checks catch
 * seniority inflation and unsupported leadership. Every accepted claim carries
 * the ids of the evidence items that support it.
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

    private val LEADERSHIP = Regex(
        """\b(led|managed|mentored|supervised|directed|headed|spearheaded|coached|line-managed)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val SENIORITY = Regex(
        """\b(senior|principal|staff|director|manager|junior|intern|associate|chief|head of|vp)\b|\blead\s+(?:engineer|developer|analyst|designer|team)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val SENIORITY_ALIASES = mapOf(
        "sr" to "senior",
        "jr" to "junior",
        "entry-level" to "junior",
        "entry level" to "junior",
        "vp" to "vp",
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
        "current", "previous", "present", "recently", "today", "this", "those", "there",
    )

    private val TOOLS = setOf(
        "kotlin", "java", "go", "golang", "typescript", "javascript", "python", "rust", "swift",
        "react", "android", "ios", "postgresql", "postgres", "mysql", "kubernetes", "docker",
        "terraform", "kafka", "aws", "gcp", "azure", "graphql", "rest", "redis", "spark",
        "iceberg", "pandas", "figma", "snowflake", "dbt", "airflow", "jenkins", "git", "linux",
        "sql", "nosql", "node", "nodejs", "spring", "django", "flask", "grpc", "kinesis",
        "datadog", "grafana", "prometheus", "temporal", "rabbitmq", "s3", "ecs", "eks", "helm",
        "ansible", "openapi", "swagger", "jira", "confluence", "tableau", "looker", "excel", "qlik",
        "sas", "powerbi", "qlikview", "qliksense", "lookerstudio", "powerquery",
    )

    /** Multi-word analytics tools, matched case-insensitively with flexible spacing. */
    private val PHRASE_TOOLS: Map<Regex, Pair<String, String>> = mapOf(
        Regex("""\bpower[\s-]*bi\b""", RegexOption.IGNORE_CASE) to ("Power BI" to "powerbi"),
    )

    // 500-entry LRU cache for extracted claims (Fact-Diff v2 pre-check hot path).
    private val CACHE: MutableMap<String, List<ExtractedClaim>> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, List<ExtractedClaim>>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ExtractedClaim>>?): Boolean =
                size > 500
        },
    )

    fun normalize(value: String): String = value
        .lowercase()
        .replace("percent", "%")
        .replace(Regex("""\s+"""), "")
        .trim(',', '.', ':', ';')

    fun normalizeSeniority(value: String): String {
        val lower = value.lowercase().trim()
        SENIORITY_ALIASES[lower]?.let { return it }
        return lower.replace(Regex("""\s+"""), " ")
    }

    fun sentences(text: String): List<String> =
        text.split(SENTENCE_BREAK).map { it.trim() }.filter { it.isNotEmpty() }

    fun hasCausalConnector(text: String): Boolean = CAUSAL.containsMatchIn(text)

    fun causalConnector(text: String): String? =
        CAUSAL.find(text)?.value?.lowercase()

    fun leadershipTerms(text: String): List<String> =
        LEADERSHIP.findAll(text).map { it.value.lowercase() }.distinct().toList()

    fun seniorityTerms(text: String): List<String> =
        SENIORITY.findAll(text).map { normalizeSeniority(it.value) }.distinct().toList()

    private fun context(text: String, start: Int, end: Int): String {
        val from = (start - 28).coerceAtLeast(0)
        val to = (end + 28).coerceAtMost(text.length)
        return text.substring(from, to)
    }

    /** Extract every claim in [text], deduplicated by kind + normalised value. */
    fun claims(text: String): List<ExtractedClaim> {
        if (text.isBlank()) return emptyList()
        CACHE[text]?.let { return it }

        val claims = mutableListOf<ExtractedClaim>()
        val ranges = mutableListOf<IntRange>()

        DATE.findAll(text).forEach { match ->
            val category = ClaimKindCategory.classify(
                ClaimKind.DATE, match.value.trim(), context(text, match.range.first, match.range.last),
            )
            claims += ExtractedClaim(match.value.trim(), normalize(match.value), ClaimKind.DATE, category)
            ranges += match.range
        }

        NUMBER.findAll(text).forEach { match ->
            val overlapsDate = ranges.any { range -> match.range.first in range }
            if (overlapsDate) return@forEach
            val value = match.value.trim()
            val category = ClaimKindCategory.classify(
                ClaimKind.NUMBER, value, context(text, match.range.first, match.range.last),
            )
            claims += ExtractedClaim(value, normalize(value), ClaimKind.NUMBER, category)
            ranges += match.range
        }

        TOKEN.findAll(text).forEach { match ->
            val token = match.value
            val lower = token.lowercase()
            when {
                token.length < 2 -> Unit
                lower in TOOLS -> {
                    if (!claims.any { it.kind == ClaimKind.TOOL && it.normalized == lower }) {
                        val category = ClaimKindCategory.classify(
                            ClaimKind.TOOL, token, context(text, match.range.first, match.range.last),
                        )
                        claims += ExtractedClaim(token, lower, ClaimKind.TOOL, category)
                    }
                }
                token.first().isUpperCase() && lower !in NOT_PROPER -> {
                    if (!claims.any { it.kind == ClaimKind.PROPER_NOUN && it.normalized == lower }) {
                        val category = ClaimKindCategory.classify(
                            ClaimKind.PROPER_NOUN, token, context(text, match.range.first, match.range.last),
                        )
                        claims += ExtractedClaim(token, lower, ClaimKind.PROPER_NOUN, category)
                    }
                }
            }
        }

        LEADERSHIP.findAll(text).forEach { match ->
            val normalized = match.value.lowercase()
            if (!claims.any { it.kind == ClaimKind.LEADERSHIP && it.normalized == normalized }) {
                claims += ExtractedClaim(
                    match.value, normalized, ClaimKind.LEADERSHIP,
                    ClaimKindCategory.classify(
                        ClaimKind.LEADERSHIP, match.value, context(text, match.range.first, match.range.last),
                    ),
                )
            }
        }

        SENIORITY.findAll(text).forEach { match ->
            val normalized = normalizeSeniority(match.value)
            if (!claims.any { it.kind == ClaimKind.SENIORITY && it.normalized == normalized }) {
                claims += ExtractedClaim(
                    match.value.trim(), normalized, ClaimKind.SENIORITY, ClaimCategory.JOB_TITLE,
                )
            }
        }

        val result = claims.distinctBy { claim -> claim.kind to claim.normalized }.toMutableList()
        PHRASE_TOOLS.forEach { (pattern, displayAndNormalized) ->
            val match = pattern.find(text) ?: return@forEach
            val (display, normalized) = displayAndNormalized
            if (result.none { it.kind == ClaimKind.TOOL && it.normalized == normalized }) {
                result += ExtractedClaim(
                    match.value.ifBlank { display }, normalized, ClaimKind.TOOL, ClaimCategory.TOOL,
                )
            }
        }
        CACHE[text] = result
        return result
    }

    /** Entities (numbers, dates, tools, proper nouns) used inside one sentence. */
    fun sentenceEntities(sentence: String): Set<Pair<ClaimKind, String>> =
        claims(sentence)
            .filter { claim ->
                claim.kind == ClaimKind.NUMBER || claim.kind == ClaimKind.DATE ||
                    claim.kind == ClaimKind.TOOL || claim.kind == ClaimKind.PROPER_NOUN ||
                    claim.kind == ClaimKind.LEADERSHIP || claim.kind == ClaimKind.SENIORITY
            }
            .map { claim -> claim.kind to claim.normalized }
            .toSet()

    internal fun seniorityRank(normalized: String): Int = when (normalized) {
        "intern" -> 0
        "junior", "associate" -> 1
        "senior", "manager" -> 3
        "staff", "lead" -> 4
        "principal" -> 4
        "head of", "director" -> 5
        "vp", "chief" -> 6
        else -> 0
    }
}

object FactDiffGuard {

    private val SUPPORT_ONLY = Regex(
        """\b(assisted|supported|helped|contributed|participated|shadowed|coordinated)\b""",
        RegexOption.IGNORE_CASE,
    )

    private data class IndexedEvidence(val item: EvidenceItem, val claim: ExtractedClaim)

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
        val evidence = buildList {
            sourceBullets.map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { index, text ->
                add(EvidenceItem("bullet-$index", text, EvidenceOrigin.SOURCE_BULLET, index))
            }
            answers.map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { index, text ->
                add(EvidenceItem("answer-$index", text, EvidenceOrigin.FIX_ANSWER, index))
            }
            extraEvidence.map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { index, text ->
                add(EvidenceItem("confirmed-$index", text, EvidenceOrigin.CONFIRMED_PROFILE, index))
            }
        }
        val evidenceClaims = evidence.flatMap { item ->
            ClaimExtractor.claims(item.text).map { claim -> IndexedEvidence(item, claim) }
        }
        val evidenceIndex: Map<Pair<ClaimKind, String>, List<IndexedEvidence>> =
            evidenceClaims.groupBy { indexed -> indexed.claim.kind to indexed.claim.normalized }
        val proposalText = proposal.trim()

        val accepted = mutableListOf<AcceptedClaim>()
        val rejected = mutableListOf<RejectedClaim>()
        val questions = mutableListOf<ClarificationQuestion>()

        fun addQuestion(claim: ExtractedClaim, reason: String, guidance: String) {
            if (questions.any { it.claim == claim.value && it.question.contains(guidance.take(20)) }) return
            val sameClaim = questions.count { it.claim == claim.value }
            questions += ClarificationQuestion(
                id = "q-${claim.category.name.lowercase()}-${questions.size}-$sameClaim",
                claim = claim.value,
                question = guidance,
            )
        }

        fun reject(claim: ExtractedClaim, reason: String, status: ClaimStatus = ClaimStatus.UNSUPPORTED) {
            val existingIndex = rejected.indexOfFirst { it.kind == claim.kind && it.normalizedKey() == claim.normalized }
            if (existingIndex >= 0) {
                val existing = rejected[existingIndex]
                if (existing.status != ClaimStatus.CONTRADICTED && status == ClaimStatus.CONTRADICTED) {
                    rejected[existingIndex] = existing.copy(status = status, reason = reason)
                }
                return
            }
            rejected += RejectedClaim(claim.value, claim.kind, reason, status, claim.category)
            addQuestion(
                claim,
                reason,
                "Where is the source for \"${claim.value}\" (${claim.category.label})? " +
                    "Add it to your profile or answer the fix question before it can go into the CV.",
            )
            accepted.removeAll { it.kind == claim.kind && it.value == claim.value }
        }

        val allProposalClaims = ClaimExtractor.claims(proposalText)

        // Stage (a): entity and semantic diff against every evidence item.
        allProposalClaims.forEach { claim ->
            val key = claim.kind to claim.normalized
            val matches = evidenceIndex[key]
            if (matches != null) {
                val ids = matches.map { it.item.id }.distinct()
                val fromSource = matches.any { it.item.origin == EvidenceOrigin.SOURCE_BULLET }
                val status = if (fromSource) ClaimStatus.SUPPORTED else ClaimStatus.AMBIGUOUS
                accepted += AcceptedClaim(
                    value = claim.value,
                    kind = claim.kind,
                    evidence = if (fromSource) "source" else "supplied_evidence",
                    status = status,
                    evidenceIds = ids,
                    category = claim.category,
                )
            } else {
                val reason = when (claim.kind) {
                    ClaimKind.SENIORITY -> seniorityRejection(claim, evidenceClaims, evidence)
                    ClaimKind.LEADERSHIP -> leadershipRejection(claim, evidenceClaims, evidence)
                    ClaimKind.NUMBER -> numericRejection(claim, evidenceClaims)
                    else -> "Not found in the source CV, your fix answers or the confirmed profile."
                }
                val status = if (
                    claim.kind == ClaimKind.NUMBER &&
                    evidenceClaims.any { it.claim.kind == ClaimKind.NUMBER && it.claim.category == claim.category }
                ) {
                    ClaimStatus.CONTRADICTED
                } else if (reason.startsWith("Seniority inflation") || reason.startsWith("Responsibility inflation")) {
                    ClaimStatus.CONTRADICTED
                } else {
                    ClaimStatus.UNSUPPORTED
                }
                reject(claim, reason, status)
            }
        }

        // Stage (b): source-bullet entities in a single proposal sentence must
        // co-occur in one source bullet (blocks recombining an action from Bullet 1
        // with a metric/tool from Bullet 2). Causal links additionally require a
        // causal connector in that same source bullet.
        ClaimExtractor.sentences(proposalText).forEach { sentence ->
            val entities = ClaimExtractor.sentenceEntities(sentence)
            if (entities.isEmpty()) return@forEach
            val hasCausal = ClaimExtractor.causalConnector(sentence) != null
            val connector = ClaimExtractor.causalConnector(sentence)
            val sourceEntities = entities.filter { entity ->
                sourceBullets.any { bullet -> entity in ClaimExtractor.sentenceEntities(bullet) }
            }
            if (sourceEntities.isNotEmpty()) {
                // Co-occurrence is enforced only when the sentence carries a
                // metric/date or a causal link. Listing two tools or titles in a
                // summary may legitimately draw on different source bullets.
                val requiresCooccur = hasCausal || entities.any { entity ->
                    entity.first == ClaimKind.NUMBER || entity.first == ClaimKind.DATE
                }
                val cooccur = !requiresCooccur || sourceBullets.any { bullet ->
                    val ev = ClaimExtractor.sentenceEntities(bullet)
                    sourceEntities.all { it in ev } &&
                        (!hasCausal || ClaimExtractor.hasCausalConnector(bullet))
                }
                if (!cooccur) {
                    if (hasCausal && connector != null) {
                        val claim = ExtractedClaim(connector, connector, ClaimKind.CAUSAL, ClaimCategory.CAUSAL)
                        rejected += RejectedClaim(
                            claim.value,
                            claim.kind,
                            "The causal link \"$connector\" is not stated in the source bullet or your answers.",
                            ClaimStatus.UNSUPPORTED,
                            ClaimCategory.CAUSAL,
                        )
                        addQuestion(
                            claim,
                            "causal",
                            "The source bullet does not state that \"$connector\". " +
                                "What did the evidence actually connect? Answer the fix question or remove the causal claim.",
                        )
                    }
                    sourceEntities.forEach { (kind, norm) ->
                        val claim = allProposalClaims
                            .firstOrNull { it.kind == kind && it.normalized == norm } ?: return@forEach
                        reject(
                            claim,
                            "These entities are not stated together in any single source bullet.",
                            ClaimStatus.UNSUPPORTED,
                        )
                    }
                }
            }
            // Causal claims that rely only on extra evidence still need a connector.
            if (hasCausal && sourceEntities.isEmpty()) {
                val causalSupported = evidence.any { evidenceText ->
                    ClaimExtractor.hasCausalConnector(evidenceText.text)
                }
                if (!causalSupported && connector != null) {
                    val claim = ExtractedClaim(connector, connector, ClaimKind.CAUSAL, ClaimCategory.CAUSAL)
                    if (rejected.none { it.kind == ClaimKind.CAUSAL && it.value == connector }) {
                        rejected += RejectedClaim(
                            claim.value,
                            claim.kind,
                            "The causal link \"$connector\" is not stated in the source bullet or your answers.",
                            ClaimStatus.UNSUPPORTED,
                            ClaimCategory.CAUSAL,
                        )
                        addQuestion(
                            claim,
                            "causal",
                            "The source bullet does not state that \"$connector\". " +
                                "What did the evidence actually connect? Answer the fix question or remove the causal claim.",
                        )
                    }
                }
            }
        }

        return FactDiffResult(accepted, rejected, questions)
    }

    private fun RejectedClaim.normalizedKey(): String = ClaimExtractor.normalize(value)

    private fun seniorityRejection(
        claim: ExtractedClaim,
        evidenceClaims: List<IndexedEvidence>,
        evidence: List<EvidenceItem>,
    ): String {
        val known = evidenceClaims
            .filter { it.claim.kind == ClaimKind.SENIORITY }
            .map { it.claim.normalized }
            .distinct()
        if (known.isEmpty()) {
            return "No evidence states the seniority level \"${claim.value}\"."
        }
        val claimRank = ClaimExtractor.seniorityRank(claim.normalized)
        val maxKnown = known.maxOf { ClaimExtractor.seniorityRank(it) }
        return if (claimRank > maxKnown) {
            "Seniority inflation: the source states ${known.joinToString(", ")}, not \"${claim.value}\"."
        } else {
            "The seniority level \"${claim.value}\" is not stated in the source."
        }
    }

    private fun leadershipRejection(
        claim: ExtractedClaim,
        evidenceClaims: List<IndexedEvidence>,
        evidence: List<EvidenceItem>,
    ): String {
        val anyLeadership = evidenceClaims.any { it.claim.kind == ClaimKind.LEADERSHIP }
        if (!anyLeadership && evidence.any { SUPPORT_ONLY.containsMatchIn(it.text) }) {
            return "Responsibility inflation: the source describes supporting or assisting, not \"${claim.value}\"."
        }
        return "Leadership claim \"${claim.value}\" is not stated in the source bullet or your answers."
    }

    private fun numericRejection(
        claim: ExtractedClaim,
        evidenceClaims: List<IndexedEvidence>,
    ): String {
        val sameCategory = evidenceClaims
            .filter { it.claim.kind == ClaimKind.NUMBER && it.claim.category == claim.category }
            .map { it.claim.value }
            .distinct()
        if (sameCategory.isEmpty()) {
            return "Not found in the source CV, your fix answers or the confirmed profile."
        }
        return "The evidence states ${sameCategory.joinToString(", ")}, not ${claim.value}."
    }
}
