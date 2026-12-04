package com.jobradar.core.factdiff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FactDiffTest {

    private val source = listOf(
        "Reduced checkout latency by 40% for 2M sessions",
        "Migrated billing to Kafka in 2023",
        "Led a team of 6 engineers across two squads",
    )

    private fun verify(proposal: String, answers: List<String> = emptyList()) =
        FactDiffGuard.verify(proposal, source, answers)

    @Test
    fun `a grounded rewrite passes both stages`() {
        val result = verify("Reduced checkout latency by 40% for 2M sessions")
        assertTrue(result.supported)
        assertTrue(result.questions.isEmpty())
        assertTrue(result.accepted.any { it.value == "40%" })
    }

    @Test
    fun `an invented metric is rejected and becomes a question`() {
        val result = verify("Reduced checkout latency by 55% for 2M sessions")
        assertFalse(result.supported)
        assertTrue(result.rejected.any { it.value == "55%" })
        assertTrue(result.questions.any { it.claim == "55%" })
    }

    @Test
    fun `a fix answer can supply the missing metric`() {
        val result = verify(
            proposal = "Reduced checkout latency by 55% for 2M sessions",
            answers = listOf("55% lower latency after the queue rewrite"),
        )
        assertTrue(result.supported)
    }

    @Test
    fun `an invented employer is rejected`() {
        val result = verify("Shipped the billing work at Globex")
        assertFalse(result.supported)
        assertTrue(result.rejected.any { it.value == "Globex" })
    }

    @Test
    fun `a tool must be entailed by the source bullet`() {
        val invented = verify("Ran the billing work on Kubernetes")
        assertFalse(invented.supported)
        assertTrue(invented.rejected.any { it.value == "Kubernetes" })

        val grounded = verify("Migrated billing to Kafka in 2023")
        assertTrue(grounded.supported)
    }

    @Test
    fun `a causal claim needs a source sentence with the same connector and entities`() {
        val result = verify("Reduced checkout latency because we moved billing to Kafka")
        assertFalse(result.supported)
        assertTrue(result.rejected.any { it.kind == ClaimKind.CAUSAL })
        assertTrue(result.questions.any { it.claim == "because" })
    }

    @Test
    fun `engineering and BI analytics tools are both recognised case insensitively`() {
        val tools = ClaimExtractor.claims(
            "Used Kafka and Power BI with Tableau, Looker, Excel, Qlik and SAS",
        ).filter { it.kind == ClaimKind.TOOL }.map { it.normalized }.toSet()
        assertTrue(
            tools.containsAll(
                setOf("kafka", "powerbi", "tableau", "looker", "excel", "qlik", "sas"),
            ),
        )
    }

    @Test
    fun `power bi phrase variants normalise to the same tool`() {
        listOf("Built Power BI dashboards", "Built powerbi dashboards", "Built POWER BI dashboards").forEach { text ->
            val tool = ClaimExtractor.claims(text).single { it.kind == ClaimKind.TOOL && it.normalized == "powerbi" }
            assertEquals("powerbi", tool.normalized)
        }
        assertEquals(
            1,
            ClaimExtractor.claims("Built Power BI dashboards")
                .count { it.kind == ClaimKind.TOOL && it.normalized == "powerbi" },
        )
    }

    @Test
    fun `a grounded BI tool passes both stages while an unsupported one is questioned`() {
        val grounded = FactDiffGuard.verify(
            "Built dashboards in Power BI",
            listOf("Built dashboards in Power BI"),
        )
        assertTrue(grounded.supported)
        assertTrue(grounded.questions.isEmpty())

        val invented = verify("Built billing dashboards in Power BI")
        assertFalse(invented.supported)
        assertTrue(invented.rejected.any { it.kind == ClaimKind.TOOL && it.value == "Power BI" })
        assertTrue(invented.questions.any { it.claim == "Power BI" })
    }

    @Test
    fun `unsupported metric and causal claims are routed to clarification questions`() {
        val result = verify("Cut latency by 55% because of caching")
        assertFalse(result.supported)
        assertTrue(result.rejected.any { it.kind == ClaimKind.NUMBER && it.value == "55%" })
        assertTrue(result.questions.any { it.claim == "55%" })
        assertTrue(result.rejected.any { it.kind == ClaimKind.CAUSAL })
        assertTrue(result.questions.any { it.claim == "because" })
    }
}
