package com.jobradar.core.warroom

import com.jobradar.core.factdiff.FactDiffGuard
import com.jobradar.core.tailor.TailorTarget
import java.time.LocalDate

/**
 * v2.0 application and outcome lifecycle. The first thirteen stages are active
 * pipeline states; the last five are terminal and locked by default.
 */
enum class ApplicationStage(val label: String, val isTerminal: Boolean = false) {
    DISCOVERED("Discovered"),
    SHORTLISTED("Shortlisted"),
    RESEARCHING("Researching"),
    CV_DRAFT("CV Draft"),
    READY_TO_APPLY("Ready to Apply"),
    APPLIED("Applied"),
    SCREENING("Screening"),
    INTERVIEW("Interview"),
    ASSESSMENT("Assessment"),
    FINAL_INTERVIEW("Final Interview"),
    OFFER("Offer"),
    NEGOTIATION("Negotiation"),
    ACCEPTED("Accepted", isTerminal = true),
    DECLINED("Declined", isTerminal = true),
    REJECTED("Rejected", isTerminal = true),
    WITHDRAWN("Withdrawn", isTerminal = true),
    CLOSED("Closed", isTerminal = true),
    ;

    val isActive: Boolean get() = !isTerminal

    companion object {
        /** v2.4: 17-state lifecycle. Legacy ACKNOWLEDGED maps to APPLIED. */
        fun fromStored(value: String): ApplicationStage? =
            when (value) {
                "ACKNOWLEDGED" -> APPLIED
                else -> entries.firstOrNull { it.name == value }
            }
    }
}

/**
 * Deterministic state machine for the War Room. Forward moves follow the
 * interview pipeline; lateral moves allow honest re-entry (research again, go
 * back to the CV, switch between interview formats, or re-open negotiation).
 * Terminal stages are locked. Every active stage can be rejected, withdrawn or
 * closed; only OFFER and NEGOTIATION can be accepted or declined.
 */
object WarRoomTransitions {

    private val hardTerminal: Set<ApplicationStage> = setOf(
        ApplicationStage.REJECTED,
        ApplicationStage.WITHDRAWN,
        ApplicationStage.CLOSED,
    )

    private val decisionTerminal: Set<ApplicationStage> = setOf(
        ApplicationStage.ACCEPTED,
        ApplicationStage.DECLINED,
    )

    private val forward: Map<ApplicationStage, Set<ApplicationStage>> = mapOf(
        ApplicationStage.DISCOVERED to setOf(
            ApplicationStage.SHORTLISTED,
            ApplicationStage.RESEARCHING,
        ),
        ApplicationStage.SHORTLISTED to setOf(
            ApplicationStage.DISCOVERED,
            ApplicationStage.RESEARCHING,
            ApplicationStage.CV_DRAFT,
        ),
        ApplicationStage.RESEARCHING to setOf(
            ApplicationStage.SHORTLISTED,
            ApplicationStage.CV_DRAFT,
        ),
        ApplicationStage.CV_DRAFT to setOf(
            ApplicationStage.RESEARCHING,
            ApplicationStage.READY_TO_APPLY,
        ),
        ApplicationStage.READY_TO_APPLY to setOf(
            ApplicationStage.CV_DRAFT,
            ApplicationStage.APPLIED,
        ),
        ApplicationStage.APPLIED to setOf(
            ApplicationStage.SCREENING,
            ApplicationStage.INTERVIEW,
        ),
        ApplicationStage.SCREENING to setOf(
            ApplicationStage.INTERVIEW,
            ApplicationStage.ASSESSMENT,
        ),
        ApplicationStage.INTERVIEW to setOf(
            ApplicationStage.ASSESSMENT,
            ApplicationStage.FINAL_INTERVIEW,
            ApplicationStage.OFFER,
            ApplicationStage.SCREENING,
        ),
        ApplicationStage.ASSESSMENT to setOf(
            ApplicationStage.INTERVIEW,
            ApplicationStage.FINAL_INTERVIEW,
            ApplicationStage.OFFER,
        ),
        ApplicationStage.FINAL_INTERVIEW to setOf(
            ApplicationStage.ASSESSMENT,
            ApplicationStage.INTERVIEW,
            ApplicationStage.OFFER,
        ),
        ApplicationStage.OFFER to setOf(
            ApplicationStage.NEGOTIATION,
            ApplicationStage.FINAL_INTERVIEW,
        ),
        ApplicationStage.NEGOTIATION to setOf(
            ApplicationStage.OFFER,
        ),
    )

