package com.jobradar.core.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JobContractsTest {

    @Test
    fun `unknown wire values fall back to neutral states`() {
        assertEquals(EligibilityState.UNCLEAR, EligibilityState.fromWire("maybe"))
        assertEquals(EligibilityState.UNCLEAR, EligibilityState.fromWire(null))
        assertEquals(SponsorshipState.UNKNOWN, SponsorshipState.fromWire("yes"))
        assertEquals(SponsorshipState.UNKNOWN, SponsorshipState.fromWire(""))
        assertEquals(RemoteScope.UNCLEAR, RemoteScope.fromWire("global"))
        assertEquals(WorkArrangement.UNKNOWN, WorkArrangement.fromWire("flexible"))
        assertEquals(EmploymentTypeCanonical.UNKNOWN, EmploymentTypeCanonical.fromWire("permanent"))
        assertEquals(RequirementStrength.UNKNOWN, RequirementStrength.fromWire("nice to have"))
        assertEquals(FactSource.UNKNOWN, FactSource.fromWire("guess"))
    }

    @Test
    fun `wire values round trip`() {
        EligibilityState.entries.forEach {
            assertEquals(it, EligibilityState.fromWire(it.wire))
        }
        SponsorshipState.entries.forEach {
            assertEquals(it, SponsorshipState.fromWire(it.wire))
        }
        RemoteScope.entries.forEach {
            assertEquals(it, RemoteScope.fromWire(it.wire))
        }
        WorkArrangement.entries.forEach {
            assertEquals(it, WorkArrangement.fromWire(it.wire))
        }
        EmploymentTypeCanonical.entries.forEach {
            assertEquals(it, EmploymentTypeCanonical.fromWire(it.wire))
        }
    }

    @Test
    fun `wire parsing ignores case and padding`() {
        assertEquals(EligibilityState.ELIGIBLE, EligibilityState.fromWire(" eligible "))
        assertEquals(WorkArrangement.REMOTE, WorkArrangement.fromWire(" REMOTE "))
        assertEquals(EmploymentTypeCanonical.FULL_TIME, EmploymentTypeCanonical.fromWire("Full-Time"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `not eligible needs a blocker`() {
        Eligibility(state = EligibilityState.NOT_ELIGIBLE)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `stated sponsorship needs evidence`() {
        Sponsorship(state = SponsorshipState.PROVIDED)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `country scope needs a country`() {
        RemoteEligibility(scope = RemoteScope.COUNTRY)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `salary currency must be iso`() {
        SalaryRange(min = 1000, max = 2000, currency = "DOLLARS")
    }

    @Test
    fun `salary bands compare only with the same known currency`() {
        val usd = SalaryRange(60_000, 80_000, "USD")
        assertTrue(usd.comparableWith(SalaryRange(50_000, 70_000, "USD")))
        assertFalse(usd.comparableWith(SalaryRange(50_000, 70_000, "QAR")))
        assertFalse(usd.comparableWith(SalaryRange.UNKNOWN))
    }

    @Test
    fun `unknown defaults are neutral`() {
        assertFalse(Eligibility.UNCLEAR.isEligible)
        assertFalse(Sponsorship.UNKNOWN.isDecided)
        assertEquals(RemoteScope.UNCLEAR, RemoteEligibility.UNCLEAR.scope)
        assertFalse(Provenance().isVerified)
    }
}
