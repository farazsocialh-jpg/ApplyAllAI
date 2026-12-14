package com.jobradar.core.match

enum class ConsensusStatus {
    AGREED,            // Both opinions picked the same primary domain
    PARTIAL_OVERLAP,   // Top-2 sets overlap; fused ranking resolved winner
    CONFLICT_RESOLVED, // Disagreed; independent raw-text evidence overrode extractor
}

data class DomainOpinion(
    val source: String,
    val rankedDomains: List<Pair<JobDomain, Double>>, // sorted descending, normalized 0..1
    val evidenceHits: Map<JobDomain, Int>,
)

data class DomainConsensusResult(
    val primaryDomain: JobDomain,
    val secondaryDomain: JobDomain?,
    val status: ConsensusStatus,
    val confidence: Float,          // 0f..1f
    val opinion1Top: JobDomain,
    val opinion2Top: JobDomain,
    val conflictWarning: String? = null,
)

object CvDomainConsensus {

    private val WEIGHTED_RULES: Map<JobDomain, List<Pair<Regex, Double>>> = mapOf(
        JobDomain.ACADEMIC_RESEARCH to listOf(
            Regex("""(?i)\b(lecturer|professor|postdoc|research fellow|faculty|curriculum|supervised)\b""") to 3.0,
            Regex("""(?i)\b(phd|m\.?phil|publications|citations|h-index|university|journal)\b""") to 1.5,
        ),
        JobDomain.ENVIRONMENTAL_HSE to listOf(
            Regex("""(?i)\b(environmental chemist|wastewater|microplastic|remediation|ohsms|whmis|toxicology)\b""") to 3.5,
            Regex("""(?i)\b(environmental|sustainability|climate|hse|biosafety|ftir|hplc|gc-ms|arcgis|chemistry)\b""") to 2.0,
        ),
        JobDomain.DATA_BI to listOf(
            Regex("""(?i)\b(data analyst|business intelligence|bi engineer|power bi|tableau|snowflake|bigquery)\b""") to 3.0,
            Regex("""(?i)\b(sql|etl|elt|analytics|machine learning|pandas|spark)\b""") to 1.8,
        ),
        JobDomain.SOFTWARE_ENG to listOf(
            Regex("""(?i)\b(software engineer|backend engineer|frontend|fullstack|devops|sre)\b""") to 3.0,
            Regex("""(?i)\b(kotlin|java|typescript|react|kubernetes|docker|microservices|aws|gcp)\b""") to 1.8,
        ),
        JobDomain.ENGINEERING_INDUSTRIAL to listOf(
            Regex("""(?i)\b(mechanical engineer|electrical engineer|civil engineer|process engineer)\b""") to 3.0,
            Regex("""(?i)\b(autocad|solidworks|plc|scada|manufacturing|qa/qc)\b""") to 1.8,
        ),
        JobDomain.HEALTHCARE_CLINICAL to listOf(
            Regex("""(?i)\b(physician|mbbs|registered nurse|pharmacist|radiologist|clinician)\b""") to 3.0,
            Regex("""(?i)\b(patient care|clinical|hospital|diagnosis|triage)\b""") to 1.8,
        ),
        JobDomain.FINANCE_ACCOUNTING to listOf(
            Regex("""(?i)\b(chartered accountant|acca|cpa|cfa|financial analyst|auditor)\b""") to 3.0,
            Regex("""(?i)\b(ifrs|taxation|audit|bookkeeping|financial modeling)\b""") to 1.8,
        ),
        JobDomain.SALES_MARKETING to listOf(
            Regex("""(?i)\b(account executive|business development|sales manager|growth marketing)\b""") to 3.0,
            Regex("""(?i)\b(quota|b2b sales|crm|hubspot|salesforce|pipeline|seo)\b""") to 1.8,
        ),
        JobDomain.OPERATIONS_HR to listOf(
            Regex("""(?i)\b(supply chain|procurement|human resources|talent acquisition|recruiter)\b""") to 3.0,
            Regex("""(?i)\b(logistics|inventory|payroll|onboarding|hris)\b""") to 1.8,
        ),
    )

    /** Opinion 1: scores ONLY the structured fields produced by the CV parser. */
    fun analyzeExtracted(
        titles: List<String>,
        skills: List<String>,
        education: List<String>,
        summary: String,
    ): DomainOpinion {
        val weightedChunks = listOf(
            titles.joinToString(" ") to 2.2,   // job titles carry highest domain signal
            skills.joinToString(" ") to 1.5,
            education.joinToString(" ") to 1.2,
            summary to 1.0,
        )
        return scoreChunks("extractor", weightedChunks)
    }

