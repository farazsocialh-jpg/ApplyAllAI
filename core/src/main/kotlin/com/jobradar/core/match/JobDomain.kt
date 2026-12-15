package com.jobradar.core.match

/**
 * Coarse career domain used by [CvDomainConsensus] to reconcile the
 * structured-extractor opinion with the independent raw-text opinion.
 *
 * Values mirror the domain buckets referenced by the consensus rules.
 */
enum class JobDomain {
    ACADEMIC_RESEARCH,
    ENVIRONMENTAL_HSE,
    DATA_BI,
    SOFTWARE_ENG,
    ENGINEERING_INDUSTRIAL,
    HEALTHCARE_CLINICAL,
    LIFE_SCIENCES,
    LAB_TECHNICAL,
    FINANCE_ACCOUNTING,
    BUSINESS_MANAGEMENT,
    SALES_MARKETING,
    OPERATIONS_HR,
    EDUCATION_TEACHING,
    SKILLED_TRADES,
    GENERAL,
}
