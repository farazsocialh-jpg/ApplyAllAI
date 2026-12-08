package com.jobradar.core.insidetrack

import java.net.URLEncoder

/**
 * Zero-cost org-chart extraction from the posting text itself.
 *
 * The card must never present unnamed placeholders ("Hiring Manager",
 * "Recruiter", "Team Lead") as identified people.  Only contacts that actually
 * appear in the posting are returned; when nobody is named the caller shows a
 * LinkedIn X-Ray search action instead of a misleading "Wrong person" button.
 */
data class OrgPerson(
    val name: String,
    val roleTitle: String,
    val email: String? = null,
    val sourceNote: String = "Extracted from the job posting",
    val isGeneric: Boolean = false,
    val isVerifiedPerson: Boolean = name.isNotBlank() && !isGeneric,
)

data class OrgChartResult(
    val people: List<OrgPerson> = emptyList(),
    val searchUrl: String = "",
    val named: Boolean = false,
)

object OrgChart {

    private val emailPattern = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

    private val rolePatterns: List<Pair<String, Regex>> = listOf(
        "Hiring Manager" to Regex("\\bhiring\\s+manager\\b", RegexOption.IGNORE_CASE),
        "Talent Acquisition" to Regex("\\btalent\\s+acquisition\\b", RegexOption.IGNORE_CASE),
        "Technical Recruiter" to Regex("\\btechnical\\s+recruiter\\b", RegexOption.IGNORE_CASE),
        "Recruiter" to Regex("\\brecruit(er|ing\\s+(manager|lead|partner|team))\\b", RegexOption.IGNORE_CASE),
        "People Partner" to Regex("\\bpeople\\s+(partner|operations|team)\\b", RegexOption.IGNORE_CASE),
        "Head of Talent" to Regex("\\bhead\\s+of\\s+(talent|people|recruiting)\\b", RegexOption.IGNORE_CASE),
        "HR Manager" to Regex("\\b(hr|human\\s+resources)\\s+(manager|business\\s+partner|team)\\b", RegexOption.IGNORE_CASE),
        "Team Lead" to Regex("\\b(team\\s+lead|engineering\\s+manager|tech\\s+lead)\\b", RegexOption.IGNORE_CASE),
    )

    private val teamMailboxes = listOf(
        "careers", "jobs", "job", "recruiting", "recruitment", "talent", "hiring",
        "hr", "people", "apply", "techjobs", "tech-jobs", "joinus", "join",
    )

    private val namePattern = Regex("\\b([A-Z][a-z]+(?:[ '-][A-Z][a-z]+){1,2})\\b")

    private val nameStopwords = setOf(
        "the", "our", "your", "this", "that", "remote", "hybrid",
        "united states", "united kingdom", "new york", "san francisco", "los angeles",
        "equal opportunity", "affirmative action", "privacy policy", "terms conditions",
        "hiring manager", "talent acquisition", "technical recruiter", "team lead",
        "engineering manager", "head talent", "people operations", "human resources",
        "job description", "job posting", "company name", "about us", "about company",
        "apply now", "learn more",
    )

    private val roleWords = setOf(
        "hiring", "manager", "recruiter", "recruiting", "talent", "acquisition",
        "people", "operations", "team", "lead", "engineering", "human", "resources",
        "head", "director", "partner", "specialist", "coordinator", "opportunity",
        "employer", "equal",
    )

    fun searchUrl(company: String, role: String): String {
        val parts = listOf(company, role).map { it.trim() }.filter { it.isNotEmpty() }
        val query = buildString {
            append("site:linkedin.com/in")
            parts.forEach { append(" \"").append(it).append('"') }
        }
        return "https://www.google.com/search?q=" + URLEncoder.encode(query, "UTF-8")
    }

    fun extract(
        company: String,
        role: String,
        description: String,
        maxPeople: Int = 5,
    ): OrgChartResult {
        val people = mutableListOf<OrgPerson>()
        val seenNames = mutableSetOf<String>()
        val tiedEmails = mutableSetOf<String>()
        val text = description.orEmpty()

        val sentences = text.split(Regex("(?<=[.!?])\\s+|\\n+|•"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        for (sentence in sentences) {
            val roleLabel = rolePatterns.firstOrNull { it.second.containsMatchIn(sentence) }?.first
                ?: continue
            val emails = findEmails(sentence)
            for (match in namePattern.findAll(sentence)) {
                val name = cleanName(match.value) ?: continue
                if (!seenNames.add(name.lowercase())) continue
                val email = emails.firstOrNull { !isTeamMailbox(it) }
                if (email != null) tiedEmails += email
                people += OrgPerson(
                    name = name,
                    roleTitle = roleLabel,
                    email = email,
                    sourceNote = "Named in the job posting",
                )
                if (people.size >= maxPeople) break
            }
            if (people.size >= maxPeople) break
        }

        // Recruiting mailboxes are contactable signals even without a name.
        for (email in findEmails(text)) {
            if (people.size >= maxPeople) break
            if (email in tiedEmails || !isTeamMailbox(email)) continue
            people += OrgPerson(
                name = "",
                roleTitle = "Recruiting team",
                email = email,
                sourceNote = "Recruiting mailbox in the job posting",
                isGeneric = true,
            )
        }

        return OrgChartResult(
            people = people,
            searchUrl = searchUrl(company, role),
            named = people.any { it.name.isNotBlank() },
        )
    }

    private fun findEmails(text: String): List<String> =
        emailPattern.findAll(text)
            .map { it.value.trim().trim('.', ',', ';', ':', '(', ')', '<', '>').lowercase() }
            .filter { it.isNotEmpty() && it.length <= 254 }
            .distinct()
            .toList()

    private fun isTeamMailbox(email: String): Boolean {
        val local = email.substringBefore('@').lowercase().replace('.', '-').replace('_', '-')
        return teamMailboxes.any { local == it || local.startsWith("$it-") }
    }

    private fun cleanName(candidate: String): String? {
        val name = candidate.trim().trim('.', ',', ';', ':', '-', '\'', '"')
        if (name.length > 60) return null
        val lowered = name.lowercase()
        if (lowered in nameStopwords) return null
        val tokens = lowered.split(' ', '-', '\'')
        if (tokens.size < 2) return null
        if (tokens.any { it in roleWords }) return null
        val words = name.split(' ').filter { it.isNotBlank() }
        if (words.size !in 2..4) return null
        return name
    }
}
