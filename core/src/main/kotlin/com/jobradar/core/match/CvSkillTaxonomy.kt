package com.jobradar.core.match

/** Broad career families for CV domain intelligence. */
enum class CareerFamily(val label: String) {
    ACADEMIC("Academic and research"),
    SCIENCE("Scientific research"),
    ENVIRONMENTAL_CHEMISTRY("Environmental sciences and chemistry"),
    HEALTHCARE_LIFE_SCIENCES("Healthcare and life sciences"),
    ENGINEERING("Engineering"),
    FINANCE_ACCOUNTING("Finance and accounting"),
    BUSINESS_MANAGEMENT("Business and management"),
    EDUCATION_TEACHING("Education and teaching"),
    LAB_TECHNICAL("Laboratory and technical"),
    IT_DATA_SOFTWARE("IT, data and software"),
    SKILLED_TRADES("Skilled trades"),
    AI_RESEARCH_COMPUTING("AI and research computing"),
    ELECTRICAL_ELECTRONICS("Electrical and electronics"),
    MECHANICAL_INDUSTRIAL("Mechanical and industrial"),
    CIVIL_CONSTRUCTION("Civil and construction"),
    CHEMICAL_ENGINEERING("Chemical engineering"),
    ENERGY_RENEWABLE("Energy and renewable energy"),
    PHARMACEUTICAL_BIOTECH("Pharmaceutical and biotechnology"),
    BANKING_INSURANCE("Banking and insurance"),
    MARKETING_COMMUNICATIONS("Marketing and communications"),
    HUMAN_RESOURCES("Human resources"),
    ADMINISTRATION_OPERATIONS("Administration and operations"),
    SUPPLY_CHAIN_PROCUREMENT("Supply chain and procurement"),
    LOGISTICS_TRANSPORTATION("Logistics and transportation"),
    MANUFACTURING_QUALITY("Manufacturing and quality"),
    AGRICULTURE_FOOD_SCIENCE("Agriculture and food science"),
    HOSPITALITY_TOURISM("Hospitality and tourism"),
    LEGAL_COMPLIANCE("Legal and compliance"),
    GOVERNMENT_PUBLIC_ADMIN("Government and public administration"),
    NONPROFIT_DEVELOPMENT("Nonprofit and development"),
    OTHER("Other professional"),
}

/**
 * One canonical skill concept. Aliases are true synonyms only. Related
 * concepts stay in [related] and are never treated as the same skill.
 */
data class SkillTerm(
    val canonical: String,
    val family: CareerFamily,
    val aliases: List<String> = emptyList(),
    val related: List<String> = emptyList(),
)

/**
 * Maintainable CV skill taxonomy shared by reconciliation and domain analysis.
 *
 * Add a row to [terms] to support another profession. Keep aliases for real
 * synonyms; put adjacent or associated tools and methods in [related].
 */
object CvSkillTaxonomy {

