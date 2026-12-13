package com.jobradar.core.insidetrack

import com.jobradar.core.warroom.ApplicationStage

/**
 * Phase 4 — "Inside Track" hiring-contact verification and inbox-signal
 * drafting.  Everything here is pure and deterministic: no network, no
 * persistence, no automatic stage advancement.
 */

enum class ContactVerificationLevel(val label: String, val requiresCaution: Boolean) {
    PUBLIC_VERIFIED("Public Verified", false),
    PATTERN_INFERRED("Pattern Inferred", true),
    SMTP_DELIVERABLE("SMTP Deliverable", true),
    UNKNOWN("Unknown", true),
}

data class HiringContact(
    val id: String,
    val applicationId: String,
    val name: String,
    val roleTitle: String,
    val email: String?,
    val verification: ContactVerificationLevel,
    val catchAllDomain: Boolean = false,
    val sourceNote: String,
    val outreachReady: Boolean,
)

enum class InboxSignalKind(val label: String) {
    INTERVIEW_INVITE("Interview Invite"),
    ASSESSMENT_TASK("Assessment Task"),
    OFFER_NOTE("Offer Note"),
    REJECTION_OR_CLOSED("Rejection or Closed"),
    GENERAL_REPLY("General Reply"),
}

data class InboxSignalDraft(
    val signalId: String,
    val applicationId: String?,
    val senderDomain: String,
    val subjectSummary: String,
    val kind: InboxSignalKind,
    val suggestedStage: ApplicationStage?,
    val confidenceLabel: String,
    val requiresUserConfirmation: Boolean = true,
)

/**
 * Pure classifiers.  Nothing here performs I/O or mutates application state;
 * inbox suggestions always require explicit user confirmation.
 */
object InsideTrackClassifier {

    private fun anyTrue(vararg flags: Boolean): Boolean = flags.any { it }

    fun classifyContactVerification(
        email: String?,
        publicVerified: Boolean = false,
        isPublicSource: Boolean = false,
        publiclyListed: Boolean = false,
        domainVerified: Boolean = false,
        patternInferred: Boolean = false,
        pattern: Boolean = false,
        inferred: Boolean = false,
        smtpDeliverable: Boolean = false,
        smtp: Boolean = false,
        deliverable: Boolean = false,
        catchAllDomain: Boolean = false,
        catchAll: Boolean = false,
    ): ContactVerificationLevel {
        if (email.isNullOrBlank()) return ContactVerificationLevel.UNKNOWN
        val isPublic = anyTrue(publicVerified, isPublicSource, publiclyListed, domainVerified)
        val isSmtp = anyTrue(smtpDeliverable, smtp, deliverable)
        val isPattern = anyTrue(patternInferred, pattern, inferred)
        return when {
            isPublic -> ContactVerificationLevel.PUBLIC_VERIFIED
            isSmtp -> ContactVerificationLevel.SMTP_DELIVERABLE
            isPattern -> ContactVerificationLevel.PATTERN_INFERRED
            else -> ContactVerificationLevel.UNKNOWN
        }
    }

    fun classifyContact(
        id: String = "",
        applicationId: String = "",
        name: String = "",
        roleTitle: String = "",
        email: String? = null,
        publicVerified: Boolean = false,
        isPublicSource: Boolean = false,
        publiclyListed: Boolean = false,
        domainVerified: Boolean = false,
        patternInferred: Boolean = false,
        pattern: Boolean = false,
        inferred: Boolean = false,
        smtpDeliverable: Boolean = false,
        smtp: Boolean = false,
        deliverable: Boolean = false,
        catchAllDomain: Boolean = false,
        catchAll: Boolean = false,
        sourceNote: String = "",
        outreachReady: Boolean? = null,
    ): HiringContact {
        val ca = catchAllDomain || catchAll
        val verification = classifyContactVerification(
            email = email,
            publicVerified = publicVerified,
            isPublicSource = isPublicSource,
            publiclyListed = publiclyListed,
            domainVerified = domainVerified,
            patternInferred = patternInferred,
            pattern = pattern,
            inferred = inferred,
            smtpDeliverable = smtpDeliverable,
            smtp = smtp,
            deliverable = deliverable,
            catchAllDomain = ca,
            catchAll = ca,
        )
        val ready = outreachReady ?: (verification == ContactVerificationLevel.PUBLIC_VERIFIED && !ca)
        return HiringContact(
            id = id,
            applicationId = applicationId,
            name = name,
            roleTitle = roleTitle,
            email = email,
            verification = verification,
            catchAllDomain = ca,
            sourceNote = sourceNote,
            outreachReady = ready,
        )
    }

    fun classifyContactVerificationLevel(
        email: String?,
        publicVerified: Boolean = false,
        isPublicSource: Boolean = false,
        publiclyListed: Boolean = false,
        domainVerified: Boolean = false,
        patternInferred: Boolean = false,
        pattern: Boolean = false,
        inferred: Boolean = false,
        smtpDeliverable: Boolean = false,
        smtp: Boolean = false,
        deliverable: Boolean = false,
        catchAllDomain: Boolean = false,
        catchAll: Boolean = false,
    ): ContactVerificationLevel =
        classifyContactVerification(
            email, publicVerified, isPublicSource, publiclyListed, domainVerified,
            patternInferred, pattern, inferred, smtpDeliverable, smtp, deliverable,
            catchAllDomain, catchAll,
        )

