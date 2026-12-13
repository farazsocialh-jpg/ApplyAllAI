package com.jobradar.core.jobs

/**
 * Shared skill vocabulary and canonicalisation used by CV parsing and by the
 * Job Deep Dive gap analysis. Kept dependency-free so both `:core` and `:app`
 * can reuse it.
 */
object SkillLexicon {

    val canonicalMap: Map<String, String> = mapOf(
        "sql" to "SQL", "power bi" to "Power BI", "etl" to "ETL", "elt" to "ELT",
        "etl/elt" to "ETL/ELT", "ssis" to "SSIS", "ssrs" to "SSRS", "ci/cd" to "CI/CD",
        "aws" to "AWS", "gcp" to "GCP", "gcp bigquery" to "GCP BigQuery", "bigquery" to "BigQuery",
        "apache nifi" to "Apache NiFi", "nifi" to "Apache NiFi", "azure" to "Azure",
        "apache airflow" to "Apache Airflow", "airflow" to "Apache Airflow", "python" to "Python",
        "tableau" to "Tableau", "spark" to "Spark", "excel" to "Excel", "postgresql" to "PostgreSQL",
        "snowflake" to "Snowflake", "scala" to "Scala", "java" to "Java", "git" to "Git",
        "github" to "GitHub", "kafka" to "Kafka", "looker" to "Looker", "databricks" to "Databricks",
        "mysql" to "MySQL", "nosql" to "NoSQL", "javascript" to "JavaScript",
        "typescript" to "TypeScript", "kotlin" to "Kotlin", "docker" to "Docker",
        "kubernetes" to "Kubernetes", "terraform" to "Terraform", "pmp" to "PMP",
        "netsuite" to "NetSuite", "salesforce" to "Salesforce", "tax automation" to "Tax Automation",
        "powerbi" to "Power BI", "power query" to "Power Query", "dax" to "DAX",
        "dbt" to "dbt", "airbyte" to "Airbyte", "fivetran" to "Fivetran",
        "redshift" to "Redshift", "synapse" to "Synapse", "fabric" to "Microsoft Fabric",
    )

    fun canonical(raw: String): String {
        val collapsed = raw.replace(Regex("""\s+"""), " ").trim()
        return canonicalMap[collapsed.lowercase()] ?: collapsed
    }

    fun normalize(skills: List<String>): List<String> =
        skills.map { canonical(it) }.distinctBy { it.lowercase() }
}
