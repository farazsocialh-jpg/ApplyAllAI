package com.jobradar.core.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyContractsTest {

    @Test
    fun `default consent denies every remote mode but allows on-device processing`() {
        val consent = ProcessingConsent.DENY_ALL
        assertTrue(consent.allows(ProcessingMode.ON_DEVICE))
        ProcessingMode.entries
            .filter { it != ProcessingMode.ON_DEVICE }
            .forEach { assertFalse("${it.wire} must be denied by default", consent.allows(it)) }
    }

    @Test
    fun `grant is per purpose and revoke removes only that purpose`() {
        val consent = ProcessingConsent.DENY_ALL.grant(ProcessingMode.REMOTE_TAILORING)
        assertTrue(consent.allows(ProcessingMode.REMOTE_TAILORING))
        assertFalse(consent.allows(ProcessingMode.REMOTE_CV_EXPORT))

        val revoked = consent.revoke(ProcessingMode.REMOTE_TAILORING)
        assertFalse(revoked.allows(ProcessingMode.REMOTE_TAILORING))
        assertEquals(ProcessingConsent.DENY_ALL, revoked)
    }

    @Test
    fun `on-device is always allowed and never stored as a grant`() {
        val consent = ProcessingConsent.DENY_ALL.grant(ProcessingMode.ON_DEVICE)
        assertEquals(ProcessingConsent.DENY_ALL, consent)
        assertTrue(consent.allows(ProcessingMode.ON_DEVICE))
    }

    @Test
    fun `wire parsing ignores unknown values and on-device`() {
        assertNull(ProcessingMode.fromWire("maybe"))
        assertNull(ProcessingMode.fromWire(null))
        assertEquals(ProcessingMode.REMOTE_RESEARCH, ProcessingMode.fromWire(" remote_research "))

        val consent = ProcessingConsent.fromWire(
            listOf("ON_DEVICE", "REMOTE_RESEARCH", "not-a-mode", null, "REMOTE_CV_EXPORT"),
        )
        assertEquals(
            setOf(ProcessingMode.REMOTE_RESEARCH, ProcessingMode.REMOTE_CV_EXPORT),
            consent.granted,
        )
        assertTrue(consent.allows(ProcessingMode.ON_DEVICE))
        assertFalse(consent.allows(ProcessingMode.REMOTE_TAILORING))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `on-device cannot be stored as a remote grant`() {
        ProcessingConsent(granted = setOf(ProcessingMode.ON_DEVICE))
    }
}
