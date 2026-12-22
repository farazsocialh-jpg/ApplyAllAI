package com.jobradar.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientLeadScorerTest {

    private val detailedDescription = """
        We need a Kotlin engineer to build a customer dashboard for our logistics product.
        The dashboard has three screens, a REST API integration, and unit tests. We use
        GitHub for code review and pay on a fixed milestone plan over six weeks.
    """.trimIndent()

    @Test
    fun `clean detailed lead with a budget scores low with no flags`() {
        val result = ClientLeadScorer.score(
            title = "Kotlin engineer for customer dashboard",
            descriptionText = detailedDescription,
            budgetText = "\$4,000 fixed",
            platform = "Upwork",
        )
        assertEquals(0, result.riskScore)
        assertEquals(RiskLevel.LOW, result.level)
        assertTrue(result.flags.isEmpty())
        assertTrue(result.isClean)
    }

    @Test
    fun `off-platform chat request adds thirty`() {
        val result = ClientLeadScorer.score(
            title = "Quick website fix",
            descriptionText = "Message me on Telegram to discuss the job before we sign anything.",
            budgetText = "\$300",
        )
        val flag = result.flags.single { it.code == ClientLeadScorer.CODE_OFF_PLATFORM_CHAT }
        assertEquals(30, flag.weight)
        assertEquals("Off-platform contact", flag.label)
        assertEquals(30, result.riskScore)
        assertEquals(RiskLevel.CAUTION, result.level)
    }

    @Test
    fun `upfront fee adds forty-five`() {
        val result = ClientLeadScorer.score(
            title = "Data entry",
            descriptionText = "There is a one-time registration fee of \$50 before you can start.",
            budgetText = "\$500",
        )
        val flag = result.flags.single { it.code == ClientLeadScorer.CODE_UPFRONT_FEE }
        assertEquals(45, flag.weight)
        assertEquals(45, result.riskScore)
        assertEquals(RiskLevel.CAUTION, result.level)
    }

    @Test
    fun `crypto wallet fee is flagged but crypto skill keyword alone is not`() {
        val flagged = ClientLeadScorer.score(
            title = "Remote assistant",
            descriptionText = "Send a refundable deposit in Bitcoin to activate your account.",
            budgetText = "\$800",
        )
        assertTrue(flagged.flags.any { it.code == ClientLeadScorer.CODE_UPFRONT_FEE })

        val clean = ClientLeadScorer.score(
            title = "Kotlin engineer for bitcoin exchange",
            descriptionText = detailedDescription + " Our product is a bitcoin exchange with a custody team.",
            budgetText = "\$5,000 fixed",
        )
        assertFalse(clean.flags.any { it.code == ClientLeadScorer.CODE_UPFRONT_FEE })
    }

    @Test
    fun `unpaid sample work adds twenty-five`() {
        val result = ClientLeadScorer.score(
            title = "Logo designer",
            descriptionText = "Before we hire, please do a free sample work so we can check your style.",
            budgetText = "\$200",
        )
        val flag = result.flags.single { it.code == ClientLeadScorer.CODE_UNPAID_TASK }
        assertEquals(25, flag.weight)
        assertEquals(RiskLevel.CAUTION, result.level)
    }

    @Test
    fun `unpaid test task wording is caught too`() {
        val result = ClientLeadScorer.score(
            title = "Backend developer",
            descriptionText = "Shortlisted people must complete an unpaid test task of about two days.",
            budgetText = "\$1,000",
        )
        assertTrue(result.flags.any { it.code == ClientLeadScorer.CODE_UNPAID_TASK })
    }

    @Test
    fun `unrealistic pay wording adds twenty`() {
        val result = ClientLeadScorer.score(
            title = "Copy paste job",
            descriptionText = "Earn \$400 per day with simple copy paste tasks. No experience needed, \$400 per week.",
            budgetText = "\$400 per day",
        )
        assertTrue(result.flags.any { it.code == ClientLeadScorer.CODE_UNREALISTIC_PAY })
        assertTrue(result.riskScore >= 20)
    }

    @Test
    fun `missing budget plus generic copy-paste text adds fifteen`() {
        val result = ClientLeadScorer.score(
            title = "Need help",
            descriptionText = "Looking for a freelancer. More details later.",
            budgetText = null,
        )
        val flag = result.flags.single { it.code == ClientLeadScorer.CODE_MISSING_BUDGET }
        assertEquals(15, flag.weight)
        assertEquals(15, result.riskScore)
        assertEquals(RiskLevel.LOW, result.level)
    }

    @Test
    fun `short description without a budget is vague`() {
        val result = ClientLeadScorer.score(
            title = "Small task",
            descriptionText = "Fix a bug on my site.",
            budgetText = " ",
        )
        assertTrue(result.flags.any { it.code == ClientLeadScorer.CODE_MISSING_BUDGET })
    }

    @Test
    fun `missing budget with a detailed description is not flagged`() {
        val result = ClientLeadScorer.score(
            title = "Kotlin engineer for customer dashboard",
            descriptionText = detailedDescription,
            budgetText = null,
        )
        assertFalse(result.flags.any { it.code == ClientLeadScorer.CODE_MISSING_BUDGET })
    }

    @Test
    fun `score is clamped to one hundred`() {
        val result = ClientLeadScorer.score(
            title = "Easy money",
            descriptionText = "Contact me on WhatsApp. Pay a registration fee in crypto. " +
                "Do a free sample work first. Earn \$500 per day, easy money. Looking for someone.",
            budgetText = null,
        )
        assertEquals(100, result.riskScore)
        assertEquals(RiskLevel.HIGH, result.level)
        assertEquals(
            listOf("UPFRONT_FEE", "OFF_PLATFORM_CHAT", "UNPAID_TASK", "UNREALISTIC_PAY", "MISSING_BUDGET"),
            result.flags.map { it.code },
        )
    }

    @Test
    fun `thresholds match low caution high bands`() {
        assertEquals(RiskLevel.LOW, ClientLeadScorer.levelFor(0))
        assertEquals(RiskLevel.LOW, ClientLeadScorer.levelFor(24))
        assertEquals(RiskLevel.CAUTION, ClientLeadScorer.levelFor(25))
        assertEquals(RiskLevel.CAUTION, ClientLeadScorer.levelFor(54))
        assertEquals(RiskLevel.HIGH, ClientLeadScorer.levelFor(55))
        assertEquals(RiskLevel.HIGH, ClientLeadScorer.levelFor(100))
    }

    @Test
    fun `same input gives the same result every time`() {
        val first = ClientLeadScorer.score(
            title = "Assistant",
            descriptionText = "Message me on Telegram. Pay a small equipment fee.",
            budgetText = null,
        )
        val second = ClientLeadScorer.score(
            title = "Assistant",
            descriptionText = "Message me on Telegram. Pay a small equipment fee.",
            budgetText = null,
        )
        assertEquals(first, second)
    }
}
