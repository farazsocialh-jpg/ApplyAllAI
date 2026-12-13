package com.jobradar.core.insidetrack

import com.jobradar.core.warroom.ApplicationStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InsideTrackTest {

    @Test
    fun `contact verification levels carry labels and caution flags`() {
        assertEquals("Public Verified", ContactVerificationLevel.PUBLIC_VERIFIED.label)
        assertFalse(ContactVerificationLevel.PUBLIC_VERIFIED.requiresCaution)
        assertTrue(ContactVerificationLevel.PATTERN_INFERRED.requiresCaution)
        assertTrue(ContactVerificationLevel.SMTP_DELIVERABLE.requiresCaution)
        assertTrue(ContactVerificationLevel.UNKNOWN.requiresCaution)
    }

    @Test
    fun `publicly verified contact is outreach ready`() {
        val contact = InsideTrackClassifier.classifyContact(
            id = "c1",
            applicationId = "app1",
            name = "Jane Doe",
            roleTitle = "Recruiter",
            email = "jane@acme.com",
            publicVerified = true,
            sourceNote = "Company careers page",
        )
        assertEquals(ContactVerificationLevel.PUBLIC_VERIFIED, contact.verification)
        assertTrue(contact.outreachReady)
        assertFalse(contact.catchAllDomain)
    }

    @Test
    fun `pattern inferred contact requires caution and is not outreach ready`() {
        val level = InsideTrackClassifier.classifyContactVerification(
            email = "jane.doe@acme.com",
            patternInferred = true,
        )
        assertEquals(ContactVerificationLevel.PATTERN_INFERRED, level)
        assertTrue(level.requiresCaution)

        val contact = InsideTrackClassifier.classifyContact(
            id = "c2",
            applicationId = "app1",
            name = "Jane Doe",
            roleTitle = "Recruiter",
            email = "jane.doe@acme.com",
            patternInferred = true,
            sourceNote = "Inferred from company domain",
        )
        assertFalse(contact.outreachReady)
    }

    @Test
    fun `smtp deliverable catch-all domain keeps caution`() {
        val contact = InsideTrackClassifier.classifyContact(
            id = "c3",
            applicationId = "app1",
            name = "Jane Doe",
            roleTitle = "Recruiter",
            email = "jane@acme.com",
            smtpDeliverable = true,
            catchAllDomain = true,
            sourceNote = "SMTP probe",
        )
        assertEquals(ContactVerificationLevel.SMTP_DELIVERABLE, contact.verification)
        assertTrue(contact.catchAllDomain)
        assertTrue(contact.verification.requiresCaution)
        assertFalse(contact.outreachReady)
    }

    @Test
    fun `missing email is unknown`() {
        val level = InsideTrackClassifier.classifyContactVerification(email = null)
        assertEquals(ContactVerificationLevel.UNKNOWN, level)
    }

    @Test
    fun `inbox signal suggestions never auto advance`() {
        val draft = InsideTrackClassifier.classifyInboxSignal(
            signalId = "s1",
            applicationId = "app1",
            senderDomain = "acme.com",
            subject = "Interview invitation for Senior Android Engineer",
        )
        assertEquals(InboxSignalKind.INTERVIEW_INVITE, draft.kind)
        assertEquals(ApplicationStage.INTERVIEW, draft.suggestedStage)
        assertTrue(draft.requiresUserConfirmation)
        assertEquals("Heuristic rule · confirm before updating stage", draft.confidenceLabel)
    }

    @Test
    fun `assessment signal maps to assessment stage`() {
        val draft = InsideTrackClassifier.classifyInboxSignal(
            signalId = "s2",
            senderDomain = "acme.com",
            subject = "Take-home assessment task",
        )
        assertEquals(InboxSignalKind.ASSESSMENT_TASK, draft.kind)
        assertEquals(ApplicationStage.ASSESSMENT, draft.suggestedStage)
        assertTrue(draft.requiresUserConfirmation)
    }

    @Test
    fun `offer and rejection signals map correctly`() {
        val offer = InsideTrackClassifier.classifyInboxSignal(
            signalId = "s3",
            senderDomain = "acme.com",
            subject = "Offer package and compensation details",
        )
        assertEquals(InboxSignalKind.OFFER_NOTE, offer.kind)
        assertEquals(ApplicationStage.OFFER, offer.suggestedStage)

        val rejection = InsideTrackClassifier.classifyInboxSignal(
            signalId = "s4",
            senderDomain = "acme.com",
            subject = "Unfortunately we are not moving forward",
        )
        assertEquals(InboxSignalKind.REJECTION_OR_CLOSED, rejection.kind)
        assertEquals(ApplicationStage.REJECTED, rejection.suggestedStage)
        assertTrue(rejection.requiresUserConfirmation)
    }

    @Test
    fun `general reply has no suggested stage`() {
        val draft = InsideTrackClassifier.classifyInboxSignal(
            signalId = "s5",
            senderDomain = "acme.com",
            subject = "Thanks for your application",
        )
        assertEquals(InboxSignalKind.GENERAL_REPLY, draft.kind)
        assertEquals(null, draft.suggestedStage)
        assertTrue(draft.requiresUserConfirmation)
    }

    @Test
    fun `catch all caution flag on hiring contact`() {
        val contact = HiringContact(
            id = "c4",
            applicationId = "app1",
            name = "Pat",
            roleTitle = "HM",
            email = "pat@acme.com",
            verification = ContactVerificationLevel.PUBLIC_VERIFIED,
            catchAllDomain = true,
            sourceNote = "Public page",
            outreachReady = false,
        )
        assertTrue(contact.catchAllDomain)
    }
}
