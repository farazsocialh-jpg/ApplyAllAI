package com.jobradar.core.tailor

import com.jobradar.core.factdiff.FactDiffGuard

enum class CoverTone(val label: String) {
    CONCISE("Concise"),
    DETAILED("Detailed"),
    ACHIEVEMENT_LED("Achievement-led"),
    NARRATIVE("Narrative"),
}

data class CoverParagraph(
    val index: Int,
    val text: String,
    val sourceBulletIndices: List<Int> = emptyList(),
    val disclaimer: String? = null,
)

data class CoverLetter(
    val tone: CoverTone,
    val subject: String,
    val paragraphs: List<CoverParagraph>,
    val questions: List<String>,
    val revision: Int = 1,
)

/**
 * Grounded, role-specific cover letter. Every sentence is checked with the
 * Fact-Diff guardrail against the source bullets and the target role fields,
 * so the letter never invents a metric or an employer fact.
 */
object CoverLetterWriter {

    fun write(
        profileName: String,
        bullets: List<String>,
        skills: List<String>,
        target: TailorTarget,
        tone: CoverTone = CoverTone.CONCISE,
        confirmedSkills: List<String> = emptyList(),
    ): CoverLetter {
        val source = bullets.map { it.trim() }.filter { it.isNotEmpty() }
        val evidence = source +
            listOf(target.jobTitle, target.employer, target.description) +
            target.skills + skills + confirmedSkills
        val questions = mutableListOf<String>()

        val important = source.withIndex()
            .sortedByDescending { (_, bullet) ->
                val text = bullet.lowercase()
                val skillHits = skills.count { text.contains(it.lowercase()) }
                val quantified = if (Regex("""\d""").containsMatchIn(bullet)) 2 else 0
                skillHits * 2 + quantified
            }

        val body = when (tone) {
            CoverTone.CONCISE -> important.take(1)
            CoverTone.DETAILED -> important.take(3)
            CoverTone.ACHIEVEMENT_LED -> important.filter { (_, b) -> Regex("""\d""").containsMatchIn(b) }.take(2)
            CoverTone.NARRATIVE -> important.take(2)
        }

        val paragraphs = mutableListOf<CoverParagraph>()

        val opening = "I am applying for the ${target.jobTitle} role at ${target.employer}."
        paragraphs += CoverParagraph(index = 0, text = opening)

        val candidate = when (tone) {
            CoverTone.CONCISE, CoverTone.DETAILED, CoverTone.ACHIEVEMENT_LED ->
                "In my current role, ${body.firstOrNull()?.value?.replaceFirstChar { it.lowercase() } ?: "I ship measurable work."}"
            CoverTone.NARRATIVE ->
                "My path to this point has been built on ${body.firstOrNull()?.value?.replaceFirstChar { it.lowercase() } ?: "shipping measured work"}, " +
                    "and that is the work I want to keep doing."
        }
        paragraphs += CoverParagraph(index = 1, text = candidate, sourceBulletIndices = body.map { it.index })

        body.drop(1).forEachIndexed { offset, (index, bullet) ->
            paragraphs += CoverParagraph(
                index = 2 + offset,
                text = "The same pattern shows up in ${bullet.replaceFirstChar { it.lowercase() }}",
                sourceBulletIndices = listOf(index),
            )
        }

        if (tone == CoverTone.DETAILED || tone == CoverTone.ACHIEVEMENT_LED) {
            val aligned = (skills + confirmedSkills)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .filter { skill -> target.skills.any { it.equals(skill, true) } }
            if (aligned.isNotEmpty()) {
                paragraphs += CoverParagraph(
                    index = paragraphs.size,
                    text = "That is why the ${aligned.take(3).joinToString(", ")} stack in this role fits how I already work.",
                )
            }
        }

        paragraphs += CoverParagraph(
            index = paragraphs.size,
            text = "I would welcome the chance to discuss how I can help ${target.employer}.",
        )

        val verified = paragraphs.mapNotNull { paragraph ->
            val guard = FactDiffGuard.verify(
                proposal = paragraph.text,
                sourceBullets = source,
                extraEvidence = evidence,
            )
            if (guard.supported) {
                paragraph
            } else {
                questions += guard.questions.map { it.question }
                null
            }
        }

        return CoverLetter(
            tone = tone,
            subject = "Application for ${target.jobTitle}",
            paragraphs = verified.mapIndexed { index, paragraph -> paragraph.copy(index = index) },
            questions = questions.distinct(),
        )
    }
}
