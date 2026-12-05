package com.jobradar.core.warroom

import com.jobradar.core.tailor.TailorTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WarRoomTest {

    private val target = TailorTarget(
        jobTitle = "Staff Backend Engineer",
        employer = "Acme Systems",
        description = "We build Kotlin services on PostgreSQL and Kubernetes.",
        skills = listOf("Kotlin", "PostgreSQL", "Kubernetes"),
        seniority = "Staff",
        postedHoursAgo = 6.0,
    )

    private val bullets = listOf(
        "Built Kotlin services that cut p99 latency 40%.",
        "Led a migration to PostgreSQL with zero downtime.",
        "Mentored four engineers through their first production launch.",
    )

    @Test
    fun `all eighteen stages expose the locked labels`() {
        val expected = mapOf(
            ApplicationStage.DISCOVERED to "Discovered",
            ApplicationStage.SHORTLISTED to "Shortlisted",
            ApplicationStage.RESEARCHING to "Researching",
            ApplicationStage.CV_DRAFT to "CV Draft",
            ApplicationStage.READY_TO_APPLY to "Ready to Apply",
            ApplicationStage.APPLIED to "Applied",
            ApplicationStage.ACKNOWLEDGED to "Acknowledged",
            ApplicationStage.SCREENING to "Screening",
            ApplicationStage.INTERVIEW to "Interview",
            ApplicationStage.ASSESSMENT to "Assessment",
            ApplicationStage.FINAL_INTERVIEW to "Final Interview",
            ApplicationStage.OFFER to "Offer",
            ApplicationStage.NEGOTIATION to "Negotiation",
            ApplicationStage.ACCEPTED to "Accepted",
            ApplicationStage.DECLINED to "Declined",
            ApplicationStage.REJECTED to "Rejected",
            ApplicationStage.WITHDRAWN to "Withdrawn",
            ApplicationStage.CLOSED to "Closed",
        )
        assertEquals(18, ApplicationStage.entries.size)
        assertEquals(13, ApplicationStage.entries.count { it.isActive })
        assertEquals(5, ApplicationStage.entries.count { it.isTerminal })
        expected.forEach { (stage, label) ->
            assertEquals(label, stage.label)
            assertEquals(stage in expected.keys.take(13), stage.isActive)
        }
    }

    @Test
    fun `forward and lateral pipeline moves are valid`() {
        val valid = listOf(
            ApplicationStage.DISCOVERED to ApplicationStage.SHORTLISTED,
            ApplicationStage.DISCOVERED to ApplicationStage.RESEARCHING,
            ApplicationStage.SHORTLISTED to ApplicationStage.RESEARCHING,
            ApplicationStage.RESEARCHING to ApplicationStage.SHORTLISTED,
            ApplicationStage.SHORTLISTED to ApplicationStage.CV_DRAFT,
            ApplicationStage.CV_DRAFT to ApplicationStage.READY_TO_APPLY,
            ApplicationStage.READY_TO_APPLY to ApplicationStage.CV_DRAFT,
            ApplicationStage.READY_TO_APPLY to ApplicationStage.APPLIED,
            ApplicationStage.APPLIED to ApplicationStage.ACKNOWLEDGED,
            ApplicationStage.ACKNOWLEDGED to ApplicationStage.SCREENING,
            ApplicationStage.SCREENING to ApplicationStage.INTERVIEW,
            ApplicationStage.INTERVIEW to ApplicationStage.ASSESSMENT,
            ApplicationStage.ASSESSMENT to ApplicationStage.FINAL_INTERVIEW,
            ApplicationStage.FINAL_INTERVIEW to ApplicationStage.INTERVIEW,
            ApplicationStage.INTERVIEW to ApplicationStage.OFFER,
            ApplicationStage.OFFER to ApplicationStage.NEGOTIATION,
            ApplicationStage.NEGOTIATION to ApplicationStage.OFFER,
        )
        valid.forEach { (from, to) ->
            assertTrue("$from -> $to should be allowed", WarRoomTransitions.canTransition(from, to))
        }
    }

    @Test
    fun `impossible pipeline skips are blocked`() {
        assertFalse(WarRoomTransitions.canTransition(ApplicationStage.DISCOVERED, ApplicationStage.OFFER))
        assertFalse(WarRoomTransitions.canTransition(ApplicationStage.APPLIED, ApplicationStage.CV_DRAFT))
        assertFalse(WarRoomTransitions.canTransition(ApplicationStage.OFFER, ApplicationStage.SHORTLISTED))
        assertFalse(WarRoomTransitions.canTransition(ApplicationStage.SCREENING, ApplicationStage.OFFER))
    }

    @Test
    fun `terminal stages are locked and only offers can be accepted or declined`() {
        val terminals = ApplicationStage.entries.filter { it.isTerminal }
        terminals.forEach { terminal ->
            assertTrue(WarRoomTransitions.allowedTransitions(terminal).isEmpty())
            ApplicationStage.entries.forEach { next ->
                assertFalse(WarRoomTransitions.canTransition(terminal, next))
            }
        }

        val active = ApplicationStage.entries.filter { it.isActive }
        active.forEach { stage ->
            assertTrue(WarRoomTransitions.canTransition(stage, ApplicationStage.REJECTED))
            assertTrue(WarRoomTransitions.canTransition(stage, ApplicationStage.WITHDRAWN))
            assertTrue(WarRoomTransitions.canTransition(stage, ApplicationStage.CLOSED))
            if (stage !in setOf(ApplicationStage.OFFER, ApplicationStage.NEGOTIATION)) {
                assertFalse(WarRoomTransitions.canTransition(stage, ApplicationStage.ACCEPTED))
                assertFalse(WarRoomTransitions.canTransition(stage, ApplicationStage.DECLINED))
            }
        }
        listOf(ApplicationStage.OFFER, ApplicationStage.NEGOTIATION).forEach { stage ->
            assertTrue(WarRoomTransitions.canTransition(stage, ApplicationStage.ACCEPTED))
            assertTrue(WarRoomTransitions.canTransition(stage, ApplicationStage.DECLINED))
        }
    }

    @Test
    fun `outreach sequence has three grounded touches on days 1 4 9`() {
        val drafts = OutreachEngine.buildSequence(
            profileName = "Ada Lovelace",
            bullets = bullets,
            skills = listOf("Kotlin", "PostgreSQL"),
            target = target,
        )
        assertEquals(listOf(1, 4, 9), drafts.map { it.touchDay })
        assertTrue(drafts.all { it.body.contains("Acme Systems") })
        assertTrue(drafts.all { it.body.contains("Staff Backend Engineer") })
        assertTrue(drafts.all { it.body.contains("Ada Lovelace") })
        assertTrue(drafts[0].body.contains("Kotlin services"))
        drafts.forEach { draft ->
            assertTrue(
                "Unsupported claims leaked into day ${draft.touchDay}: ${draft.questions}",
                draft.questions.isEmpty(),
            )
        }
    }

    @Test
    fun `day four reuses a verified source metric without inventing one`() {
        val draft = OutreachEngine.buildSequence(
            profileName = "Ada Lovelace",
            bullets = bullets,
            skills = listOf("Kotlin", "PostgreSQL"),
            target = target,
        ).first { it.touchDay == 4 }
        assertTrue(draft.body.contains("40%"))
        assertEquals(1, Regex("""\b40%""").findAll(draft.body).count())
        assertTrue(draft.questions.isEmpty())
    }

    @Test
    fun `interview prep creates gap questions only for unowned target skills`() {
        val dossier = InterviewPrepEngine.build(
            bullets = bullets,
            skills = listOf("Kotlin"),
            target = target,
        )
        assertTrue(dossier.roleBrief.contains("Staff Backend Engineer"))
        assertTrue(dossier.roleBrief.contains("Acme Systems"))
        assertTrue(dossier.roleBrief.contains("6 hours"))
        assertTrue(dossier.roleBrief.contains("Profile-matched skills: Kotlin"))
        assertTrue(dossier.gapQuestions.any { it.contains("PostgreSQL") })
        assertTrue(dossier.gapQuestions.any { it.contains("Kubernetes") })
        assertFalse(dossier.gapQuestions.any { it.contains("Kotlin") })
        assertEquals(2, dossier.gapQuestions.size)
        assertTrue(dossier.interviewerQuestions.size in 3..4)
        assertTrue(dossier.interviewerQuestions.first().contains("Staff Backend Engineer"))
    }

    @Test
    fun `star cards are grounded in matching source bullets`() {
        val dossier = InterviewPrepEngine.build(
            bullets = bullets,
            skills = listOf("Kotlin", "PostgreSQL"),
            target = target,
        )
        assertTrue(dossier.starCards.isNotEmpty())
        dossier.starCards.forEach { card ->
            assertTrue(card.grounded)
            assertTrue(card.topic.isNotBlank())
            assertTrue(card.situation.isNotBlank())
            assertTrue(card.action.isNotBlank())
            assertTrue(card.result.isNotBlank())
            val composed = "${card.situation} ${card.action} ${card.result}"
            assertTrue(
                "Star card must quote a source bullet: $composed",
                bullets.any { bullet ->
                    composed.contains(bullet.substringBefore('.').trim())
                },
            )
        }
        val joined = dossier.starCards.joinToString(" ") { "${it.action} ${it.result}" }
        assertTrue(joined.contains("40%"))
    }
}