    /** Opinion 2: independent raw-text analyzer (ignores extracted roles/skills). */
    fun analyzeRawText(rawCvText: String): DomainOpinion {
        // Focus on the first ~4,000 chars (header, summary, education, experience, skills)
        // so long reference/publication appendices don't skew raw counts.
        val head = rawCvText.take(4000)
        val tail = rawCvText.drop(4000).take(4000)
        return scoreChunks("raw_text", listOf(head to 1.5, tail to 0.5))
    }

    /** Reconciles Opinion 1 and Opinion 2 via weighted fusion + conflict resolution. */
    fun reconcile(
        op1: DomainOpinion,
        op2: DomainOpinion,
        extractedRolesCount: Int,
    ): DomainConsensusResult {
        val top1 = op1.rankedDomains.firstOrNull()?.first ?: JobDomain.GENERAL
        val top2 = op2.rankedDomains.firstOrNull()?.first ?: JobDomain.GENERAL

        // If extractor missed roles/skills, trust independent raw-text analyzer more (0.75 vs 0.25)
        val w1 = if (extractedRolesCount == 0) 0.25 else 0.45
        val w2 = 1.0 - w1

        val map1 = op1.rankedDomains.toMap()
        val map2 = op2.rankedDomains.toMap()
        val allDomains = (map1.keys + map2.keys).distinct()

        val fused = allDomains.map { domain ->
            val s1 = map1[domain] ?: 0.0
            val s2 = map2[domain] ?: 0.0
            // Agreement bonus (+15%) when both opinions independently rank the domain
            val agreementBonus = if (s1 > 0.15 && s2 > 0.15) 0.15 else 0.0
            domain to (w1 * s1 + w2 * s2 + agreementBonus)
        }.sortedByDescending { it.second }

        val winner = fused.firstOrNull()?.first ?: JobDomain.GENERAL
        val runnerUp = fused.getOrNull(1)?.takeIf { it.second >= 0.20 }?.first

        val status = when {
            top1 == top2 && top1 != JobDomain.GENERAL -> ConsensusStatus.AGREED
            top1 in fused.take(2).map { it.first } && top2 in fused.take(2).map { it.first } ->
                ConsensusStatus.PARTIAL_OVERLAP
            else -> ConsensusStatus.CONFLICT_RESOLVED
        }

        val topScore = fused.firstOrNull()?.second ?: 0.0
        val secondScore = fused.getOrNull(1)?.second ?: 0.0
        val margin = (topScore - secondScore).coerceIn(0.0, 1.0)
        val confidence = when (status) {
            ConsensusStatus.AGREED -> (0.75 + 0.25 * margin).toFloat()
            ConsensusStatus.PARTIAL_OVERLAP -> (0.60 + 0.25 * margin).toFloat()
            ConsensusStatus.CONFLICT_RESOLVED -> (0.45 + 0.30 * margin).toFloat()
        }.coerceIn(0f, 1f)

        val warning = if (status == ConsensusStatus.CONFLICT_RESOLVED) {
            "Extractor suggested ${top1.name}, but raw CV text strongly favors ${top2.name}."
        } else null

        return DomainConsensusResult(
            primaryDomain = winner,
            secondaryDomain = runnerUp,
            status = status,
            confidence = confidence,
            opinion1Top = top1,
            opinion2Top = top2,
            conflictWarning = warning,
        )
    }

    private fun scoreChunks(source: String, chunks: List<Pair<String, Double>>): DomainOpinion {
        val rawScores = mutableMapOf<JobDomain, Double>()
        val hitsMap = mutableMapOf<JobDomain, Int>()

        for ((domain, rules) in WEIGHTED_RULES) {
            var total = 0.0
            val uniqueHits = mutableSetOf<String>()
            for ((chunkText, chunkWeight) in chunks) {
                if (chunkText.isBlank()) continue
                for ((regex, ruleWeight) in rules) {
                    val matches = regex.findAll(chunkText).map { it.value.lowercase() }.distinct().toList()
                    if (matches.isNotEmpty()) {
                        uniqueHits += matches
                        total += matches.size * ruleWeight * chunkWeight
                    }
                }
            }
            if (total > 0.0) {
                rawScores[domain] = total
                hitsMap[domain] = uniqueHits.size
            }
        }

        val maxScore = rawScores.values.maxOrNull()?.takeIf { it > 0.0 } ?: 1.0
        val normalized = rawScores.entries
            .map { (d, s) -> d to (s / maxScore) }
            .sortedByDescending { it.second }

        return DomainOpinion(source = source, rankedDomains = normalized, evidenceHits = hitsMap)
    }
}
