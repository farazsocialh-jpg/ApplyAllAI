package com.jobradar.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillTaxonomyTest {

    @Test
    fun `the same name is an exact link`() {
        assertEquals(SkillLink.EXACT, SkillTaxonomy.link("Python", "Python"))
        assertEquals(SkillLink.EXACT, SkillTaxonomy.link("python", " Python "))
    }

    @Test
    fun `another name for the same skill is a synonym`() {
        assertEquals(SkillLink.SYNONYM, SkillTaxonomy.link("PostgreSQL", "postgres"))
        assertEquals(SkillLink.SYNONYM, SkillTaxonomy.link("Apache Airflow", "Airflow"))
        assertEquals(SkillLink.SYNONYM, SkillTaxonomy.link("Kubernetes", "k8s"))
        assertTrue(SkillLink.SYNONYM.satisfiesMandatory)
    }

    @Test
    fun `a related skill is partial credit and never closes a mandatory gap`() {
        assertEquals(SkillLink.RELATED, SkillTaxonomy.link("SQL", "PostgreSQL"))
        assertEquals(SkillLink.RELATED, SkillTaxonomy.link("SQL", "Snowflake"))
        assertEquals(0.5, SkillLink.RELATED.weight, 1e-9)
        assertFalse(SkillLink.RELATED.satisfiesMandatory)
    }

    @Test
    fun `spark does not claim pyspark as exact experience`() {
        assertEquals(SkillLink.TRANSFERABLE, SkillTaxonomy.link("PySpark", "Spark"))
        assertEquals(SkillLink.TRANSFERABLE, SkillTaxonomy.link("Spark", "PySpark"))
        assertFalse(SkillLink.TRANSFERABLE.satisfiesMandatory)
        assertTrue(SkillLink.TRANSFERABLE.isMatch)
    }

    @Test
    fun `unrelated skills have no link`() {
        assertEquals(SkillLink.NONE, SkillTaxonomy.link("Kubernetes", "Excel"))
        assertEquals(SkillLink.NONE, SkillTaxonomy.link("PySpark", "Python except python is separate"))
    }

    @Test
    fun `canonical names use the synonym group leader`() {
        assertEquals("PostgreSQL", SkillTaxonomy.canonical("psql"))
        assertEquals("Power BI", SkillTaxonomy.canonical("powerbi"))
        assertEquals("Kotlin", SkillTaxonomy.canonical("kotlin"))
    }

    @Test
    fun `recognition keeps known skills and drops headings and employers`() {
        val found = SkillTaxonomy.recognised(
            "Requirements: strong SQL and Python. Acme Corp builds pipelines with Apache Spark.",
        )
        assertTrue("SQL" in found)
        assertTrue("Python" in found)
        assertTrue("Spark" in found)
        assertFalse("Requirements" in found)
        assertFalse("Acme Corp" in found)
    }

    @Test
    fun `recognition does not read sql inside postgresql`() {
        val found = SkillTaxonomy.recognised("We use PostgreSQL every day.")
        assertTrue("PostgreSQL" in found)
        assertFalse("SQL" in found)
    }

    @Test
    fun `no alias appears in two synonym groups`() {
        val seen = mutableMapOf<String, Int>()
        for ((index, group) in SkillTaxonomy.synonymGroupsForTest().withIndex()) {
            for (alias in group) {
                val key = alias.trim().lowercase()
                assertFalse("duplicate alias $alias", seen.containsKey(key))
                seen[key] = index
            }
        }
    }

    @Test
    fun `no pair appears in both related and transferable`() {
        val related = SkillTaxonomy.relatedPairsForTest()
            .map { (a, b) -> setOf(a.trim().lowercase(), b.trim().lowercase()) }
            .toSet()
        for ((a, b) in SkillTaxonomy.transferablePairsForTest()) {
            assertFalse(
                setOf(a.trim().lowercase(), b.trim().lowercase()) in related,
            )
        }
    }

    @Test
    fun `related and transferable never close a mandatory gap`() {
        assertFalse(SkillLink.RELATED.satisfiesMandatory)
        assertFalse(SkillLink.TRANSFERABLE.satisfiesMandatory)
    }
}
