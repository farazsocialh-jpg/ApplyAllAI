package com.jobradar.app.data

import com.jobradar.app.BuildConfig

import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.ScamSignal
import com.jobradar.core.trust.TrustDraft

/**
 * Offline demo fixtures.
 *
 * Phase 1's discovery workers (Tier 1-3 ATS/sitemap collection) live on the FastAPI
 * side and are not part of this Android increment. Until they exist the app runs on
 * these clearly-labelled demo listings so the radar, trust gate, outbox and Direct
 * Apply loop can be exercised end to end. The employers, links and listings are
 * invented and the URLs are example.com placeholders, never real postings.
 */
object DemoData {

    val DEMO_NOTICE: String = if (BuildConfig.DEBUG) "Demo listings · not real postings · discovery workers land in the backend increment" else ""

    val personas: List<Persona> = if (BuildConfig.DEBUG) listOf(
        Persona(
            id = "p-staff-backend",
            name = "Staff Backend Engineer",
            targetTitles = listOf("Staff Software Engineer", "Backend Engineer", "Senior Backend Engineer"),
            seniority = "Staff",
            location = "Berlin",
            workMode = "Remote",
            employmentTypes = setOf("Full-Time"),
            salaryFloor = 95_000,
            demandSkills = listOf(
                "kotlin", "postgresql", "kubernetes", "system design", "event-driven architecture",
                "terraform", "observability", "api design", "java", "go",
            ),
        ),
        Persona(
            id = "p-fractional-lead",
            name = "Fractional Engineering Lead",
            targetTitles = listOf("Fractional CTO", "Fractional Engineering Lead", "Engineering Manager"),
            seniority = "Lead",
            location = "Remote",
            workMode = "Remote",
            employmentTypes = setOf("Fractional"),
            salaryFloor = null,
            demandSkills = listOf(
                "engineering leadership", "system design", "kotlin", "hiring", "architecture",
                "mentoring", "api design", "postgresql",
            ),
        ),
    ) else emptyList()

