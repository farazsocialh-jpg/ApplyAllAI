package com.jobradar.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CvDomainTaxonomyTest {

    @Test
    fun `taxonomy normalises true synonyms without merging different methods`() {
        assertEquals("HPLC", CvSkillTaxonomy.normalize("High Performance Liquid Chromatography"))
        assertEquals("SEM-EDX", CvSkillTaxonomy.normalize("sem edx"))
        assertEquals("XRD", CvSkillTaxonomy.normalize("X-ray diffraction"))
        assertEquals("GC-MS", CvSkillTaxonomy.normalize("GC/MS"))
        assertEquals("Kubernetes", CvSkillTaxonomy.normalize("k8s"))
        assertEquals("Wastewater treatment", CvSkillTaxonomy.normalize("effluent treatment"))

        assertNotEquals(CvSkillTaxonomy.normalize("FTIR"), CvSkillTaxonomy.normalize("XRD"))
        assertNotEquals(CvSkillTaxonomy.normalize("HPLC"), CvSkillTaxonomy.normalize("GC-MS"))
        assertTrue(CvSkillTaxonomy.relatedNames("FTIR").contains("Infrared spectroscopy"))
        assertFalse(CvSkillTaxonomy.relatedNames("FTIR").contains("XRD"))
        assertEquals(CareerFamily.ENVIRONMENTAL_CHEMISTRY, CvSkillTaxonomy.familyFor("XRD"))
        assertEquals(CareerFamily.SKILLED_TRADES, CvSkillTaxonomy.familyFor("HVAC"))
    }

    @Test
    fun `environmental chemistry CV is not treated as having no technical skills`() {
        val text = """
            Dr. Maya Khan
            Environmental Chemist
            SUMMARY
            Analytical chemist working on wastewater treatment, environmental remediation and biofuel research.
            SKILLS
            FTIR, XRD, SEM-EDX, GC-MS, HPLC, AAS, sample preparation, water quality monitoring
            EXPERIENCE
            Environmental Chemist | Clean Water Lab | 2021 - Present
            Led wastewater treatment trials and contaminant analysis.
        """.trimIndent()
        val concepts = CvSkillTaxonomy.conceptsIn(text).map { it.canonical }
        assertTrue(concepts.containsAll(listOf("FTIR", "XRD", "SEM-EDX", "GC-MS", "HPLC", "AAS")))

        val rawOpinion = CvDomainConsensus.analyzeRawText(text)
        val extracted = CvDomainConsensus.analyzeExtracted(
            titles = listOf("Environmental Chemist"),
            skills = listOf("FTIR", "XRD", "SEM-EDX", "GC-MS", "HPLC", "AAS"),
            education = listOf("PhD Environmental Chemistry"),
            summary = "Analytical chemist working on wastewater treatment and biofuel research.",
        )
        val consensus = CvDomainConsensus.reconcile(extracted, rawOpinion, 1)
        assertEquals(JobDomain.ENVIRONMENTAL_HSE, consensus.primaryDomain)
        assertTrue(consensus.confidence >= 0.6f)
    }

    @Test
    fun `domain consensus covers non-IT career families`() {
        fun domainFor(text: String, titles: List<String>, skills: List<String>): JobDomain {
            val op1 = CvDomainConsensus.analyzeExtracted(titles, skills, emptyList(), text)
            val op2 = CvDomainConsensus.analyzeRawText(text)
            return CvDomainConsensus.reconcile(op1, op2, titles.size).primaryDomain
        }

        val teaching = "Secondary school teacher. Curriculum development, pedagogy, lesson planning and classroom assessment."
        assertEquals(
            JobDomain.EDUCATION_TEACHING,
            domainFor(teaching, listOf("Teacher"), listOf("Curriculum development", "Pedagogy", "Lesson planning")),
        )

        val finance = "Chartered accountant. IFRS financial reporting, auditing, taxation and financial modelling."
        assertEquals(
            JobDomain.FINANCE_ACCOUNTING,
            domainFor(finance, listOf("Financial Analyst"), listOf("IFRS", "Auditing", "Financial modelling")),
        )

        val management = "Project manager leading supply chain, procurement and stakeholder management with P&L and budget responsibility."
        assertEquals(
            JobDomain.BUSINESS_MANAGEMENT,
            domainFor(management, listOf("Project Manager"), listOf("Project management", "Supply chain management", "Stakeholder management")),
        )

        val lab = "Laboratory technician doing sample preparation, calibration, titration, LIMS records under GLP and ISO 17025."
        assertEquals(
            JobDomain.LAB_TECHNICAL,
            domainFor(lab, listOf("Laboratory Technician"), listOf("Sample preparation", "Calibration", "Titration", "LIMS", "GLP")),
        )

        val trades = "Electrician and HVAC technician doing electrical wiring, preventive maintenance and plumbing."
        assertEquals(
            JobDomain.SKILLED_TRADES,
            domainFor(trades, listOf("Electrician"), listOf("HVAC", "Electrical wiring", "Preventive maintenance", "Plumbing")),
        )

        val life = "Molecular biology researcher using PCR, cell culture and genomics for drug discovery."
        assertEquals(
            JobDomain.LIFE_SCIENCES,
            domainFor(life, listOf("Research Scientist"), listOf("Molecular biology", "PCR", "Cell culture")),
        )
    }
}