    val terms: List<SkillTerm> = listOf(
        // Environmental, chemistry and laboratory methods.
        SkillTerm(
            "FTIR", CareerFamily.ENVIRONMENTAL_CHEMISTRY,
            aliases = listOf("ftir spectroscopy", "fourier transform infrared spectroscopy", "fourier transform infrared"),
            related = listOf("Infrared spectroscopy", "Spectroscopy"),
        ),
        SkillTerm(
            "XRD", CareerFamily.ENVIRONMENTAL_CHEMISTRY,
            aliases = listOf("x-ray diffraction", "x ray diffraction", "xrd analysis"),
            related = listOf("Crystallography", "Materials characterisation"),
        ),
        SkillTerm(
            "SEM-EDX", CareerFamily.ENVIRONMENTAL_CHEMISTRY,
            aliases = listOf("sem edx", "sem/edx", "scanning electron microscopy with energy dispersive x-ray spectroscopy"),
            related = listOf("Electron microscopy", "Elemental analysis"),
        ),
        SkillTerm(
            "GC-MS", CareerFamily.ENVIRONMENTAL_CHEMISTRY,
            aliases = listOf("gc ms", "gc/ms", "gas chromatography mass spectrometry", "gas chromatography-mass spectrometry"),
            related = listOf("Gas chromatography", "Mass spectrometry"),
        ),
        SkillTerm(
            "HPLC", CareerFamily.ENVIRONMENTAL_CHEMISTRY,
            aliases = listOf("high performance liquid chromatography", "high-performance liquid chromatography"),
            related = listOf("Liquid chromatography", "Chromatography"),
        ),
        SkillTerm(
            "AAS", CareerFamily.ENVIRONMENTAL_CHEMISTRY,
            aliases = listOf("atomic absorption spectroscopy", "atomic absorption spectrometry"),
            related = listOf("Spectroscopy", "Metal analysis"),
        ),
        SkillTerm(
            "Environmental remediation", CareerFamily.ENVIRONMENTAL_CHEMISTRY,
            aliases = listOf("site remediation", "contaminated site remediation"),
            related = listOf("Soil treatment", "Groundwater treatment"),
        ),
        SkillTerm(
            "Wastewater treatment", CareerFamily.ENVIRONMENTAL_CHEMISTRY,
            aliases = listOf("waste water treatment", "effluent treatment", "wastewater processing"),
            related = listOf("Water quality", "Environmental monitoring"),
        ),
        SkillTerm(
            "Biofuel research", CareerFamily.ENVIRONMENTAL_CHEMISTRY,
            aliases = listOf("biofuel production", "bioenergy research", "biodiesel research"),
            related = listOf("Renewable energy", "Biomass conversion"),
        ),
        SkillTerm("Water quality monitoring", CareerFamily.ENVIRONMENTAL_CHEMISTRY, related = listOf("Environmental monitoring")),
        SkillTerm("OHSMS", CareerFamily.ENVIRONMENTAL_CHEMISTRY, aliases = listOf("occupational health and safety management system"), related = listOf("HSE")),
        SkillTerm("ArcGIS", CareerFamily.ENVIRONMENTAL_CHEMISTRY, aliases = listOf("arc gis"), related = listOf("Geographic information systems")),
        SkillTerm("GLP", CareerFamily.LAB_TECHNICAL, aliases = listOf("good laboratory practice"), related = listOf("Laboratory quality")),
        SkillTerm("ISO 17025", CareerFamily.LAB_TECHNICAL, aliases = listOf("iso/iec 17025"), related = listOf("Laboratory accreditation")),
        SkillTerm("LIMS", CareerFamily.LAB_TECHNICAL, aliases = listOf("laboratory information management system"), related = listOf("Laboratory data management")),
        SkillTerm("Sample preparation", CareerFamily.LAB_TECHNICAL, related = listOf("Analytical chemistry")),
        SkillTerm("Titration", CareerFamily.LAB_TECHNICAL, related = listOf("Analytical chemistry")),
        SkillTerm("Calibration", CareerFamily.LAB_TECHNICAL, related = listOf("Instrument maintenance")),
        SkillTerm("Quality control", CareerFamily.LAB_TECHNICAL, aliases = listOf("qc"), related = listOf("Quality assurance")),
        SkillTerm("Laboratory safety", CareerFamily.LAB_TECHNICAL, related = listOf("Biosafety")),

        // Life sciences and healthcare.
        SkillTerm("Clinical assessment", CareerFamily.HEALTHCARE_LIFE_SCIENCES, aliases = listOf("clinical evaluation"), related = listOf("Patient care")),
        SkillTerm("Patient care", CareerFamily.HEALTHCARE_LIFE_SCIENCES, related = listOf("Clinical care")),
        SkillTerm("Electronic health records", CareerFamily.HEALTHCARE_LIFE_SCIENCES, aliases = listOf("ehr", "emr", "electronic medical records"), related = listOf("Clinical documentation")),
        SkillTerm("Pharmacology", CareerFamily.HEALTHCARE_LIFE_SCIENCES, related = listOf("Pharmacy")),
        SkillTerm("Clinical trials", CareerFamily.HEALTHCARE_LIFE_SCIENCES, aliases = listOf("clinical research"), related = listOf("Regulatory affairs")),
        SkillTerm("Molecular biology", CareerFamily.HEALTHCARE_LIFE_SCIENCES, related = listOf("Genetics")),
        SkillTerm("Cell culture", CareerFamily.HEALTHCARE_LIFE_SCIENCES, related = listOf("Biotechnology")),
        SkillTerm("PCR", CareerFamily.HEALTHCARE_LIFE_SCIENCES, aliases = listOf("polymerase chain reaction"), related = listOf("Molecular diagnostics")),
        SkillTerm("Biosafety", CareerFamily.HEALTHCARE_LIFE_SCIENCES, related = listOf("Laboratory safety")),

        // Engineering and trades.
        SkillTerm("AutoCAD", CareerFamily.ENGINEERING, aliases = listOf("auto cad"), related = listOf("CAD")),
        SkillTerm("SolidWorks", CareerFamily.ENGINEERING, aliases = listOf("solid works"), related = listOf("CAD")),
        SkillTerm("PLC", CareerFamily.ENGINEERING, aliases = listOf("programmable logic controller"), related = listOf("Industrial automation")),
        SkillTerm("SCADA", CareerFamily.ENGINEERING, related = listOf("Industrial control systems")),
        SkillTerm("Finite element analysis", CareerFamily.ENGINEERING, aliases = listOf("fea"), related = listOf("Simulation")),
        SkillTerm("HVAC", CareerFamily.SKILLED_TRADES, aliases = listOf("heating ventilation and air conditioning"), related = listOf("Building services")),
        SkillTerm("Welding", CareerFamily.SKILLED_TRADES, related = listOf("Fabrication")),
        SkillTerm("CNC machining", CareerFamily.SKILLED_TRADES, aliases = listOf("cnc", "cnc operation"), related = listOf("Machining")),
        SkillTerm("Electrical wiring", CareerFamily.SKILLED_TRADES, aliases = listOf("electrical installation"), related = listOf("Electrical maintenance")),
        SkillTerm("Plumbing", CareerFamily.SKILLED_TRADES, related = listOf("Pipefitting")),
        SkillTerm("Preventive maintenance", CareerFamily.SKILLED_TRADES, aliases = listOf("planned maintenance"), related = listOf("Maintenance planning")),

        // IT, data and software.
        SkillTerm("SQL", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Databases")),
        SkillTerm("Python", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Programming")),
        SkillTerm("Java", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Programming")),
        SkillTerm("Kotlin", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Android development")),
        SkillTerm("JavaScript", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("js"), related = listOf("Web development")),
        SkillTerm("TypeScript", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("ts"), related = listOf("Web development")),
        SkillTerm("Power BI", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("powerbi"), related = listOf("Business intelligence")),
        SkillTerm("Tableau", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Business intelligence")),
        SkillTerm("Snowflake", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Cloud data warehouse")),
        SkillTerm("BigQuery", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("gcp bigquery", "google bigquery"), related = listOf("Cloud data warehouse")),
        SkillTerm("dbt", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Data transformation")),
        SkillTerm("Apache Airflow", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("airflow"), related = listOf("Workflow orchestration")),
        SkillTerm("Apache Spark", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("spark"), related = listOf("Big data processing")),
        SkillTerm("Apache NiFi", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("nifi"), related = listOf("Data flow")),
        SkillTerm("Kafka", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("apache kafka"), related = listOf("Event streaming")),
        SkillTerm("PostgreSQL", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("postgres"), related = listOf("Relational databases")),
        SkillTerm("ETL", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Data integration")),
        SkillTerm("ELT", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Data integration")),
        SkillTerm("Docker", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Containers")),
        SkillTerm("Kubernetes", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("k8s"), related = listOf("Container orchestration")),
        SkillTerm("Terraform", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Infrastructure as code")),
        SkillTerm("AWS", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("amazon web services"), related = listOf("Cloud computing")),
        SkillTerm("Azure", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("microsoft azure"), related = listOf("Cloud computing")),
        SkillTerm("GCP", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("google cloud platform"), related = listOf("Cloud computing")),
        // Cloud & infra
        SkillTerm("Terraform", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Infrastructure as code")),
        SkillTerm("Ansible", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Configuration management")),
        SkillTerm("Prometheus", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Monitoring")),
        SkillTerm("Grafana", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Visualisation")),
        SkillTerm("Helm", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Kubernetes")),
        SkillTerm("Istio", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Service mesh")),
        // Data & ML
        SkillTerm("Airbyte", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Data integration")),
        SkillTerm("Fivetran", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Data integration")),
        SkillTerm("Great Expectations", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("ge"), related = listOf("Data quality")),
        SkillTerm("MLflow", CareerFamily.IT_DATA_SOFTWARE, related = listOf("MLOps")),
        SkillTerm("Weights & Biases", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("wandb", "w&b"), related = listOf("Experiment tracking")),
        SkillTerm("Hugging Face", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("hf", "transformers"), related = listOf("NLP")),
        SkillTerm("LangChain", CareerFamily.IT_DATA_SOFTWARE, related = listOf("LLM applications")),
        SkillTerm("LlamaIndex", CareerFamily.IT_DATA_SOFTWARE, related = listOf("LLM applications")),
        SkillTerm("PyTorch", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("torch"), related = listOf("Deep learning")),
        SkillTerm("TensorFlow", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Deep learning")),
        SkillTerm("scikit-learn", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("sklearn"), related = listOf("Machine learning")),
        SkillTerm("Pandas", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Data analysis")),
        SkillTerm("NumPy", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Numerical computing")),
        SkillTerm("Polars", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Data analysis")),
        // Backend / languages
        SkillTerm("Go", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("golang"), related = listOf("Backend development")),
        SkillTerm("Rust", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Systems programming")),
        SkillTerm("C#", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("csharp", "c sharp"), related = listOf("Backend development")),
        SkillTerm(".NET", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("dotnet", "asp.net"), related = listOf("Backend development")),
        SkillTerm("Spring Boot", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("spring"), related = listOf("Java backend")),
        SkillTerm("Node.js", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("nodejs", "node"), related = listOf("Backend development")),
        SkillTerm("React", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("reactjs", "react.js"), related = listOf("Frontend development")),
        SkillTerm("Next.js", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("nextjs"), related = listOf("Frontend development")),
        SkillTerm("Vue", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("vuejs", "vue.js"), related = listOf("Frontend development")),
        SkillTerm("Angular", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Frontend development")),
        // Databases & messaging
        SkillTerm("MongoDB", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("mongo"), related = listOf("NoSQL databases")),
        SkillTerm("Redis", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Caching")),
        SkillTerm("Cassandra", CareerFamily.IT_DATA_SOFTWARE, related = listOf("NoSQL databases")),
        SkillTerm("Elasticsearch", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("elastic", "elk"), related = listOf("Search")),
        SkillTerm("RabbitMQ", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Messaging")),
        SkillTerm("Pulsar", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Messaging")),
        SkillTerm("ClickHouse", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Analytics database")),
        // Observability / security
        SkillTerm("OpenTelemetry", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("otel"), related = listOf("Observability")),
        SkillTerm("Sentry", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Error tracking")),
        SkillTerm("Datadog", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Observability")),
        SkillTerm("Splunk", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Log analysis")),
        SkillTerm("OWASP", CareerFamily.IT_DATA_SOFTWARE, related = listOf("Security")),
        SkillTerm("Machine Learning", CareerFamily.IT_DATA_SOFTWARE, aliases = listOf("ml"), related = listOf("AI")),
        SkillTerm("GitHub Actions", CareerFamily.IT_DATA_SOFTWARE, related = listOf("CI/CD")),
        SkillTerm("GitLab CI", CareerFamily.IT_DATA_SOFTWARE, related = listOf("CI/CD")),

        // Finance, business, education and academic work.
        SkillTerm("IFRS", CareerFamily.FINANCE_ACCOUNTING, related = listOf("Financial reporting")),
        SkillTerm("GAAP", CareerFamily.FINANCE_ACCOUNTING, related = listOf("Financial reporting")),
        SkillTerm("Financial modelling", CareerFamily.FINANCE_ACCOUNTING, aliases = listOf("financial modeling"), related = listOf("Forecasting")),
        SkillTerm("Auditing", CareerFamily.FINANCE_ACCOUNTING, aliases = listOf("audit"), related = listOf("Internal controls")),
        SkillTerm("Taxation", CareerFamily.FINANCE_ACCOUNTING, related = listOf("Tax compliance")),
        SkillTerm("Bookkeeping", CareerFamily.FINANCE_ACCOUNTING, related = listOf("Accounting")),
        SkillTerm("Project management", CareerFamily.BUSINESS_MANAGEMENT, aliases = listOf("project delivery"), related = listOf("Programme management")),
        SkillTerm("PMP", CareerFamily.BUSINESS_MANAGEMENT, aliases = listOf("project management professional"), related = listOf("Project management")),
        SkillTerm("Stakeholder management", CareerFamily.BUSINESS_MANAGEMENT, aliases = listOf("stakeholder engagement"), related = listOf("Communication")),
        SkillTerm("Budget management", CareerFamily.BUSINESS_MANAGEMENT, aliases = listOf("budgeting"), related = listOf("Financial planning")),
        SkillTerm("Supply chain management", CareerFamily.BUSINESS_MANAGEMENT, aliases = listOf("supply chain"), related = listOf("Logistics")),
        SkillTerm("Curriculum development", CareerFamily.EDUCATION_TEACHING, related = listOf("Instructional design")),
        SkillTerm("Pedagogy", CareerFamily.EDUCATION_TEACHING, aliases = listOf("teaching methods"), related = listOf("Teaching")),
        SkillTerm("Lesson planning", CareerFamily.EDUCATION_TEACHING, related = listOf("Teaching")),
        SkillTerm("Scientific writing", CareerFamily.SCIENCE, aliases = listOf("research writing"), related = listOf("Academic publishing")),
        SkillTerm("Grant writing", CareerFamily.SCIENCE, aliases = listOf("research proposal writing"), related = listOf("Research funding")),
        SkillTerm("Peer review", CareerFamily.ACADEMIC, related = listOf("Academic publishing")),
        SkillTerm("Literature review", CareerFamily.ACADEMIC, aliases = listOf("systematic review"), related = listOf("Research methods")),
        SkillTerm("Research supervision", CareerFamily.ACADEMIC, aliases = listOf("student supervision"), related = listOf("Mentoring")),

        // Marketing and communications.
        SkillTerm("SEO", CareerFamily.MARKETING_COMMUNICATIONS, aliases = listOf("search engine optimisation", "search engine optimization"), related = listOf("Digital marketing")),
        SkillTerm("SEM", CareerFamily.MARKETING_COMMUNICATIONS, aliases = listOf("search engine marketing"), related = listOf("Paid search")),
        SkillTerm("Google Analytics", CareerFamily.MARKETING_COMMUNICATIONS, related = listOf("Web analytics")),
        SkillTerm("HubSpot", CareerFamily.MARKETING_COMMUNICATIONS, related = listOf("Marketing automation")),
        SkillTerm("Content Strategy", CareerFamily.MARKETING_COMMUNICATIONS, related = listOf("Content marketing")),
        SkillTerm("Brand Management", CareerFamily.MARKETING_COMMUNICATIONS, related = listOf("Branding")),
        SkillTerm("Social Media Marketing", CareerFamily.MARKETING_COMMUNICATIONS, related = listOf("Digital marketing")),
        SkillTerm("Copywriting", CareerFamily.MARKETING_COMMUNICATIONS, related = listOf("Content creation")),
        SkillTerm("Marketing Automation", CareerFamily.MARKETING_COMMUNICATIONS, related = listOf("Campaign management")),

        // Human resources.
        SkillTerm("Talent Acquisition", CareerFamily.HUMAN_RESOURCES, related = listOf("Recruitment")),
        SkillTerm("Employee Relations", CareerFamily.HUMAN_RESOURCES, related = listOf("HR")),
        SkillTerm("HRIS", CareerFamily.HUMAN_RESOURCES, aliases = listOf("human resource information system"), related = listOf("HR systems")),
        SkillTerm("Workday (HR)", CareerFamily.HUMAN_RESOURCES, aliases = listOf("workday"), related = listOf("HR systems")),
        SkillTerm("Performance Management", CareerFamily.HUMAN_RESOURCES, related = listOf("HR")),
        SkillTerm("Compensation & Benefits", CareerFamily.HUMAN_RESOURCES, aliases = listOf("compensation and benefits"), related = listOf("HR")),
        SkillTerm("DEI", CareerFamily.HUMAN_RESOURCES, aliases = listOf("diversity equity inclusion"), related = listOf("Inclusion")),

        // Legal and compliance.
        SkillTerm("Contract Law", CareerFamily.LEGAL_COMPLIANCE, related = listOf("Legal drafting")),
        SkillTerm("GDPR", CareerFamily.LEGAL_COMPLIANCE, related = listOf("Data privacy")),
        SkillTerm("Compliance Monitoring", CareerFamily.LEGAL_COMPLIANCE, related = listOf("Compliance")),
        SkillTerm("Legal Research", CareerFamily.LEGAL_COMPLIANCE, related = listOf("Legal analysis")),
        SkillTerm("Intellectual Property", CareerFamily.LEGAL_COMPLIANCE, aliases = listOf("ip"), related = listOf("Patents")),
        SkillTerm("Regulatory Affairs", CareerFamily.LEGAL_COMPLIANCE, related = listOf("Compliance")),

        // Supply chain and procurement.
        SkillTerm("SAP MM", CareerFamily.SUPPLY_CHAIN_PROCUREMENT, related = listOf("Procurement")),
        SkillTerm("Oracle Procurement", CareerFamily.SUPPLY_CHAIN_PROCUREMENT, related = listOf("Procurement")),
        SkillTerm("Inventory Management", CareerFamily.SUPPLY_CHAIN_PROCUREMENT, related = listOf("Stock control")),
        SkillTerm("Demand Planning", CareerFamily.SUPPLY_CHAIN_PROCUREMENT, related = listOf("Forecasting")),
        SkillTerm("Supplier Management", CareerFamily.SUPPLY_CHAIN_PROCUREMENT, related = listOf("Vendor management")),
        SkillTerm("Logistics Coordination", CareerFamily.SUPPLY_CHAIN_PROCUREMENT, related = listOf("Logistics")),

        // Finance and accounting (extra).
        SkillTerm("FP&A", CareerFamily.FINANCE_ACCOUNTING, aliases = listOf("financial planning and analysis"), related = listOf("Finance")),
        SkillTerm("QuickBooks", CareerFamily.FINANCE_ACCOUNTING, related = listOf("Accounting software")),
        SkillTerm("Xero", CareerFamily.FINANCE_ACCOUNTING, related = listOf("Accounting software")),
        SkillTerm("SAP FI", CareerFamily.FINANCE_ACCOUNTING, related = listOf("Financial accounting")),
        SkillTerm("Oracle Financials", CareerFamily.FINANCE_ACCOUNTING, related = listOf("Financial accounting")),
        SkillTerm("Tax Compliance", CareerFamily.FINANCE_ACCOUNTING, related = listOf("Taxation")),

        // Product and design (under business management).
        SkillTerm("Product Management", CareerFamily.BUSINESS_MANAGEMENT, related = listOf("Product strategy")),
        SkillTerm("Roadmapping", CareerFamily.BUSINESS_MANAGEMENT, related = listOf("Product planning")),
        SkillTerm("User Research", CareerFamily.BUSINESS_MANAGEMENT, related = listOf("UX research")),
        SkillTerm("Figma", CareerFamily.BUSINESS_MANAGEMENT, related = listOf("UI design")),
        SkillTerm("UX Design", CareerFamily.BUSINESS_MANAGEMENT, aliases = listOf("user experience design"), related = listOf("Design")),
        SkillTerm("Wireframing", CareerFamily.BUSINESS_MANAGEMENT, related = listOf("Prototyping")),
        SkillTerm("A/B Testing", CareerFamily.BUSINESS_MANAGEMENT, aliases = listOf("ab testing"), related = listOf("Experimentation")),
        SkillTerm("JTBD", CareerFamily.BUSINESS_MANAGEMENT, aliases = listOf("jobs to be done"), related = listOf("Product discovery")),

        // AI research and computing.
        SkillTerm("Prompt Engineering", CareerFamily.AI_RESEARCH_COMPUTING, related = listOf("LLM")),
        SkillTerm("RAG", CareerFamily.AI_RESEARCH_COMPUTING, aliases = listOf("retrieval augmented generation"), related = listOf("LLM")),
        SkillTerm("Fine-tuning", CareerFamily.AI_RESEARCH_COMPUTING, related = listOf("Model training")),
        SkillTerm("Vector Databases", CareerFamily.AI_RESEARCH_COMPUTING, related = listOf("Embeddings")),
        SkillTerm("LLM Evaluation", CareerFamily.AI_RESEARCH_COMPUTING, related = listOf("Model evaluation")),
        SkillTerm("MLOps", CareerFamily.AI_RESEARCH_COMPUTING, related = listOf("ML infrastructure")),
    )

    private val byKey: Map<String, SkillTerm> = buildMap {
        terms.forEach { term ->
            put(key(term.canonical), term)
            term.aliases.forEach { alias -> put(key(alias), term) }
        }
    }

    private val aliases: List<Pair<String, SkillTerm>> = terms
        .flatMap { term -> (listOf(term.canonical) + term.aliases).map { it to term } }
        .sortedByDescending { (name, _) -> name.length }

    /** Aho-Corasick recogniser over every canonical name and alias. */
    private val conceptRecogniser: AhoCorasick = AhoCorasick.build(
        terms.flatMap { term ->
            (listOf(term.canonical) + term.aliases).map { name -> name to term.canonical }
        }.distinctBy { it.first.lowercase().trim() },
    )

    /** Returns the canonical concept for an exact skill name or a known synonym. */
    fun find(raw: String): SkillTerm? = byKey[key(raw)]

    /** Canonical label for a skill. Unknown labels keep their own wording. */
    fun normalize(raw: String): String {
        val tidy = raw.trim().replace(Regex("""\s+"""), " ")
        if (tidy.isEmpty()) return ""
        return find(tidy)?.canonical ?: tidy
    }

    fun normalizeList(values: List<String>): List<String> = values
        .map(::normalize)
        .filter { it.isNotBlank() }
        .distinctBy { it.lowercase() }

    /** Concepts that appear as words or phrases in free text. */
    fun conceptsIn(text: String): List<SkillTerm> {
        if (text.isBlank()) return emptyList()
        val found = linkedMapOf<String, SkillTerm>()
        val byCanonical = terms.associateBy { it.canonical }
        for (hit in conceptRecogniser.findWholeWords(text)) {
            val term = byCanonical[hit.value] ?: continue
            if (term.canonical.length < 2) continue
            found.putIfAbsent(term.canonical.lowercase(), term)
        }
        return found.values.toList()
    }

    /** Related concepts are suggestions, never verified skills. */
    fun relatedNames(raw: String): List<String> = find(raw)?.related.orEmpty()

    fun familyFor(raw: String): CareerFamily? = find(raw)?.family

    private fun key(value: String): String = value
        .trim()
        .lowercase()
        .replace(Regex("""\s+"""), " ")
}