    fun allowedTransitions(from: ApplicationStage): Set<ApplicationStage> {
        if (from.isTerminal) return emptySet()
        val terminal = if (from in setOf(ApplicationStage.OFFER, ApplicationStage.NEGOTIATION)) {
            hardTerminal + decisionTerminal
        } else {
            hardTerminal
        }
        return forward[from].orEmpty() + terminal
    }

    fun canTransition(from: ApplicationStage, to: ApplicationStage): Boolean =
        !from.isTerminal && to in allowedTransitions(from)
}

/** One grounded outreach touch. Unsupported claims surface as questions. */
data class OutreachDraft(
    val touchDay: Int,
    val subject: String,
    val body: String,
    val questions: List<String> = emptyList(),
)

/**
 * Builds the 3-touch sequence (Day 1, 4, 9) from the user's Master Profile only.
 * Every body is checked by Fact-Diff with the profile bullets, target skills and
 * the job's own title/employer/description as evidence. Unsupported claims stay
 * visible on the draft as questions instead of being presented as facts.
 */
object OutreachEngine {

    fun buildSequence(
        profileName: String,
        bullets: List<String>,
        skills: List<String>,
        target: TailorTarget,
        contactRoleHint: String = "Hiring Team",
    ): List<OutreachDraft> {
        val source = bullets.map { it.trim() }.filter { it.isNotBlank() }
        val ownedSkills = skills.map { it.trim() }.filter { it.isNotBlank() }
        val matchedSkills = ownedSkills
            .filter { skill -> target.skills.any { it.equals(skill, ignoreCase = true) } }
            .distinctBy { it.lowercase() }
        val titleTokens = target.jobTitle.lowercase()
            .split(Regex("""\s+"""))
            .filter { it.length > 2 && it !in setOf("the", "and", "for", "with") }

        fun matchesTarget(bullet: String): Boolean =
            matchedSkills.any { bullet.contains(it, ignoreCase = true) } ||
                target.skills.any { bullet.contains(it, ignoreCase = true) } ||
                titleTokens.any { bullet.contains(it, ignoreCase = true) }

        val valueBullet = source.firstOrNull(::matchesTarget) ?: source.firstOrNull()
        val metricBullet = source.firstOrNull { Regex("""\d""").containsMatchIn(it) }
            ?: valueBullet
        val introSkillSentences = matchedSkills.take(2).map { skill ->
            "My background includes $skill."
        }

        val roleOpening = "For the ${target.jobTitle} role at ${target.employer}, " +
            "I'm $profileName, reaching out to your ${contactRoleHint.lowercase()} about this opening."
        val followUpOpening = "For the ${target.jobTitle} role at ${target.employer}, " +
            "I wanted to follow up on my earlier note."
        val closeOpening = "For the ${target.jobTitle} role at ${target.employer}, " +
            "I'm closing the loop on my earlier notes."

        val day1 = buildList {
            add(roleOpening)
            valueBullet?.let { add(it) }
            addAll(introSkillSentences)
            add("I'd welcome a short conversation about the role and would be glad to share details behind this work.")
            add(profileName)
        }.filter { it.isNotBlank() }.joinToString("\n\n")

        val day4 = buildList {
            add(followUpOpening)
            metricBullet?.let { add(it) }
            add("I can walk through the details and how they map to your team's needs.")
            add(profileName)
        }.filter { it.isNotBlank() }.joinToString("\n\n")

        val day9 = buildList {
            add(closeOpening)
            add("I remain interested and would be glad to pick this up whenever the timing is right for your team.")
            add("I'm happy to share more if it would help.")
            add(profileName)
        }.filter { it.isNotBlank() }.joinToString("\n\n")

        val evidence = listOf(
            profileName,
            target.jobTitle,
            target.employer,
            target.description,
        ) + target.skills + skills

        fun draft(day: Int, subject: String, body: String): OutreachDraft {
            val result = FactDiffGuard.verify(
                proposal = body,
                sourceBullets = source,
                extraEvidence = evidence,
            )
            return OutreachDraft(
                touchDay = day,
                subject = subject,
                body = body,
                questions = result.questions.map { it.question },
            )
        }

        return listOf(
            draft(
                day = 1,
                subject = "Application for ${target.jobTitle} · $profileName",
                body = day1,
            ),
            draft(
                day = 4,
                subject = "Following up on ${target.jobTitle} · $profileName",
                body = day4,
            ),
            draft(
                day = 9,
                subject = "Checking in on ${target.jobTitle} · $profileName",
                body = day9,
            ),
        )
    }
}

