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
        // Cloud & infra
        "hashicorp terraform" to "Terraform", "ansible" to "Ansible", "ansible automation" to "Ansible",
        "prometheus" to "Prometheus", "grafana" to "Grafana",
        "helm" to "Helm", "helm charts" to "Helm", "istio" to "Istio", "service mesh" to "Istio",
        // Data & ML
        "data build tool" to "dbt", "great expectations" to "Great Expectations", 
        "mlflow" to "MLflow", "weights & biases" to "Weights & Biases", "wandb" to "Weights & Biases",
        "w&b" to "Weights & Biases", "hugging face" to "Hugging Face", 
        "langchain" to "LangChain", "llamaindex" to "LlamaIndex",
        "llama index" to "LlamaIndex", "pytorch" to "PyTorch", "torch" to "PyTorch",
        "tensorflow" to "TensorFlow", "scikit-learn" to "scikit-learn", "sklearn" to "scikit-learn",
        "pandas" to "Pandas", "numpy" to "NumPy", "polars" to "Polars",
        // Backend / languages
        "go" to "Go", "golang" to "Go", "rust" to "Rust", "c#" to "C#", "csharp" to "C#",
        "c sharp" to "C#", ".net" to ".NET", "dotnet" to ".NET", "asp.net" to ".NET",
        "spring boot" to "Spring Boot", "node.js" to "Node.js",
        "nodejs" to "Node.js", "react" to "React", "reactjs" to "React",
        "react.js" to "React", "next.js" to "Next.js", "nextjs" to "Next.js",
        "vue" to "Vue", "vuejs" to "Vue", "vue.js" to "Vue", "angular" to "Angular",
        // Databases & messaging
        "mongodb" to "MongoDB", "mongo" to "MongoDB", "redis" to "Redis",
        "cassandra" to "Cassandra", "elasticsearch" to "Elasticsearch", 
        "rabbitmq" to "RabbitMQ", "pulsar" to "Pulsar",
        "clickhouse" to "ClickHouse",
        // Observability / security
        "opentelemetry" to "OpenTelemetry", "otel" to "OpenTelemetry", "sentry" to "Sentry",
        "datadog" to "Datadog", "splunk" to "Splunk", "owasp" to "OWASP",
        // Concepts
        "machine learning" to "Machine Learning", "ml" to "Machine Learning",
        "github actions" to "GitHub Actions", "gitlab ci" to "GitLab CI",
        "containerization" to "containerization", "prefect" to "Prefect", "dagster" to "Dagster",
        "apache spark" to "Spark", "apache kafka" to "Kafka",
    )

    fun canonical(raw: String): String {
        val collapsed = raw.replace(Regex("""\s+"""), " ").trim()
        return canonicalMap[collapsed.lowercase()] ?: collapsed
    }

    fun normalize(skills: List<String>): List<String> =
        skills.map { canonical(it) }.distinctBy { it.lowercase() }
}
