package com.jobradar.core.cvlab

import com.jobradar.core.audit.AuditPillar
import com.jobradar.core.audit.BulletHeuristics

/** One actionable issue kind per Fix Queue card (patched Phase 2 scope). */
enum class FixKind {
    WEAK_BULLET,
    MISSING_METRIC_OR_SCALE,
    UNCLEAR_OWNERSHIP,
    CHRONOLOGY_GAP,
    LAYOUT_RISK,
    UNVERIFIED_SKILL_GAP,
}

enum class QuestionKind { SCALE, OUTCOME, OWNERSHIP, DATE, TOOLS }

data class MicroQuestion(val kind: QuestionKind, val prompt: String)

data class FixIssue(
    val id: String,
    val kind: FixKind,
    val pillar: AuditPillar,
    val bulletIndex: Int? = null,
    val bullet: String? = null,
    val title: String,
    val detail: String,
    val question: MicroQuestion? = null,
)

data class FixProposal(
    val text: String?,
    val changeSummary: String,
    val needsAnswer: Boolean,
    val requiresSkillConfirmation: Boolean = false,
    val skillToAdd: String? = null,
)

enum class SkillProficiency(val label: String) { NONE("None"), AWARE("Aware"), WORKING("Working"), STRONG("Strong"), EXPERT("Expert") }

data class SkillConfirmation(val skill: String, val proficiency: SkillProficiency, val roleEvidence: String)

data class SkillIntegrityDecision(val accepted: Boolean, val reason: String)

object SkillIntegrity {

    /** Skill Integrity Rule: no in-demand skill is inserted without both signals. */
    fun review(confirmation: SkillConfirmation): SkillIntegrityDecision = when {
        confirmation.proficiency == SkillProficiency.NONE ||
            confirmation.proficiency == SkillProficiency.AWARE ->
            SkillIntegrityDecision(false, "Proficiency must be at least working level.")
        confirmation.roleEvidence.isBlank() ->
            SkillIntegrityDecision(false, "Role evidence is required before this skill can be added.")
        !confirmation.roleEvidence.contains(confirmation.skill, ignoreCase = true) ->
            SkillIntegrityDecision(false, "The role evidence must name the skill.")
        else -> SkillIntegrityDecision(true, "Confirmed at ${confirmation.proficiency.label} with role evidence.")
    }
}

data class FixQueueInputs(
    val bullets: List<String>,
    val demandSkills: List<String>,
    val profileSkills: List<String>,
    val inconsistentDates: Int = 0,
    val scannedPdf: Boolean = false,
    val scrambledColumns: Boolean = false,
    val nonStandardHeaders: Int = 0,
    val missingContact: Boolean = false,
)

data class FixAcceptResult(
    val bullets: List<String>,
    val addedSkill: String? = null,
    val changeSummary: String,
)

object FixQueue {

    private val CLICHE_PREFIX = Regex(
        """^(responsible for|helped with|assisted with|worked on|duties included)\s+""",
        RegexOption.IGNORE_CASE,
    )

