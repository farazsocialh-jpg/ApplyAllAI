package com.jobradar.app.ui.theme

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class ThemeContrastTest {

    private fun srgb(c: Float): Double = if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    private fun luminance(argb: Long): Double {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return 0.2126 * srgb(r) + 0.7152 * srgb(g) + 0.0722 * srgb(b)
    }
    private fun contrast(fg: Long, bg: Long): Double {
        val l1 = luminance(fg)
        val l2 = luminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun `swiss light matte ink on alabaster meets WCAG AA`() {
        val ratio = contrast(0xFF141416, 0xFFF5F5F7)
        assertTrue("expected >=4.5 was $ratio", ratio >= 4.5)
    }

    @Test
    fun `signal lime accent has readable ink in swiss light`() {
        val ratio = contrast(0xFF141416, 0xFFA3E635)
        assertTrue("expected >=4.5 was $ratio", ratio >= 4.5)
    }

    @Test
    fun `pure oled dark chalk on black meets WCAG AA`() {
        val ratio = contrast(0xFFF5F5F7, 0xFF000000)
        assertTrue("expected >=4.5 was $ratio", ratio >= 4.5)
    }

    @Test
    fun `signal lime on pure oled dark meets WCAG AA`() {
        val ratio = contrast(0xFFA3E635, 0xFF000000)
        assertTrue("expected >=4.5 was $ratio", ratio >= 4.5)
    }
}
