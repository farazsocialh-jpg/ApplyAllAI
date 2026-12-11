package com.jobradar.app.data

/**
 * Local CV parsing facade.
 *
 * Pasted text is promoted into layout lines and routed through the same
 * on-device 3-pass ensemble used for uploaded PDF/DOCX files
 * ([LayoutCvExtractor] -> [GoldStandardCvParser]). No network call is made.
 */
interface OcrEngine {
    fun extractText(bytes: ByteArray): String
}

object CvTextParser {

    /** True when selectable text density is below 50 chars/page (scanned/image PDF). */
    fun lowTextDensity(text: String, pageCount: Int): Boolean {
        if (pageCount <= 0) return text.length < 50
        return (text.length.toDouble() / pageCount) < 50.0
    }

    /**
     * @param fromOcr true when [text] came from ML Kit, so the review screen can
     * warn that the values are recognised, not printed.
     */
    fun parse(text: String, fromOcr: Boolean = false): StructuredCvProfile {
        if (text.isBlank()) {
            return StructuredCvProfile(
                diagnostics = listOf("No CV text was provided. Paste text or build the profile manually."),
            )
        }
        val lines = LayoutCvExtractor.extractPlainLines(text)
            .map { if (fromOcr) it.copy(ocr = true) else it }
        return GoldStandardCvParser.parse(lines)
    }
}