    // Back-compat aliases
    fun verifyContact(
        email: String?,
        publicVerified: Boolean = false,
        isPublicSource: Boolean = false,
        publiclyListed: Boolean = false,
        domainVerified: Boolean = false,
        patternInferred: Boolean = false,
        pattern: Boolean = false,
        inferred: Boolean = false,
        smtpDeliverable: Boolean = false,
        smtp: Boolean = false,
        deliverable: Boolean = false,
        catchAllDomain: Boolean = false,
        catchAll: Boolean = false,
    ): ContactVerificationLevel =
        classifyContactVerification(
            email, publicVerified, isPublicSource, publiclyListed, domainVerified,
            patternInferred, pattern, inferred, smtpDeliverable, smtp, deliverable,
            catchAllDomain, catchAll,
        )

    private fun classifyKind(text: String): InboxSignalKind {
        val s = text.lowercase()
        fun has(vararg needles: String): Boolean = needles.any { s.contains(it) }
        return when {
            has("interview", "schedule", "invitation", "invite", "availability", "screen") -> InboxSignalKind.INTERVIEW_INVITE
            has("assessment", "task", "coding", "challenge", "take-home", "take home", "assignment") -> InboxSignalKind.ASSESSMENT_TASK
            has("offer", "compensation", "proposal", "package") -> InboxSignalKind.OFFER_NOTE
            has("reject", "unsuccessful", "not moving", "closed", "declined", "unfortunately") -> InboxSignalKind.REJECTION_OR_CLOSED
            else -> InboxSignalKind.GENERAL_REPLY
        }
    }

    private fun suggestedStageFor(kind: InboxSignalKind): ApplicationStage? = when (kind) {
        InboxSignalKind.INTERVIEW_INVITE -> ApplicationStage.INTERVIEW
        InboxSignalKind.ASSESSMENT_TASK -> ApplicationStage.ASSESSMENT
        InboxSignalKind.OFFER_NOTE -> ApplicationStage.OFFER
        InboxSignalKind.REJECTION_OR_CLOSED -> ApplicationStage.REJECTED
        InboxSignalKind.GENERAL_REPLY -> null
    }

    fun classifyInboxSignal(
        signalId: String = "",
        applicationId: String? = null,
        senderDomain: String = "",
        subject: String = "",
        subjectSummary: String? = null,
        headers: Map<String, String> = emptyMap(),
        confidenceLabel: String = "Heuristic rule · confirm before updating stage",
    ): InboxSignalDraft {
        val domain = if (senderDomain.isNotBlank()) senderDomain else {
            val from = headers["from"] ?: headers["From"] ?: ""
            if ("@" in from) from.substringAfter("@").trim().trimEnd('>') else ""
        }
        val summary = if (!subjectSummary.isNullOrBlank()) subjectSummary else subject
        val combined = buildString {
            append(subject)
            append(' ')
            append(summary)
            headers.values.forEach { append(' '); append(it) }
        }
        val kind = classifyKind(combined)
        return InboxSignalDraft(
            signalId = signalId,
            applicationId = applicationId,
            senderDomain = domain,
            subjectSummary = summary,
            kind = kind,
            suggestedStage = suggestedStageFor(kind),
            confidenceLabel = confidenceLabel,
            requiresUserConfirmation = true,
        )
    }

    // Aliases
    fun classifySignal(
        signalId: String = "",
        applicationId: String? = null,
        senderDomain: String = "",
        subject: String = "",
        subjectSummary: String? = null,
        headers: Map<String, String> = emptyMap(),
        confidenceLabel: String = "Heuristic rule · confirm before updating stage",
    ): InboxSignalDraft =
        classifyInboxSignal(signalId, applicationId, senderDomain, subject, subjectSummary, headers, confidenceLabel)

    fun classifyEmailSignal(
        signalId: String = "",
        applicationId: String? = null,
        senderDomain: String = "",
        subject: String = "",
        subjectSummary: String? = null,
        headers: Map<String, String> = emptyMap(),
        confidenceLabel: String = "Heuristic rule · confirm before updating stage",
    ): InboxSignalDraft =
        classifyInboxSignal(signalId, applicationId, senderDomain, subject, subjectSummary, headers, confidenceLabel)

    fun draftInboxSignal(
        signalId: String = "",
        applicationId: String? = null,
        senderDomain: String = "",
        subject: String = "",
        subjectSummary: String? = null,
        headers: Map<String, String> = emptyMap(),
        confidenceLabel: String = "Heuristic rule · confirm before updating stage",
    ): InboxSignalDraft =
        classifyInboxSignal(signalId, applicationId, senderDomain, subject, subjectSummary, headers, confidenceLabel)

    fun classifyInboxSignalDraft(
        signalId: String = "",
        applicationId: String? = null,
        senderDomain: String = "",
        subject: String = "",
        subjectSummary: String? = null,
        headers: Map<String, String> = emptyMap(),
        confidenceLabel: String = "Heuristic rule · confirm before updating stage",
    ): InboxSignalDraft =
        classifyInboxSignal(signalId, applicationId, senderDomain, subject, subjectSummary, headers, confidenceLabel)
}