    /** Build the guided queue: one actionable issue per bullet plus CV-level issues. */
    fun build(inputs: FixQueueInputs): List<FixIssue> {
        val issues = mutableListOf<FixIssue>()
        val bullets = inputs.bullets.map { it.trim() }.filter { it.isNotEmpty() }

        bullets.forEachIndexed { index, bullet ->
            val hasNumber = BulletHeuristics.isQuantified(bullet)
            val scope = BulletHeuristics.mentionsScopeOrStakeholders(bullet)
            val passive = BulletHeuristics.isPassiveVoice(bullet)
            val cliche = BulletHeuristics.clicheMatches(bullet).isNotEmpty()
            val verb = BulletHeuristics.startsWithActionVerb(bullet)
            val overlong = BulletHeuristics.isOverlong(bullet)

            val issue = when {
                cliche || passive -> FixIssue(
                    id = "bullet-$index-weak",
                    kind = FixKind.WEAK_BULLET,
                    pillar = AuditPillar.LANGUAGE_AND_CLARITY,
                    bulletIndex = index,
                    bullet = bullet,
                    title = "Weak bullet",
                    detail = "Generic phrasing or passive voice hides what you owned and what changed.",
                    question = MicroQuestion(
                        QuestionKind.OUTCOME,
                        "What did you personally change here, and what was the measurable result?",
                    ),
                )
                !hasNumber && scope -> FixIssue(
                    id = "bullet-$index-metric",
                    kind = FixKind.MISSING_METRIC_OR_SCALE,
                    pillar = AuditPillar.QUANTIFIABLE_IMPACT,
                    bulletIndex = index,
                    bullet = bullet,
                    title = "Missing metric or scale",
                    detail = "The bullet names scope or stakeholders but no number, %, currency or scale.",
                    question = MicroQuestion(
                        QuestionKind.SCALE,
                        "What was the scale (people, teams, users, revenue) and what changed?",
                    ),
                )
                !hasNumber -> FixIssue(
                    id = "bullet-$index-metric",
                    kind = FixKind.MISSING_METRIC_OR_SCALE,
                    pillar = AuditPillar.QUANTIFIABLE_IMPACT,
                    bulletIndex = index,
                    bullet = bullet,
                    title = "Missing metric or scale",
                    detail = "No number, %, currency or scale. Impact cannot be verified.",
                    question = MicroQuestion(
                        QuestionKind.OUTCOME,
                        "What measurable outcome did this drive — hours saved, cost, latency or revenue?",
                    ),
                )
                !verb -> FixIssue(
                    id = "bullet-$index-ownership",
                    kind = FixKind.UNCLEAR_OWNERSHIP,
                    pillar = AuditPillar.LANGUAGE_AND_CLARITY,
                    bulletIndex = index,
                    bullet = bullet,
                    title = "Unclear ownership",
                    detail = "The bullet carries a metric but does not open with an action verb you own.",
                    question = MicroQuestion(
                        QuestionKind.OWNERSHIP,
                        "What did you personally own here, and who else was involved?",
                    ),
                )
                overlong -> FixIssue(
                    id = "bullet-$index-long",
                    kind = FixKind.WEAK_BULLET,
                    pillar = AuditPillar.LANGUAGE_AND_CLARITY,
                    bulletIndex = index,
                    bullet = bullet,
                    title = "Too long to scan",
                    detail = "The bullet is over 35 words, so recruiters skim past it.",
                    question = MicroQuestion(
                        QuestionKind.OUTCOME,
                        "Which single result should this bullet lead with?",
                    ),
                )
                else -> null
            }
            if (issue != null) issues += issue
        }

        if (inputs.inconsistentDates > 0) {
            issues += FixIssue(
                id = "chronology",
                kind = FixKind.CHRONOLOGY_GAP,
                pillar = AuditPillar.HYGIENE_AND_CONSISTENCY,
                title = "Chronology gap",
                detail = "${inputs.inconsistentDates} date format(s) do not line up across roles.",
                question = MicroQuestion(QuestionKind.DATE, "Which date format is correct for each role?"),
            )
        }

        if (inputs.scannedPdf || inputs.scrambledColumns || inputs.nonStandardHeaders > 0 || inputs.missingContact) {
            issues += FixIssue(
                id = "layout",
                kind = FixKind.LAYOUT_RISK,
                pillar = AuditPillar.ATS_PARSEABILITY,
                title = "Layout risk",
                detail = buildString {
                    if (inputs.scannedPdf) append("Image-only PDF. ")
                    if (inputs.scrambledColumns) append("Multi-column reading order. ")
                    if (inputs.nonStandardHeaders > 0) {
                        append("${inputs.nonStandardHeaders} non-standard header(s). ")
                    }
                    if (inputs.missingContact) append("Contact information missing. ")
                }.trim(),
            )
        }

        // Skill gaps are only questions: an in-demand skill is never inserted for the user.
        val owned = inputs.profileSkills.map { it.trim().lowercase() }.toSet()
        inputs.demandSkills
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .filter { it.lowercase() !in owned }
            .take(3)
            .forEach { skill ->
                issues += FixIssue(
                    id = "skill-${skill.lowercase().replace(Regex("""\s+"""), "-")}",
                    kind = FixKind.UNVERIFIED_SKILL_GAP,
                    pillar = AuditPillar.LIVE_MARKET_FIT,
                    bullet = skill,
                    title = "Unverified skill gap: $skill",
                    detail = "$skill is in demand for your persona but has no evidence in your profile.",
                    question = MicroQuestion(
                        QuestionKind.TOOLS,
                        "Do you have hands-on $skill proficiency, and which role proves it?",
                    ),
                )
            }

        return issues
    }

    /**
     * Proposal for an issue. A metric/scale/ownership question must be answered
     * first, and a skill only becomes a proposal after proficiency + role
     * evidence are confirmed — the queue never auto-inserts a skill.
     */
    fun propose(
        issue: FixIssue,
        answer: String?,
        confirmation: SkillConfirmation? = null,
    ): FixProposal {
        val trimmed = answer?.trim().orEmpty()
        return when (issue.kind) {
            FixKind.WEAK_BULLET,
            FixKind.MISSING_METRIC_OR_SCALE,
            FixKind.UNCLEAR_OWNERSHIP,
            -> {
                if (trimmed.isEmpty()) {
                    FixProposal(
                        text = null,
                        changeSummary = "Answer the micro-question first; the rewrite must not invent metrics.",
                        needsAnswer = true,
                    )
                } else {
                    val base = issue.bullet.orEmpty()
                    val cleaned = when (issue.kind) {
                        FixKind.WEAK_BULLET -> CLICHE_PREFIX.replace(base, "").replaceFirstChar {
                            if (it.isLowerCase()) it.titlecase() else it.toString()
                        }
                        FixKind.UNCLEAR_OWNERSHIP -> "Owned " + CLICHE_PREFIX.replace(base, "")
                            .replaceFirstChar { if (it.isUpperCase()) it.lowercase() else it.toString() }
                        else -> base.trim()
                    }
                    FixProposal(
                        text = "$cleaned — $trimmed",
                        changeSummary = "Plain-language rewrite grounded in your answer.",
                        needsAnswer = false,
                    )
                }
            }

            FixKind.CHRONOLOGY_GAP -> FixProposal(
                text = null,
                changeSummary = "Pick one date format and apply it to every role.",
                needsAnswer = false,
            )

            FixKind.LAYOUT_RISK -> FixProposal(
                text = null,
                changeSummary = issue.detail,
                needsAnswer = false,
            )

            FixKind.UNVERIFIED_SKILL_GAP -> {
                val skill = issue.bullet.orEmpty()
                val decision = confirmation?.let { SkillIntegrity.review(it) }
                if (confirmation == null || decision?.accepted != true) {
                    FixProposal(
                        text = null,
                        changeSummary = decision?.reason
                            ?: "Confirm proficiency and role evidence before this skill can be added.",
                        needsAnswer = true,
                        requiresSkillConfirmation = true,
                    )
                } else {
                    FixProposal(
                        text = "$skill confirmed at ${confirmation.proficiency.label} · " +
                            "evidence: ${confirmation.roleEvidence}",
                        changeSummary = "Add the skill only after your confirmation.",
                        needsAnswer = false,
                        skillToAdd = skill,
                    )
                }
            }
        }
    }

    /** Apply an accepted proposal to the bullet list. */
    fun apply(bullets: List<String>, issue: FixIssue, proposal: FixProposal): FixAcceptResult {
        val current = bullets.toMutableList()
        val index = issue.bulletIndex
        val added = proposal.skillToAdd
        if (index != null && proposal.text != null && index in current.indices) {
            current[index] = proposal.text
        }
        return FixAcceptResult(
            bullets = current,
            addedSkill = added,
            changeSummary = proposal.changeSummary,
        )
    }
}
