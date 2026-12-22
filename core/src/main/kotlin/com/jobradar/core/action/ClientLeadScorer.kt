package com.jobradar.core.action

/** Risk band for one client lead. */
enum class RiskLevel { LOW, CAUTION, HIGH }

/** One heuristic that triggered on a lead. */
data class ScamFlag(
    val code: String,      // e.g., "OFF_PLATFORM_CHAT", "UPFRONT_FEE", "UNPAID_TASK"
    val label: String,     // human-readable chip label
    val weight: Int        // e.g., 15–40
)

data class LeadRiskResult(
    val riskScore: Int,    // 0..100
    val level: RiskLevel,  // LOW (<25), CAUTION (25..54), HIGH (55+)
    val flags: List<ScamFlag>
) {
    val isClean: Boolean get() = flags.isEmpty()
}

/**
 * Deterministic, on-device scam-signal scorer for freelance and service leads.
 *
 * Every rule is a fixed regex and a fixed weight. The same text always gives
 * the same score and the same flag order, so the app can run it locally on
 * every freshly synced lead with zero network calls.
 */
object ClientLeadScorer {

    const val MAX_SCORE = 100
    const val CAUTION_THRESHOLD = 25
    const val HIGH_THRESHOLD = 55

    const val CODE_OFF_PLATFORM_CHAT = "OFF_PLATFORM_CHAT"
    const val CODE_UPFRONT_FEE = "UPFRONT_FEE"
    const val CODE_UNPAID_TASK = "UNPAID_TASK"
    const val CODE_MISSING_BUDGET = "MISSING_BUDGET"
    const val CODE_UNREALISTIC_PAY = "UNREALISTIC_PAY"

    /** Messenger names plus a cue that the poster wants to talk or move there. */
    private val MESSENGER = Regex(
        """\b(telegram|whatsapp|signal|discord)\b|t\.me/|wa\.me/""",
        RegexOption.IGNORE_CASE,
    )
    private val OFF_PLATFORM_CUE = Regex(
        """\b(contact|message|msg|chat|dm|reach|add|join|text|communicat\w*|move|talk|discuss|interview|onboarding|whatsapp|telegram|signal|discord)\b|\b(whats\s?app|tele\s?gram)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DM_ME = Regex(
        """\b(dm|message|contact|text)\s+me\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Fees, deposits, or requests to buy equipment, kits, or crypto. */
    private val UPFRONT_FEE = Regex(
        """\b(registration|equipment|training|onboarding|processing|setup|activation|membership|background\s+check|software|licen[cs]e)\s+fee\b""" +
            """|\bupfront\b.{0,20}\b(fee|payment|deposit|money|cost)\b""" +
            """|\bpay\b.{0,20}\b(upfront|in\s+advance|to\s+start|before\s+(you\s+)?start)\b""" +
            """|\b(security|refundable)\s+deposit\b""" +
            """|\b(pay|purchase|buy)\b.{0,30}\b(kit|equipment|laptop|software|tools?|crypto|bitcoin|usdt)\b""" +
            """|\b(crypto|bitcoin|usdt|ethereum)\b.{0,25}\b(fee|payment|deposit|wallet|investment|profit|send|transfer)\b""" +
            """|\b(invest|investment)\b.{0,25}\b(crypto|bitcoin|usdt|ethereum)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Requests for free sample work or an unpaid test task. */
    private val UNPAID_TASK = Regex(
        """\b(free|unpaid|no[- ]pay)\b.{0,25}\b(sample|test|trial|task|work|project|assignment)\b""" +
            """|\b(sample|test|trial|spec)\b.{0,25}\b(unpaid|free\s+of\s+charge|no\s+pay|not\s+paid)\b""" +
            """|\bdo\s+a\s+(free|sample|test)\b""" +
            """|\bwork\s+on\s+a\s+sample\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Pay that is too high for the stated effort, or "easy money" wording. */
    private val UNREALISTIC_PAY = Regex(
        """\b(earn|make|get\s+paid)\b.{0,25}\b(\$\s?\d[\d,]*\s*k?\s*(per|/|a)\s*(day|week|hour))\b""" +
            """|\b(\$\s?\d[\d,]*\s*(per|/|a)\s*(day|week))\b.{0,30}\b(no\s+experience|simple|easy|copy|paste)\b""" +
            """|\b(easy|fast|quick)\s+(money|cash)\b""" +
            """|\bunlimited\s+(earning|income|money)\b""" +
            """|\bno\s+experience\s+(needed|required)\b.{0,40}\$\s?\d""",
        RegexOption.IGNORE_CASE,
    )

    /** Generic copy-paste wording that says nothing about the actual work. */
    private val GENERIC_DESCRIPTION = Regex(
        """\b(looking\s+for\s+(a\s+)?(freelancer|someone|help)|need\s+(someone|help|a\s+\w+\s+asap)|great\s+project|simple\s+(task|job|project)|easy\s+(task|job|money)|as\s+discussed|more\s+details\s+later|dm\s+me|message\s+me)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val WORD = Regex("""[A-Za-z0-9]+""")

    /**
     * Score one lead locally.
     *
     * @param descriptionText full post text. Title is accepted separately for
     *   callers that keep it apart, but scoring reads both.
     */
    fun score(
        title: String,
        descriptionText: String,
        budgetText: String? = null,
        platform: String? = null,
    ): LeadRiskResult {
        val text = listOf(title, descriptionText, platform.orEmpty())
            .filter { it.isNotBlank() }
            .joinToString("\n")
        val flags = mutableListOf<ScamFlag>()

        if (MESSENGER.containsMatchIn(text) && (OFF_PLATFORM_CUE.containsMatchIn(text) || DM_ME.containsMatchIn(text))) {
            flags += ScamFlag(
                code = CODE_OFF_PLATFORM_CHAT,
                label = "Off-platform contact",
                weight = 30,
            )
        }
        if (UPFRONT_FEE.containsMatchIn(text)) {
            flags += ScamFlag(
                code = CODE_UPFRONT_FEE,
                label = "Upfront fee requested",
                weight = 45,
            )
        }
        if (UNPAID_TASK.containsMatchIn(text)) {
            flags += ScamFlag(
                code = CODE_UNPAID_TASK,
                label = "Unpaid test work",
                weight = 25,
            )
        }
        if (UNREALISTIC_PAY.containsMatchIn(text)) {
            flags += ScamFlag(
                code = CODE_UNREALISTIC_PAY,
                label = "Unrealistic pay",
                weight = 20,
            )
        }
        if (budgetText.isNullOrBlank() && isGenericOrShort(descriptionText)) {
            flags += ScamFlag(
                code = CODE_MISSING_BUDGET,
                label = "Missing budget · vague scope",
                weight = 15,
            )
        }

        val ordered = flags.sortedWith(compareByDescending<ScamFlag> { it.weight }.thenBy { it.code })
        val score = ordered.sumOf { it.weight }.coerceIn(0, MAX_SCORE)
        return LeadRiskResult(
            riskScore = score,
            level = levelFor(score),
            flags = ordered,
        )
    }

    fun levelFor(score: Int): RiskLevel = when {
        score >= HIGH_THRESHOLD -> RiskLevel.HIGH
        score >= CAUTION_THRESHOLD -> RiskLevel.CAUTION
        else -> RiskLevel.LOW
    }

    private fun isGenericOrShort(descriptionText: String): Boolean {
        val trimmed = descriptionText.trim()
        if (trimmed.isEmpty()) return true
        if (GENERIC_DESCRIPTION.containsMatchIn(trimmed)) return true
        return WORD.findAll(trimmed).count() < 25
    }
}
