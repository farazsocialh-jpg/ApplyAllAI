package com.jobradar.app.data

import com.jobradar.core.tailor.CoverTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class CodecRoundTripTest {

    private val persona = Persona(
        id = "p-test",
        name = "Backend",
        targetTitles = listOf("Staff Backend Engineer"),
        seniority = "Staff",
        location = "Remote EU",
        workMode = "Remote",
        employmentTypes = setOf("Full-Time"),
        salaryFloor = 90000,
        demandSkills = listOf("kotlin", "postgresql"),
        exclusions = listOf("defence"),
    )

    private val profile = Profile(
        fullName = "Ada Lovelace",
        contactEmail = "ada@example.com",
        bullets = listOf("Cut p99 latency 40%", "Led a team of 6 engineers"),
        persona = persona,
        skills = listOf("kotlin", "postgresql"),
        languages = listOf("English", "German"),
        needsSponsorship = true,
        holdsLicense = false,
        holdsClearance = false,
        experiences = listOf(
            ExperienceEntry(
                employer = "Analytical Engines Ltd",
                title = "Staff Backend Engineer",
                startYm = "2021-04",
                endYm = "",
                bullets = listOf("Built the difference engine API"),
            ),
        ),
        education = listOf(
            EducationEntry(
                institution = "Cambridge",
                credential = "BSc Mathematics",
                startYm = "2014-09",
                endYm = "2017-06",
            ),
        ),
        certifications = listOf("CKA"),
        projects = listOf("Open-source ledger"),
    )

    @Test
    fun `profile survives an encode decode round trip`() {
        val decoded = ProfileCodec.decode(ProfileCodec.encode(profile))
        assertEquals(profile, decoded)
    }

    @Test
    fun `review draft survives an encode decode round trip`() {
        val review = ReviewDraft(
            bullets = profile.bullets,
            contactEmail = profile.contactEmail,
            languages = "English, German",
            needsSponsorship = true,
            inconsistentDates = 2,
            brokenLinks = 1,
            duplicates = 1,
            spellingErrors = 3,
            experiences = listOf(
                ExperienceEntry(
                    employer = "Analytical Engines Ltd",
                    title = "Staff Backend Engineer",
                    startYm = "2021-04",
                    endYm = "2024-06",
                ),
            ),
            education = listOf(
                EducationEntry(
                    institution = "Cambridge",
                    credential = "BSc Mathematics",
                    startYm = "2014-09",
                    endYm = "2017-06",
                ),
            ),
            certifications = "CKA, AWS Solutions Architect",
            projects = "Open-source ledger",
        )
        assertEquals(review, ReviewCodec.decode(ReviewCodec.encode(review)))
    }

    @Test
    fun `sniper draft preserves review decisions and edits`() {
        val sniper = SniperState(
            jobId = "job-1",
            jobTitle = "Staff Backend Engineer",
            jobVersion = 3L,
            masterVersionId = "master-1",
            applyUrl = "https://example.com/jobs/1",
            fitBefore = 61,
            fitAfter = 78,
            summaryProposed = "Backend engineer focused on latency.",
            summaryDecision = ReviewDecision.KEEP,
            summaryEdited = "Staff backend engineer focused on latency.",
            bullets = listOf(
                SniperBulletState(
                    sourceIndex = 0,
                    original = "Cut p99 latency 40%",
                    proposed = "Cut p99 latency 40% on the payments path",
                    decision = ReviewDecision.KEEP,
                    edited = "Cut p99 latency 40% on the payments path",
                ),
            ),
            emphasizedSkills = listOf("kotlin", "postgresql"),
            skillsDecision = ReviewDecision.KEEP,
            coverParagraphs = listOf(
                SniperParagraphState(
                    index = 0,
                    text = "I am applying for the role.",
                    decision = ReviewDecision.KEEP,
                    edited = "I am excited to apply for the role.",
                ),
            ),
            tone = CoverTone.ACHIEVEMENT_LED,
            templateId = "technical",
            cvRevision = 4,
            coverRevision = 2,
        )

        val decoded = SniperCodec.decodeDraft(SniperCodec.encodeDraft(sniper))
        assertNotNull(decoded)
        assertEquals(sniper.jobId, decoded!!.jobId)
        assertEquals(sniper.jobVersion, decoded.jobVersion)
        assertEquals(sniper.summaryDecision, decoded.summaryDecision)
        assertEquals(sniper.summaryEdited, decoded.summaryEdited)
        assertEquals(sniper.bullets.first().edited, decoded.bullets.first().edited)
        assertEquals(sniper.coverParagraphs.first().edited, decoded.coverParagraphs.first().edited)
        assertEquals(sniper.tone, decoded.tone)
        assertEquals(sniper.templateId, decoded.templateId)
        assertEquals(sniper.cvRevision, decoded.cvRevision)
        assertEquals(sniper.coverRevision, decoded.coverRevision)
    }
}