    val listings: List<Listing> = if (BuildConfig.DEBUG) listOf(
        Listing(
            id = "job-northwind-staff-backend",
            title = "Staff Backend Engineer, Billing",
            employer = "Northwind Labs",
            location = "Berlin",
            remote = true,
            employmentType = "Full-Time",
            salaryMin = 110_000,
            salaryMax = 132_000,
            description = "Own the billing platform end to end. Kotlin services on Kubernetes, " +
                "PostgreSQL with strict schema migrations, event-driven architecture through Kafka. " +
                "You will lead system design reviews, improve observability, and pair with product " +
                "on pricing experiments.",
            skills = listOf("kotlin", "postgresql", "kubernetes", "system design", "observability"),
            postedHoursAgo = 5.0,
            sourceTier = 1,
            sourceLabel = "Greenhouse JSON · careers.northwindlabs.example",
            applyUrl = "https://example.com/careers/northwind-staff-backend",
            trust = TrustDraft(
                employer = EmployerLegitimacy.CONFIRMED,
                listing = ListingAuthenticity.OFFICIAL_DIRECT,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                evidence = listOf(
                    "Posting served from the employer's own careers domain",
                    "ATS-issued posting ID and canonical URL match",
                    "TLS redirect chain resolves on the official host",
                ),
            ),
        ),
        Listing(
            id = "job-helios-senior-backend",
            title = "Senior Backend Engineer",
            employer = "Helios Freight",
            location = "Remote (EU)",
            remote = true,
            employmentType = "Full-Time",
            salaryMin = 95_000,
            salaryMax = 115_000,
            description = "Scale the freight dispatch backend. Kotlin, PostgreSQL, event-driven " +
                "workflows and a strong observability culture. API design ownership across two squads.",
            skills = listOf("kotlin", "postgresql", "event-driven architecture", "api design", "observability"),
            postedHoursAgo = 20.0,
            sourceTier = 1,
            sourceLabel = "Lever API · jobs.heliosfreight.example",
            applyUrl = "https://example.com/jobs/helios-senior-backend",
            trust = TrustDraft(
                employer = EmployerLegitimacy.CONFIRMED,
                listing = ListingAuthenticity.CORROBORATED_BOARD,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                evidence = listOf(
                    "Same role corroborated on the employer careers page",
                    "Form host matches the ATS tenant",
                ),
            ),
        ),
        Listing(
            id = "job-brightline-fractional",
            title = "Fractional Backend Consultant",
            employer = "Brightline Studio",
            location = "Remote",
            remote = true,
            employmentType = "Fractional",
            salaryMin = 5_000,
            salaryMax = 7_500,
            description = "Two days a week shaping the API and data model for a small product team. " +
                "Kotlin, PostgreSQL, pragmatic system design.",
            skills = listOf("kotlin", "postgresql", "api design", "system design"),
            postedHoursAgo = 12.0,
            sourceTier = 2,
            sourceLabel = "Public board feed · jobs.brightline.example",
            applyUrl = "https://example.com/jobs/brightline-fractional",
            trust = TrustDraft(
                employer = EmployerLegitimacy.PROBABLE,
                listing = ListingAuthenticity.PLAUSIBLE,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                evidence = listOf("Board account with a public company profile, not yet cross-checked"),
            ),
        ),
        Listing(
            id = "job-kite-platform-backend",
            title = "Backend Engineer, Platform",
            employer = "Kite Systems",
            location = "Munich",
            remote = false,
            employmentType = "Full-Time",
            salaryMin = 90_000,
            salaryMax = 105_000,
            description = "Platform team building tenant isolation and schema tooling. Kotlin, " +
                "PostgreSQL, Terraform and a Kubernetes-heavy deployment story.",
            skills = listOf("kotlin", "postgresql", "terraform", "kubernetes"),
            postedHoursAgo = 70.0,
            sourceTier = 1,
            sourceLabel = "Ashby JSON · jobs.kitesystems.example",
            applyUrl = "https://example.com/jobs/kite-platform-backend",
            trust = TrustDraft(
                employer = EmployerLegitimacy.CONFIRMED,
                listing = ListingAuthenticity.CORROBORATED_BOARD,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                evidence = listOf("Role mirrored on the official careers page"),
            ),
        ),
        Listing(
            id = "job-arcadia-data-staff",
            title = "Staff Software Engineer, Data Platform",
            employer = "Arcadia Analytics",
            location = "Remote",
            remote = true,
            employmentType = "Full-Time",
            salaryMin = 130_000,
            salaryMax = 150_000,
            description = "Data platform ownership: streaming ingestion, Go and Kotlin services, " +
                "PostgreSQL and Iceberg. Observability and cost control are first-class.",
            skills = listOf("go", "kotlin", "postgresql", "observability", "system design"),
            postedHoursAgo = 9.0,
            sourceTier = 1,
            sourceLabel = "Workday XML · careers.arcadia.example",
            applyUrl = "https://example.com/careers/arcadia-data-staff",
            trust = TrustDraft(
                employer = EmployerLegitimacy.CONFIRMED,
                listing = ListingAuthenticity.OFFICIAL_DIRECT,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                evidence = listOf("Official careers domain", "Stable posting ID across two crawls"),
            ),
            visaSponsorship = false,
        ),
        Listing(
            id = "job-orbit-principal-payments",
            title = "Principal Engineer, Payments",
            employer = "Orbit Pay",
            location = "Remote",
            remote = true,
            employmentType = "Full-Time",
            salaryMin = 140_000,
            salaryMax = 170_000,
            description = "Principal-level technical direction for the payments core. Java and " +
                "Kotlin, PostgreSQL, system design across four teams.",
            skills = listOf("java", "kotlin", "postgresql", "system design"),
            postedHoursAgo = 30.0,
            sourceTier = 1,
            sourceLabel = "Greenhouse JSON · careers.orbitpay.example",
            applyUrl = "https://example.com/careers/orbit-principal-payments",
            trust = TrustDraft(
                employer = EmployerLegitimacy.CONFIRMED,
                listing = ListingAuthenticity.CORROBORATED_BOARD,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                evidence = listOf("Official careers domain", "Role level confirmed in the description"),
            ),
            requiresClearance = true,
        ),
        Listing(
            id = "job-vega-kotlin",
            title = "Senior Kotlin Engineer",
            employer = "Vega Labs",
            location = "Remote",
            remote = true,
            employmentType = "Full-Time",
            salaryMin = 100_000,
            salaryMax = 120_000,
            description = "Kotlin-first product team, PostgreSQL, event-driven services.",
            skills = listOf("kotlin", "postgresql", "event-driven architecture"),
            postedHoursAgo = 120.0,
            sourceTier = 3,
            sourceLabel = "User-submitted URL · jobs.vegalabs.example",
            applyUrl = "https://example.com/jobs/vega-kotlin",
            trust = TrustDraft(
                employer = EmployerLegitimacy.UNKNOWN,
                listing = ListingAuthenticity.UNVERIFIED,
                activity = RecruitmentActivity.STALE,
                evidence = listOf("Only a forwarded link, no official-domain match yet"),
            ),
        ),
        Listing(
            id = "job-meridian-backend",
            title = "Backend Engineer",
            employer = "Meridian Retail",
            location = "Berlin",
            remote = false,
            employmentType = "Full-Time",
            salaryMin = 85_000,
            salaryMax = 95_000,
            description = "Warehouse-adjacent services in Kotlin and PostgreSQL.",
            skills = listOf("kotlin", "postgresql"),
            postedHoursAgo = 400.0,
            sourceTier = 2,
            sourceLabel = "Aggregator feed · jobs.meridian.example",
            applyUrl = "https://example.com/jobs/meridian-backend",
            trust = TrustDraft(
                employer = EmployerLegitimacy.CONFIRMED,
                listing = ListingAuthenticity.CORROBORATED_BOARD,
                activity = RecruitmentActivity.CLOSED,
                evidence = listOf("Careers page now returns 410; posting closed at the source"),
            ),
        ),
        Listing(
            id = "job-cobalt-eng-manager",
            title = "Engineering Manager, Platform",
            employer = "Cobalt Health",
            location = "Remote",
            remote = true,
            employmentType = "Full-Time",
            salaryMin = 120_000,
            salaryMax = 140_000,
            description = "Manage two platform squads. Kotlin, PostgreSQL, hiring and mentoring.",
            skills = listOf("engineering leadership", "kotlin", "mentoring"),
            postedHoursAgo = 18.0,
            sourceTier = 3,
            sourceLabel = "Forwarded message · unverified sender",
            applyUrl = "https://example.com/jobs/cobalt-eng-manager",
            trust = TrustDraft(
                employer = EmployerLegitimacy.PROBABLE,
                listing = ListingAuthenticity.CORROBORATED_BOARD,
                activity = RecruitmentActivity.RECENTLY_VERIFIED_OPEN,
                scamSignals = setOf(ScamSignal.UPFRONT_FEE),
                evidence = listOf("Application form asks for an onboarding equipment fee"),
            ),
        ),
    ) else emptyList()

    val SAMPLE_CV: String = if (BuildConfig.DEBUG) """Led a team of 6 engineers to rebuild the billing platform, cutting checkout latency 40%
Shipped the multi-tenant PostgreSQL migration for 3M monthly sessions
Reduced cloud spend 28% by consolidating Kubernetes clusters with Terraform
Introduced async design reviews, raising deploy frequency from weekly to daily
Responsible for mentoring 4 engineers across two squads
Designed the event-driven ledger API used by three product teams
""" else ""
}
