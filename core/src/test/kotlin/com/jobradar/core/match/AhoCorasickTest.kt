package com.jobradar.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AhoCorasickTest {

    private fun matcher(vararg patterns: Pair<String, String>) =
        AhoCorasick.build(patterns.toList())

    @Test
    fun `finds a single pattern`() {
        val ac = matcher("python" to "Python")
        val hits = ac.findWholeWords("We need strong Python experience.")
        assertEquals(listOf("Python"), hits.map { it.value })
    }

    @Test
    fun `is case insensitive`() {
        val ac = matcher("SQL" to "SQL")
        assertEquals(listOf("SQL"), ac.findWholeWords("sql and Sql and SQL").map { it.value }.distinct())
    }

    @Test
    fun `respects whole-word boundaries`() {
        val ac = matcher(
            "sql" to "SQL",
            "postgresql" to "PostgreSQL",
        )
        val hits = ac.findWholeWords("We use PostgreSQL every day and also plain SQL.")
        val values = hits.map { it.value }
        assertTrue("PostgreSQL" in values)
        assertTrue("SQL" in values)
        val pg = hits.first { it.value == "PostgreSQL" }
        assertFalse(hits.any { it.value == "SQL" && it.start >= pg.start && it.end <= pg.end })
    }

    @Test
    fun `prefers the longest match when patterns share a prefix`() {
        val ac = matcher(
            "ci" to "CI",
            "ci/cd" to "CI/CD",
        )
        val hits = ac.findWholeWords("Experience with CI/CD pipelines.")
        assertEquals(listOf("CI/CD"), hits.map { it.value })
    }

    @Test
    fun `returns hits in order of appearance`() {
        val ac = matcher(
            "python" to "Python",
            "sql" to "SQL",
            "spark" to "Spark",
        )
        val hits = ac.findWholeWords("Requirements: SQL, then Python, finally Spark.")
        assertEquals(listOf("SQL", "Python", "Spark"), hits.map { it.value })
    }

    @Test
    fun `empty text and empty patterns produce no hits`() {
        assertTrue(matcher("python" to "Python").findWholeWords("").isEmpty())
        assertTrue(AhoCorasick.build(emptyList()).findWholeWords("anything").isEmpty())
    }

    @Test
    fun `multi-word patterns match as a whole`() {
        val ac = matcher(
            "apache airflow" to "Apache Airflow",
            "airflow" to "Apache Airflow",
        )
        val hits = ac.findWholeWords("Orchestration with Apache Airflow and plain airflow.")
        assertEquals(2, hits.size)
        assertTrue(hits.all { it.value == "Apache Airflow" })
    }

    @Test
    fun `duplicate alias mapping keeps first value`() {
        val ac = matcher("tf" to "Terraform", "tf" to "TensorFlow")
        val hits = ac.findWholeWords("We use tf daily.")
        assertEquals(listOf("Terraform"), hits.map { it.value })
    }

    @Test
    fun `punctuation boundaries work`() {
        val ac = matcher("C#" to "C#", "C++" to "C++", ".NET" to ".NET", "asp.net" to "ASP.NET")
        val hits = ac.findWholeWords("We use C#, C++ and .NET, plus asp.net.")
        val values = hits.map { it.value }
        assertTrue("C#" in values)
        assertTrue("C++" in values)
        assertTrue(".NET" in values)
        assertTrue("ASP.NET" in values)
    }

    @Test
    fun `dotnet does not match inside aspnet unless registered`() {
        val ac = matcher(".NET" to ".NET")
        val hits = ac.findWholeWords("We use asp.net internally.")
        assertFalse(hits.any { it.value == ".NET" })
    }

    @Test
    fun `does not match when flanked by letters or digits`() {
        val ac = matcher("js" to "JavaScript", "ts" to "TypeScript")
        assertTrue(ac.findWholeWords("the classlist is long").isEmpty())
        assertTrue(ac.findWholeWords("version 2js or 3ts").isEmpty())
        assertEquals(
            listOf("JavaScript", "TypeScript"),
            ac.findWholeWords("We write JS and TS daily.").map { it.value },
        )
    }
}
