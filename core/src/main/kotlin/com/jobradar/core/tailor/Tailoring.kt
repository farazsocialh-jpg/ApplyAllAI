package com.jobradar.core.tailor

import com.jobradar.core.factdiff.FactDiffGuard
import com.jobradar.core.match.HardGates
import com.jobradar.core.match.MatchScorer
import com.jobradar.core.match.MatchSignals
import kotlin.math.roundToInt

enum class ChangeKind(val label: String) { SUMMARY("Summary"), REORDER("Reordered bullet"), WORDING("Wording"), SKILLS("Skills") }

data class VariantChange(
    val section: String,
    val original: String,
    val proposed: String,
    val kind: ChangeKind,
    val sourceBulletIndex: Int? = null,
)

data class TailorTarget(
    val jobTitle: String,
    val employer: String,
    val description: String,
    val skills: List<String>,
    val seniority: String? = null,
    val postedHoursAgo: Double = 0.0,
    val personaTitles: List<String> = emptyList(),
)

data class CvVariant(
    val summary: String,
    val bullets: List<String>,
    val sourceIndices: List<Int>,
    val emphasizedSkills: List<String>,
    val changes: List<VariantChange>,
    val questions: List<String>,
    /** Fit Estimate, not a claim about the employer's assessment. */
    val fitBefore: Int,
    val fitAfter: Int,
)

object TailoringEngine {

    fun tailor(
        profileName: String,
        bullets: List<String>,
        skills: List<String>,
        target: TailorTarget,
        confirmedSkills: List<String> = emptyList(),
    ): CvVariant {
        val source = bullets.map { it.trim() }.filter { it.isNotEmpty() }
        val owned = skills.map { it.trim().lowercase() }.toSet()
        val emphasized = (skills + confirmedSkills)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .filter { skill -> target.skills.any { it.equals(skill, true) } }

        val titleTokens = target.jobTitle.lowercase()
            .split(Regex("""\s+"""))
            .filter { it.length > 2 && it !in setOf("the", "and", "for", "with") }

        val ranked = source.withIndex()
            .sortedByDescending { (_, bullet) ->
                val text = bullet.lowercase()
                val skillHits = emphasized.count { skill -> text.contains(skill.lowercase()) }
                val titleHits = titleTokens.count { token -> text.contains(token) }
                val quantified = if (Regex("""\d""").containsMatchIn(bullet)) 2 else 0
                skillHits * 3 + titleHits + quantified
            }

        val summary = buildString {
            append(target.jobTitle)
            if (emphasized.isNotEmpty()) {
                append(" with hands-on ")
                append(emphasized.take(3).joinToString(", "))
                append(" work")
            } else {
                append(" and a record of measurable delivery")
            }
            append(".")
        }

        val questions = mutableListOf<String>()
        val guard = FactDiffGuard.verify(
            proposal = summary,
            sourceBullets = source,
            extraEvidence = listOf(target.jobTitle, target.employer) + target.skills + emphasized,
        )
        questions += guard.questions.map { it.question }

        val changes = mutableListOf<VariantChange>()
        changes += VariantChange(
            section = "Summary",
            original = "",
            proposed = summary,
            kind = ChangeKind.SUMMARY,
        )

        // Wording tweaks are grounded rewrites of at most two bullets.
        val effective = source.toMutableList()
        ranked.take(2).forEach { (index, bullet) ->
            val invalidPrefix = Regex("""^(responsible for|helped with|assisted with|worked on)\s+""", RegexOption.IGNORE_CASE)
            if (invalidPrefix.containsMatchIn(bullet)) {
                val rewritten = invalidPrefix.replace(bullet, "").replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase() else it.toString()
                }
                val rewriteGuard = FactDiffGuard.verify(
                    proposal = rewritten,
                    sourceBullets = source,
                    extraEvidence = listOf(target.jobTitle, target.employer) + target.skills,
                )
                if (rewriteGuard.supported) {
                    effective[index] = rewritten
                    changes += VariantChange(
                        section = "Experience",
                        original = bullet,
                        proposed = rewritten,
                        kind = ChangeKind.WORDING,
                        sourceBulletIndex = index,
                    )
                } else {
                    questions += rewriteGuard.questions.map { it.question }
                }
            }
        }

        // Reordering: strongest bullets move up first, then keep source order stable.
        val ordered = ranked.map { it.index }
        ordered.forEachIndexed { position, index ->
            if (position != index) {
                changes += VariantChange(
                    section = "Experience",
                    original = source[index],
                    proposed = source[index],
                    kind = ChangeKind.REORDER,
                    sourceBulletIndex = index,
                )
            }
        }

        if (emphasized.isNotEmpty()) {
            changes += VariantChange(
                section = "Skills",
                original = skills.joinToString(", "),
                proposed = emphasized.joinToString(", "),
                kind = ChangeKind.SKILLS,
            )
        }

        val baseFit = estimateFit(
            title = target.jobTitle,
            description = target.description,
            jobSkills = target.skills,
            profileSkills = skills,
            profileBullets = source,
            confirmed = emptyList(),
            personaTitles = target.personaTitles,
            postedHoursAgo = target.postedHoursAgo,
        )
        val tailoredFit = estimateFit(
            title = target.jobTitle,
            description = target.description,
            jobSkills = target.skills,
            profileSkills = (skills + emphasized).filter { it.lowercase() in owned || it in emphasized },
            profileBullets = effective,
            confirmed = confirmedSkills,
            personaTitles = target.personaTitles,
            postedHoursAgo = target.postedHoursAgo,
        )

        return CvVariant(
            summary = summary,
            bullets = ordered.map { effective[it] },
            sourceIndices = ordered,
            emphasizedSkills = emphasized,
            changes = changes,
            questions = questions.distinct(),
            fitBefore = baseFit,
            fitAfter = maxOf(baseFit, tailoredFit),
        )
    }

    private fun estimateFit(
        title: String,
        description: String,
        jobSkills: List<String>,
        profileSkills: List<String>,
        profileBullets: List<String>,
        confirmed: List<String>,
        personaTitles: List<String>,
        postedHoursAgo: Double,
    ): Int {
        val owned = profileSkills.map { it.trim().lowercase() }.toSet()
        val job = jobSkills.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val skillScore = if (job.isEmpty()) 0.5 else job.count { it in owned }.toDouble() / job.size
        val rerank = MatchScorer.localRerankProxy(
            targetTitles = personaTitles.ifEmpty { listOf(title) },
            jobTitle = title,
            descriptionTokens = description.lowercase().split(Regex("""[^a-z0-9+.#]+""")).filter { it.isNotBlank() }.toSet(),
            profileTokens = (profileBullets.joinToString(" ") + " " + confirmed.joinToString(" "))
                .lowercase()
                .split(Regex("""[^a-z0-9+.#]+"""))
                .filter { it.isNotBlank() }
                .toSet(),
        )
        val score = MatchScorer.score(
            gates = HardGates(),
            signals = MatchSignals(
                rerankScore = rerank,
                skillScore = skillScore,
                postedHoursAgo = postedHoursAgo,
                preferenceScore = 0.5,
            ),
        )
        return (score.score * 100).roundToInt().coerceIn(0, 100)
    }
}
