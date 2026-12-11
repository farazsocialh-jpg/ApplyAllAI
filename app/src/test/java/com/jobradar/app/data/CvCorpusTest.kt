package com.jobradar.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/**
 * Reads the committed anonymised corpus in `src/test/resources/cv`.
 *
 * Files: a two-page DOCX with a table and an explicit page break, a two-column
 * two-page PDF, an English plain-text CV, a German plain-text CV and an
 * image-only (scanned) PDF with no text layer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CvCorpusTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun bytes(name: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("cv/$name")) {
            "missing fixture cv/$name"
        }.use { it.readBytes() }

    @Test
    fun `two page docx keeps both pages, table rows and provenance`() {
        val lines = LayoutCvExtractor.extractDocxLines(bytes("two_page_table_english.docx"))

        assertTrue("no page 1 line", lines.any { it.page == 1 })
        assertTrue("no page 2 line", lines.any { it.page == 2 })

        val tableRow = lines.first { it.text.startsWith("Core Skills") }
        assertTrue("table row was '${tableRow.text}'", tableRow.text.contains("|"))
        assertTrue("table row was '${tableRow.text}'", tableRow.text.contains("Python, SQL"))
        assertFalse("cell leaked as its own line", lines.any { it.text == "Core Skills" })

        val result = GoldStandardCvParser.parseDetailed(lines)
        assertEquals("Alex Morgan", result.profile.fullName)
        assertTrue("no roles", result.profile.experiences.isNotEmpty())

        val name = result.profile.provenance.first { it.field == "fullName" }
        assertEquals(1, name.page)
        assertEquals(FieldOrigin.EXPLICIT, name.origin)
        assertTrue("no page-2 provenance", result.profile.provenance.any { it.page == 2 })
        assertTrue("unexpected OCR pages", result.profile.ocrPages.isEmpty())
    }

    @Test
    fun `two column pdf is read page by page in column order`() {
        val lines = LayoutCvExtractor.extractPdfLines(context, bytes("two_column_english.pdf"))
        val texts = lines.map { it.text }

        assertTrue("name missing: $texts", texts.any { it.contains("Priya Nair") })
        assertTrue("page 2 missing", lines.any { it.page == 2 })
        val skills = texts.indexOfFirst { it.contains("TECHNICAL SKILLS") }
        val experience = texts.indexOfFirst { it.contains("PROFESSIONAL EXPERIENCE") }
        assertTrue("skills=$skills experience=$experience texts=$texts", skills >= 0 && experience > skills)
    }

    @Test
    fun `german text cv parses headings and open ended dates`() {
        val cv = CvTextParser.parse(bytes("single_column_german.txt").toString(Charsets.UTF_8))

        assertEquals("Lena Müller", cv.fullName)
        assertTrue("no roles", cv.experiences.isNotEmpty())
        val first = cv.experiences.first()
        assertEquals("Senior Data Analystin", first.title)
        assertEquals("Jan 2021", first.startYm)
        assertTrue("end was '${first.endYm}'", first.endYm.equals("heute", ignoreCase = true))
        assertTrue("no education", cv.education.isNotEmpty())
        assertTrue("no skills", cv.skills.any { it.contains("SQL", ignoreCase = true) })
        assertTrue("no provenance", cv.provenance.isNotEmpty())
    }

    @Test
    fun `image only pdf has no text layer and needs OCR`() {
        var text = ""
        PDDocument.load(ByteArrayInputStream(bytes("scanned_english.pdf"))).use { doc ->
            text = PDFTextStripper().getText(doc)
        }
        assertTrue("scan unexpectedly had text: $text", text.isBlank())
        assertTrue(CvTextParser.lowTextDensity(text, 1))
    }

    @Test
    fun `ocr lines report their page and low confidence`() {
        val lines = listOf(
            StyledLine("Sam Taylor", 1, 0f, 2f, 20f, true),
            StyledLine("DATA ENGINEER", 1, 0f, 22f, 12f, true, ocr = true, confidence = 0.95f),
            StyledLine("Northwind Analytics, Leeds | 2020 - Present", 1, 0f, 42f, 10f, false, ocr = true, confidence = 0.42f),
        )
        val result = GoldStandardCvParser.parseDetailed(lines)

        assertEquals(listOf(1), result.profile.ocrPages)
        assertEquals(1, result.profile.ocrLowConfidenceLines)
        assertTrue(result.diagnostics.any { it.contains("OCR text used") })
        assertEquals(1, result.profile.provenance.first { it.field == "fullName" }.page)
    }
}
