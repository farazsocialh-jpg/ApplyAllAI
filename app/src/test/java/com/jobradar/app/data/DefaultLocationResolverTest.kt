package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultLocationResolverTest {

    @Test
    fun `saved location wins over resume and onboarding`() {
        assertEquals("PK", DefaultLocationResolver.resolve("PK", "Doha, Qatar", "AE"))
    }

    @Test
    fun `resume location used when saved missing`() {
        assertEquals("QA", DefaultLocationResolver.resolve(null, "Doha, Qatar", "AE"))
    }

    @Test
    fun `onboarding location used when saved and resume missing`() {
        assertEquals("AE", DefaultLocationResolver.resolve(null, null, "AE"))
    }

    @Test
    fun `fallback used when nothing available`() {
        assertEquals("All", DefaultLocationResolver.resolve(null, null, null))
    }

    @Test
    fun `top level alias agrees`() {
        assertEquals("PK", resolveDefaultLocation("PK", null, null))
    }
}