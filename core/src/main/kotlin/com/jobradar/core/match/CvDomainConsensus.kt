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
            Regex("""(?i)\b(lecturer|professor|postdoc|postdoctoral|research fellow|faculty|principal investigator|curriculum|supervised|supervision)\b""") to 3.0,
            Regex("""(?i)\b(phd|m\.?phil|publications|citations|h-index|university|journal|conference|peer review|dissertation|thesis|grant writing|research grant)\b""") to 1.8,
        ),
        JobDomain.ENVIRONMENTAL_HSE to listOf(
            Regex("""(?i)\b(environmental chemist|analytical chemist|wastewater|microplastic|remediation|biofuel|ohsms|whmis|toxicology|water quality|environmental monitoring)\b""") to 4.4,
            Regex("""(?i)\b(environmental|sustainability|climate|hse|biosafety|ftir|xrd|sem-edx|gc-ms|hplc|aas|spectroscopy|arcgis|chemistry|effluent|biomass)\b""") to 2.6,
        ),
        JobDomain.LIFE_SCIENCES to listOf(
            Regex("""(?i)\b(molecular biology|cell culture|pcr|genomics|genetics|microbiology|biotechnology|biochemistry|drug discovery|pharmacology|bioinformatics)\b""") to 3.2,
            Regex("""(?i)\b(life sciences?|laboratory research|assay|protein|sequencing|biomarker)\b""") to 1.8,
        ),
        JobDomain.LAB_TECHNICAL to listOf(
            Regex("""(?i)\b(laboratory technician|lab technician|laboratory analyst|lab analyst|laboratory assistant|lab assistant)\b""") to 4.0,
            Regex("""(?i)\b(sample preparation|calibration|lims|glp|iso 17025|titration|laboratory safety)\b""") to 1.6,
            Regex("""(?i)\b(laboratory|lab|quality control|qc|instrumentation|analytical techniques)\b""") to 1.4,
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
            Regex("""(?i)\b(mechanical engineer|electrical engineer|civil engineer|process engineer|project engineer|design engineer)\b""") to 3.2,
            Regex("""(?i)\b(autocad|solidworks|plc|scada|manufacturing|qa/qc|finite element|lean manufacturing|six sigma)\b""") to 1.9,
        ),
        JobDomain.HEALTHCARE_CLINICAL to listOf(
            Regex("""(?i)\b(physician|mbbs|registered nurse|pharmacist|radiologist|clinician|surgeon|dentist|physiotherapist|midwife)\b""") to 3.4,
            Regex("""(?i)\b(patient care|clinical|hospital|diagnosis|triage|electronic health records|ehr|emr)\b""") to 2.0,
        ),
        JobDomain.FINANCE_ACCOUNTING to listOf(
            Regex("""(?i)\b(chartered accountant|acca|cpa|cfa|financial analyst|auditor|finance manager|accountant)\b""") to 3.2,
            Regex("""(?i)\b(ifrs|gaap|taxation|audit|bookkeeping|financial model(l)?ing|financial reporting|accounts payable|accounts receivable|payroll)\b""") to 2.0,
        ),
        JobDomain.BUSINESS_MANAGEMENT to listOf(
            Regex("""(?i)\b(project manager|programme manager|program manager|operations manager|business manager|general manager|management consultant|strategy manager)\b""") to 3.2,
            Regex("""(?i)\b(project management|pmp|stakeholder management|budget management|p&l|business strategy|supply chain|procurement|change management)\b""") to 2.0,
        ),
        JobDomain.EDUCATION_TEACHING to listOf(
            Regex("""(?i)\b(teacher|tutor|instructor|school principal|head of department|education specialist|curriculum developer)\b""") to 3.2,
            Regex("""(?i)\b(teaching|curriculum development|pedagogy|lesson planning|classroom|student assessment|assessment design)\b""") to 2.0,
        ),
        JobDomain.SKILLED_TRADES to listOf(
            Regex("""(?i)\b(electrician|plumber|welder|hvac technician|cnc operator|machinist|fitter|pipefitter|carpenter|maintenance technician)\b""") to 3.4,
            Regex("""(?i)\b(hvac|welding|cnc machining|electrical wiring|plumbing|preventive maintenance|mechanical fitting|blueprint reading)\b""") to 2.2,
        ),
        JobDomain.AI_RESEARCH_COMPUTING to listOf(
            Regex("""(?i)\b(machine learning|deep learning|nlp|natural language processing|computer vision|pytorch|tensorflow|research computing|mlops)\b""") to 3.2,
            Regex("""(?i)\b(ai|artificial intelligence|neural network|model training|data science research)\b""") to 2.0,
        ),
        JobDomain.ELECTRICAL_ELECTRONICS to listOf(
            Regex("""(?i)\b(electrical engineer|electronics engineer|embedded systems|firmware|pcb|circuit design)\b""") to 3.2,
            Regex("""(?i)\b(electrical|electronics|microcontroller|fpga|power electronics|signal processing)\b""") to 2.0,
        ),
        JobDomain.MECHANICAL_INDUSTRIAL to listOf(
            Regex("""(?i)\b(mechanical engineer|industrial engineer|thermodynamics|cad/cam|manufacturing engineer)\b""") to 3.2,
            Regex("""(?i)\b(mechanical|industrial|solidworks|autocad|lean manufacturing|six sigma)\b""") to 2.0,
        ),
        JobDomain.CIVIL_CONSTRUCTION to listOf(
            Regex("""(?i)\b(civil engineer|structural engineer|construction manager|geotechnical|surveyor)\b""") to 3.2,
            Regex("""(?i)\b(civil|construction|structural|geotechnical|quantity surveying|bim)\b""") to 2.0,
        ),
        JobDomain.CHEMICAL_ENGINEERING to listOf(
            Regex("""(?i)\b(chemical engineer|process engineer|reactor design|process safety)\b""") to 3.2,
            Regex("""(?i)\b(chemical engineering|process design|thermodynamics|fluid mechanics|mass transfer)\b""") to 2.0,
        ),
        JobDomain.ENERGY_RENEWABLE to listOf(
            Regex("""(?i)\b(renewable energy|solar engineer|wind turbine|energy storage|power systems engineer)\b""") to 3.2,
            Regex("""(?i)\b(solar|wind|renewable|energy storage|grid|photovoltaic)\b""") to 2.0,
        ),
        JobDomain.PHARMACEUTICAL_BIOTECH to listOf(
            Regex("""(?i)\b(pharmaceutical|biotech|clinical research associate|gmp|regulatory affairs)\b""") to 3.2,
            Regex("""(?i)\b(drug discovery|clinical trial|pharmacovigilance|biologics|biosimilar)\b""") to 2.0,
        ),
        JobDomain.BANKING_INSURANCE to listOf(
            Regex("""(?i)\b(banking|insurance|actuary|underwriter|risk analyst|credit analyst)\b""") to 3.2,
            Regex("""(?i)\b(bank|insurance|actuarial|risk management|underwriting|claims)\b""") to 2.0,
        ),
        JobDomain.MARKETING_COMMUNICATIONS to listOf(
            Regex("""(?i)\b(marketing manager|communications manager|brand manager|content strategist|seo specialist)\b""") to 3.2,
            Regex("""(?i)\b(marketing|communications|seo|content marketing|brand|campaign)\b""") to 2.0,
        ),
        JobDomain.HUMAN_RESOURCES to listOf(
            Regex("""(?i)\b(human resources|hr manager|talent acquisition|recruiter|people partner)\b""") to 3.2,
            Regex("""(?i)\b(hr|recruitment|talent|employee relations|hris|payroll)\b""") to 2.0,
        ),
        JobDomain.ADMINISTRATION_OPERATIONS to listOf(
            Regex("""(?i)\b(administrator|office manager|operations coordinator|administrative assistant)\b""") to 3.2,
            Regex("""(?i)\b(administration|office management|operations|facilities|scheduling)\b""") to 2.0,
        ),
        JobDomain.SUPPLY_CHAIN_PROCUREMENT to listOf(
            Regex("""(?i)\b(supply chain manager|procurement manager|sourcing specialist|purchasing)\b""") to 3.2,
            Regex("""(?i)\b(supply chain|procurement|sourcing|vendor management|inventory planning)\b""") to 2.0,
        ),
        JobDomain.LOGISTICS_TRANSPORTATION to listOf(
            Regex("""(?i)\b(logistics manager|transport planner|freight|warehouse manager|distribution)\b""") to 3.2,
            Regex("""(?i)\b(logistics|transportation|freight|warehouse|distribution|shipping)\b""") to 2.0,
        ),
        JobDomain.MANUFACTURING_QUALITY to listOf(
            Regex("""(?i)\b(manufacturing engineer|quality engineer|quality manager|production supervisor)\b""") to 3.2,
            Regex("""(?i)\b(manufacturing|quality assurance|quality control|iso 9001|lean|six sigma)\b""") to 2.0,
        ),
        JobDomain.AGRICULTURE_FOOD_SCIENCE to listOf(
            Regex("""(?i)\b(agronomist|food scientist|agricultural scientist|crop scientist)\b""") to 3.2,
            Regex("""(?i)\b(agriculture|agronomy|food science|crop|livestock|horticulture)\b""") to 2.0,
        ),
        JobDomain.HOSPITALITY_TOURISM to listOf(
            Regex("""(?i)\b(hotel manager|hospitality manager|tour guide|travel consultant)\b""") to 3.2,
            Regex("""(?i)\b(hospitality|tourism|hotel|travel|guest services)\b""") to 2.0,
        ),
        JobDomain.LEGAL_COMPLIANCE to listOf(
            Regex("""(?i)\b(lawyer|attorney|legal counsel|compliance officer|paralegal)\b""") to 3.2,
            Regex("""(?i)\b(legal|compliance|regulatory|contract law|gdpr|litigation)\b""") to 2.0,
        ),
        JobDomain.GOVERNMENT_PUBLIC_ADMIN to listOf(
            Regex("""(?i)\b(civil servant|public administrator|policy analyst|government officer)\b""") to 3.2,
            Regex("""(?i)\b(government|public administration|policy|civil service|public sector)\b""") to 2.0,
        ),
        JobDomain.NONPROFIT_DEVELOPMENT to listOf(
            Regex("""(?i)\b(nonprofit|ngo|development worker|humanitarian|charity manager)\b""") to 3.2,
            Regex("""(?i)\b(nonprofit|ngo|development|humanitarian|fundraising|community development)\b""") to 2.0,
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
        val regexHits = mutableMapOf<JobDomain, MutableSet<String>>()
        val taxonomyHits = mutableMapOf<JobDomain, MutableSet<String>>()

        for ((domain, rules) in WEIGHTED_RULES) {
            for ((chunkText, chunkWeight) in chunks) {
                if (chunkText.isBlank()) continue
                for ((regex, ruleWeight) in rules) {
                    val matches = regex.findAll(chunkText).map { it.value.lowercase() }.distinct().toList()
                    if (matches.isNotEmpty()) {
                        regexHits.getOrPut(domain) { mutableSetOf() } += matches
                        rawScores[domain] = (rawScores[domain] ?: 0.0) + matches.size * ruleWeight * chunkWeight
                    }
                }
            }
        }

        // The shared taxonomy keeps non-IT families visible even when a CV uses
        // abbreviations or synonyms that the regex rules do not name.
        for ((chunkText, chunkWeight) in chunks) {
            if (chunkText.isBlank()) continue
            for (concept in CvSkillTaxonomy.conceptsIn(chunkText)) {
                val domain = domainForFamily(concept.family) ?: continue
                taxonomyHits.getOrPut(domain) { mutableSetOf() } += concept.canonical.lowercase()
                rawScores[domain] = (rawScores[domain] ?: 0.0) + 1.25 * chunkWeight
            }
        }

        val hitsMap = mutableMapOf<JobDomain, Int>()
        val allDomains = rawScores.keys.toSet()
        for (domain in allDomains) {
            val regexCount = regexHits[domain].orEmpty().size
            val taxonomyCount = taxonomyHits[domain].orEmpty().size
            hitsMap[domain] = regexCount + taxonomyCount
        }

        val maxScore = rawScores.values.maxOrNull()?.takeIf { it > 0.0 } ?: 1.0
        val normalized = rawScores.entries
            .map { (d, s) -> d to (s / maxScore) }
            .sortedByDescending { it.second }

        return DomainOpinion(source = source, rankedDomains = normalized, evidenceHits = hitsMap)
    }

    private fun domainForFamily(family: CareerFamily): JobDomain? = when (family) {
        CareerFamily.ACADEMIC, CareerFamily.SCIENCE -> JobDomain.ACADEMIC_RESEARCH
        CareerFamily.ENVIRONMENTAL_CHEMISTRY -> JobDomain.ENVIRONMENTAL_HSE
        CareerFamily.HEALTHCARE_LIFE_SCIENCES -> JobDomain.HEALTHCARE_CLINICAL
        CareerFamily.ENGINEERING -> JobDomain.ENGINEERING_INDUSTRIAL
        CareerFamily.FINANCE_ACCOUNTING -> JobDomain.FINANCE_ACCOUNTING
        CareerFamily.BUSINESS_MANAGEMENT -> JobDomain.BUSINESS_MANAGEMENT
        CareerFamily.EDUCATION_TEACHING -> JobDomain.EDUCATION_TEACHING
        CareerFamily.LAB_TECHNICAL -> JobDomain.LAB_TECHNICAL
        CareerFamily.SKILLED_TRADES -> JobDomain.SKILLED_TRADES
        CareerFamily.AI_RESEARCH_COMPUTING -> JobDomain.AI_RESEARCH_COMPUTING
        CareerFamily.ELECTRICAL_ELECTRONICS -> JobDomain.ELECTRICAL_ELECTRONICS
        CareerFamily.MECHANICAL_INDUSTRIAL -> JobDomain.MECHANICAL_INDUSTRIAL
        CareerFamily.CIVIL_CONSTRUCTION -> JobDomain.CIVIL_CONSTRUCTION
        CareerFamily.CHEMICAL_ENGINEERING -> JobDomain.CHEMICAL_ENGINEERING
        CareerFamily.ENERGY_RENEWABLE -> JobDomain.ENERGY_RENEWABLE
        CareerFamily.PHARMACEUTICAL_BIOTECH -> JobDomain.PHARMACEUTICAL_BIOTECH
        CareerFamily.BANKING_INSURANCE -> JobDomain.BANKING_INSURANCE
        CareerFamily.MARKETING_COMMUNICATIONS -> JobDomain.MARKETING_COMMUNICATIONS
        CareerFamily.HUMAN_RESOURCES -> JobDomain.HUMAN_RESOURCES
        CareerFamily.ADMINISTRATION_OPERATIONS -> JobDomain.ADMINISTRATION_OPERATIONS
        CareerFamily.SUPPLY_CHAIN_PROCUREMENT -> JobDomain.SUPPLY_CHAIN_PROCUREMENT
        CareerFamily.LOGISTICS_TRANSPORTATION -> JobDomain.LOGISTICS_TRANSPORTATION
        CareerFamily.MANUFACTURING_QUALITY -> JobDomain.MANUFACTURING_QUALITY
        CareerFamily.AGRICULTURE_FOOD_SCIENCE -> JobDomain.AGRICULTURE_FOOD_SCIENCE
        CareerFamily.HOSPITALITY_TOURISM -> JobDomain.HOSPITALITY_TOURISM
        CareerFamily.LEGAL_COMPLIANCE -> JobDomain.LEGAL_COMPLIANCE
        CareerFamily.GOVERNMENT_PUBLIC_ADMIN -> JobDomain.GOVERNMENT_PUBLIC_ADMIN
        CareerFamily.NONPROFIT_DEVELOPMENT -> JobDomain.NONPROFIT_DEVELOPMENT
        // IT and data skills are already separated by the weighted rules.
        CareerFamily.IT_DATA_SOFTWARE, CareerFamily.OTHER -> null
    }
}