/** A grounded STAR prompt. Every field is extracted from one profile bullet. */
data class StarCard(
    val topic: String,
    val situation: String,
    val action: String,
    val result: String,
    val grounded: Boolean = true,
)

data class InterviewPrepDossier(
    val roleBrief: String,
    val gapQuestions: List<String>,
    val starCards: List<StarCard>,
    val interviewerQuestions: List<String>,
)

/**
 * Builds an interview-prep dossier without inventing metrics, outcomes or
 * experience. Gap questions call out target skills the profile does not confirm,
 * and STAR cards quote the source bullet as the evidence line.
 */
object InterviewPrepEngine {

    private val OUTCOME_HINT = Regex(
        """\b(reduced|increased|cut|grew|improved|delivered|shipped|led|saved|scaled|accelerated|launched|won|generated|automated)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun build(
        bullets: List<String>,
        skills: List<String>,
        target: TailorTarget,
    ): InterviewPrepDossier {
        val source = bullets.map { it.trim() }.filter { it.isNotBlank() }
        val owned = skills.map { it.trim().lowercase() }.toSet()
        val matchedSkills = skills
            .filter { skill -> target.skills.any { it.equals(skill, ignoreCase = true) } }
            .distinctBy { it.lowercase() }
        val missingSkills = target.skills
            .filter { it.isNotBlank() }
            .filter { it.lowercase() !in owned }
            .distinctBy { it.lowercase() }

        val posted = when {
            target.postedHoursAgo < 1.0 -> "under an hour"
            target.postedHoursAgo < 48.0 -> "${target.postedHoursAgo.toInt()} hours"
            else -> "${(target.postedHoursAgo / 24).toInt()} days"
        }
        val roleBrief = buildString {
            append("Role brief · ")
            append(LocalDate.now())
            append(" · ")
            append(target.jobTitle)
            append(" at ")
            append(target.employer)
            append(" · posted ")
            append(posted)
            append(" ago")
            target.seniority?.takeIf { it.isNotBlank() }?.let {
                append(" · ")
                append(it)
            }
            append(". The captured job listing is the source.")
            if (matchedSkills.isNotEmpty()) {
                append(" Profile-matched skills: ")
                append(matchedSkills.joinToString(", "))
                append(".")
            } else {
                append(" At present, the profile confirms no skill overlap with the listed requirements.")
            }
        }

        val gapQuestions = missingSkills.map { skill ->
            "The role lists $skill, but your profile does not confirm it yet. " +
                "What is your most honest answer, and which nearby experience can you " +
                "describe without claiming the skill itself?"
        }

        val titleTokens = target.jobTitle.lowercase()
            .split(Regex("""\s+"""))
            .filter { it.length > 2 && it !in setOf("the", "and", "for", "with") }
        val matchingBullets = source.filter { bullet ->
            matchedSkills.any { bullet.contains(it, ignoreCase = true) } ||
                target.skills.any { bullet.contains(it, ignoreCase = true) } ||
                titleTokens.any { bullet.contains(it, ignoreCase = true) } ||
                Regex("""\d""").containsMatchIn(bullet)
        }

        val starCards = matchingBullets.take(5).map { bullet ->
            val topic = matchedSkills.firstOrNull { bullet.contains(it, ignoreCase = true) }
                ?: target.skills.firstOrNull { bullet.contains(it, ignoreCase = true) }
                ?: "Grounded profile example"
            val clauses = bullet
                .split(Regex("""(?<=[.;])\s+|,\s+|\s+and\s+"""))
                .map { it.trim().trimEnd('.', ';') }
                .filter { it.isNotBlank() }
            val result = clauses.lastOrNull { clause ->
                Regex("""\d""").containsMatchIn(clause) || OUTCOME_HINT.containsMatchIn(clause)
            }
            StarCard(
                topic = topic,
                situation = clauses.firstOrNull() ?: bullet,
                action = clauses.drop(1).joinToString(" ").ifBlank {
                    "Rehearse the action exactly as written in this source bullet."
                },
                result = result ?: bullet,
            )
        }

        val interviewerQuestions = listOf(
            "How does the team define success for ${target.jobTitle} in the first 90 days?",
            "Which trade-offs are hardest to balance in this role right now?",
            "How are priorities decided when delivery pressure and quality pull in different directions?",
            "What would make you say this hire has been a strong decision six months from now?",
        )

        return InterviewPrepDossier(
            roleBrief = roleBrief,
            gapQuestions = gapQuestions,
            starCards = starCards,
            interviewerQuestions = interviewerQuestions,
        )
    }
}
