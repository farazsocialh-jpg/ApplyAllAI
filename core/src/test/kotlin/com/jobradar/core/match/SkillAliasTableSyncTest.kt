package com.jobradar.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards against drift between `data/skill_aliases.json` (used by the Python
 * ingestion scripts) and the generated [SkillAliasTable] (used by :core).
 * Regenerate with `python3 scripts/generate_skill_alias_table.py`.
 */
class SkillAliasTableSyncTest {

    private fun aliasJson(): File {
        val candidates = listOf(
            File("../data/skill_aliases.json"),
            File("data/skill_aliases.json"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("data/skill_aliases.json not found from ${File(".").absolutePath}")
    }

    private fun parseSkills(json: String): List<Pair<String, List<String>>> {
        val skillsIndex = json.indexOf("\"skills\"")
        assertTrue("skills object missing", skillsIndex >= 0)
        val body = json.substring(skillsIndex)
        val entry = Regex(""""([^"]+)"\s*:\s*\{[^{}]*"aliases"\s*:\s*\[([^\]]*)]""")
        val item = Regex(""""([^"]*)"""")
        return entry.findAll(body).map { match ->
            val name = match.groupValues[1]
            val aliases = item.findAll(match.groupValues[2]).map { it.groupValues[1] }.toList()
            name to aliases
        }.toList()
    }

    @Test
    fun `SkillAliasTable matches data skill_aliases json`() {
        val parsed = parseSkills(aliasJson().readText(Charsets.UTF_8))
        assertTrue("Expected skills in data/skill_aliases.json", parsed.isNotEmpty())
        assertEquals(parsed, SkillAliasTable.groups)
    }
}
