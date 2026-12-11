package com.jobradar.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Xml
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * One visual line of a CV with the typography the ensemble parser needs:
 * position, page, font size and weight.
 */
data class StyledLine(
    val text: String,
    val page: Int,
    val x: Float,
    val y: Float,
    val fontSize: Float,
    val isBold: Boolean,
    /** True when the text came from ML Kit OCR, so the UI can warn about it. */
    val ocr: Boolean = false,
    /** ML Kit line confidence (0..1). Null for selectable text. */
    val confidence: Float? = null,
)

/**
 * Pass 1 of the on-device CV pipeline.
 *
 * PDFs are read with PdfBox-Android using a layout-aware stripper; when a page
 * has almost no selectable text (scanned CV) it falls back to ML Kit OCR on a
 * rendered bitmap. DOCX files are read straight from their OOXML parts, and
 * plain text is promoted into the same [StyledLine] shape.
 */
object LayoutCvExtractor {

    private val BOLD_FONT_NAMES = listOf("bold", "semibold", "semi-bold", "heavy", "black")

    fun extract(context: Context, bytes: ByteArray, fileName: String, mimeType: String): List<StyledLine> {
        val lowerName = fileName.lowercase()
        val lowerMime = mimeType.lowercase()
        return when {
            lowerMime.contains("pdf") || lowerName.endsWith(".pdf") -> extractPdfLines(context, bytes)
            lowerMime.contains("wordprocessingml") || lowerName.endsWith(".docx") -> extractDocxLines(bytes)
            lowerName.endsWith(".doc") -> extractPlainLines(bytes.toString(Charsets.ISO_8859_1))
            else -> extractPlainLines(bytes.toString(Charsets.UTF_8))
        }
    }

    // ------------------------------------------------------------------ PDF

    fun extractPdfLines(context: Context, bytes: ByteArray): List<StyledLine> {
        PDFBoxResourceLoader.init(context.applicationContext)
        val document = try {
            PDDocument.load(bytes)
        } catch (_: IOException) {
            return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }
        document.use { doc ->
            val perPage = mutableListOf<StyledLine>()
            val stripper = LayoutAwarePdfStripper()
            for (page in 1..doc.numberOfPages) {
                stripper.resetLines()
                stripper.startPage = page
                stripper.endPage = page
                val plain = try {
                    stripper.getText(doc)
                } catch (_: Exception) {
                    ""
                }
                val captured = stripper.linesSnapshot()
                val pageLines = if (captured.isEmpty() && plain.isNotBlank()) {
                    plain.lines().mapIndexedNotNull { index, raw ->
                        val text = raw.trim()
                        if (text.isEmpty()) null
                        else StyledLine(text, page, 0f, index * 20f, 11f, isAllCapsHeading(text))
                    }
                } else {
                    captured
                }
                perPage.addAll(orderForReading(pageLines))
            }
            val characters = perPage.sumOf { it.text.length }
            val density = characters.toDouble() / maxOf(1, doc.numberOfPages)
            if (density < 50.0) {
                val ocr = ocrPdfLines(context, bytes)
                if (ocr.isNotEmpty()) return ocr
            }
            return perPage
        }
    }

    /**
     * `yDirAdj` is measured from the TOP of the page and grows downward, so the
     * reading order is ascending (page, y, x). Sorting on raw `y` (bottom-up)
     * is what previously produced upside-down CVs.
     */
    private val READING_ORDER = compareBy<StyledLine>({ it.page }, { it.y }, { it.x })

    private fun orderForReading(lines: List<StyledLine>): List<StyledLine> {
        val topToBottom = lines.sortedWith(READING_ORDER)
        if (topToBottom.size < 8) return topToBottom

        // Only a genuine two-column layout may reorder lines sideways: both
        // halves must be dense, tall clusters separated by a real gutter.
        val sortedXs = lines.map { it.x }.sorted()
        var splitIndex = -1
        var widestGap = 0f
        for (index in 0 until sortedXs.lastIndex) {
            val gap = sortedXs[index + 1] - sortedXs[index]
            if (gap > widestGap) {
                widestGap = gap
                splitIndex = index
            }
        }
        if (splitIndex < 0 || widestGap < 80f) return topToBottom

        val gutterMiddle = (sortedXs[splitIndex] + sortedXs[splitIndex + 1]) / 2f
        val left = lines.filter { it.x < gutterMiddle }
        val right = lines.filter { it.x >= gutterMiddle }
        if (left.size < 4 || right.size < 4) return topToBottom

        val pageTop = lines.minOf { it.y }
        val pageSpan = (lines.maxOf { it.y } - pageTop).coerceAtLeast(1f)
        fun isDenseColumn(column: List<StyledLine>): Boolean =
            (column.maxOf { it.y } - column.minOf { it.y }) / pageSpan >= 0.5f
        if (!isDenseColumn(left) || !isDenseColumn(right)) return topToBottom

        return left.sortedWith(READING_ORDER) + right.sortedWith(READING_ORDER)
    }

    private fun ocrPdfLines(context: Context, bytes: ByteArray): List<StyledLine> {
        val file = try {
            File.createTempFile("cv-layout-", ".pdf", context.cacheDir).apply { writeBytes(bytes) }
        } catch (_: Exception) {
            return emptyList()
        }
        var descriptor: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val lines = mutableListOf<StyledLine>()
        try {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor)
            for (index in 0 until renderer.pageCount) {
                val page = renderer.openPage(index)
                val bitmap = Bitmap.createBitmap(
                    maxOf(1, page.width * 2),
                    maxOf(1, page.height * 2),
                    Bitmap.Config.ARGB_8888,
                )
                Canvas(bitmap).drawColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val result = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)))
                for (block in result.textBlocks) {
                    for (line in block.lines) {
                        val box = line.boundingBox ?: continue
                        val text = line.text.trim()
                        if (text.isNotEmpty()) {
                            lines.add(
                                StyledLine(
                                    text = text,
                                    page = index + 1,
                                    x = box.left.toFloat(),
                                    y = box.top.toFloat(),
                                    fontSize = box.height() * 0.75f,
                                    isBold = false,
                                    ocr = true,
                                    confidence = line.confidence,
                                ),
                            )
                        }
                    }
                }
                page.close()
                bitmap.recycle()
            }
        } catch (_: Exception) {
            // A partial OCR pass is still more useful than an empty profile.
        } finally {
            runCatching { renderer?.close() }
            runCatching { descriptor?.close() }
            runCatching { recognizer.close() }
            runCatching { file.delete() }
        }
        return lines
    }

    private class LayoutAwarePdfStripper : PDFTextStripper() {
        private val collected = mutableListOf<StyledLine>()

        init {
            sortByPosition = true
        }

        fun resetLines() {
            collected.clear()
        }

        fun linesSnapshot(): List<StyledLine> = collected.toList()

        override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
            val positions = textPositions ?: return
            if (positions.isEmpty()) return
            val clean = text?.trim().orEmpty()
            if (clean.isEmpty()) return
            val first = positions.first()
            val maxSize = positions.maxOf { it.fontSizeInPt }
            val bold = positions.any { fontIsBold(it.font) }
            collected.add(
                StyledLine(
                    text = clean,
                    page = currentPageNo,
                    x = first.xDirAdj,
                    y = first.yDirAdj,
                    fontSize = maxSize,
                    isBold = bold,
                ),
            )
        }
    }

    private fun fontIsBold(font: PDFont?): Boolean {
        if (font == null) return false
        val name = runCatching { font.name }.getOrNull().orEmpty().lowercase()
        if (BOLD_FONT_NAMES.any { name.contains(it) }) return true
        return runCatching { font.fontDescriptor?.isForceBold == true }.getOrDefault(false)
    }

    // ----------------------------------------------------------------- DOCX

    fun extractDocxLines(bytes: ByteArray): List<StyledLine> {
        val parts = mutableListOf<Pair<String, ByteArray>>()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    val wanted = name == "word/document.xml" ||
                        ((name.startsWith("word/header") || name.startsWith("word/footer")) && name.endsWith(".xml"))
                    if (wanted) {
                        parts.add(name to zip.readBytes())
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        val headers = parts.filter { it.first.startsWith("word/header") }.sortedBy { it.first }
        val body = parts
            .filter { it.first == "word/document.xml" || it.first == "word/footnotes.xml" || it.first == "word/endnotes.xml" }
            .sortedBy { if (it.first == "word/document.xml") 0 else 1 }
        val footers = parts.filter { it.first.startsWith("word/footer") }.sortedBy { it.first }
        val out = mutableListOf<StyledLine>()
        headers.forEach { (_, xml) -> parseDocxXml(xml, out, startPage = 1) }
        // The body carries the page count: an explicit page break or Word's own
        // lastRenderedPageBreak moves every later line to the next page.
        var lastPage = 1
        body.forEach { (_, xml) -> lastPage = parseDocxXml(xml, out, startPage = lastPage) }
        footers.forEach { (_, xml) -> parseDocxXml(xml, out, startPage = lastPage) }
        return out
    }

    /** Returns the last page number this part reached. */
    private fun parseDocxXml(xml: ByteArray, out: MutableList<StyledLine>, startPage: Int): Int {
        val parser = Xml.newPullParser()
        try {
            parser.setInput(ByteArrayInputStream(xml), null)
        } catch (_: Exception) {
            return startPage
        }
        val buffer = StringBuilder()
        var bold = false
        var sizePt = 0f
        var inRunProperties = false
        var inText = false
        var page = startPage
        var breakCounted = false
        var inCell = false

        fun flush() {
            val value = buffer.toString()
                .replace(Regex("""\s+"""), " ")
                .trim()
                .trim('|')
                .trim()
            if (value.isNotEmpty()) {
                out.add(
                    StyledLine(
                        text = value,
                        page = page,
                        x = 0f,
                        y = out.size * 20f,
                        fontSize = if (sizePt > 0f) sizePt else if (bold) 11f else 10f,
                        isBold = bold,
                    ),
                )
            }
            buffer.setLength(0)
            bold = false
            sizePt = 0f
        }

        fun pageBreak() {
            // Word can write lastRenderedPageBreak and an explicit page break
            // for the same break; count the pair once.
            if (breakCounted) return
            flush()
            page += 1
            breakCounted = true
        }

        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name.substringAfter(':').lowercase()) {
                            "rpr" -> inRunProperties = true
                            "b" -> if (inRunProperties && !docxFlagIsOff(parser)) bold = true
                            "sz" -> if (inRunProperties) {
                                val halfPoints = docxAttribute(parser, "val")?.toFloatOrNull()
                                if (halfPoints != null && halfPoints > 0f) sizePt = halfPoints / 2f
                            }
                            "t" -> {
                                inText = true
                                breakCounted = false
                            }
                            "tab" -> buffer.append(' ')
                            "br", "cr" -> {
                                if (docxAttribute(parser, "type").equals("page", ignoreCase = true)) {
                                    pageBreak()
                                } else {
                                    buffer.append(' ')
                                }
                            }
                            "lastrenderedpagebreak" -> pageBreak()
                            "tc" -> inCell = true
                        }
                    }
                    XmlPullParser.TEXT -> if (inText) buffer.append(parser.text)
                    XmlPullParser.END_TAG -> when (parser.name.substringAfter(':').lowercase()) {
                        "rpr" -> inRunProperties = false
                        "t" -> inText = false
                        // A table row becomes one line: cells are separated, and
                        // the row ends at the same boundary as a paragraph.
                        "p" -> if (inCell) buffer.append(' ') else flush()
                        "tc" -> {
                            inCell = false
                            buffer.append(" | ")
                        }
                        "tr" -> {
                            inCell = false
                            flush()
                        }
                    }
                }
                event = parser.next()
            }
            flush()
        } catch (_: Exception) {
            flush()
        }
        return page
    }

    private fun docxAttribute(parser: XmlPullParser, name: String): String? =
        parser.getAttributeValue(null, name)
            ?: parser.getAttributeValue(W_NAMESPACE, name)
            ?: parser.getAttributeValue(W_NAMESPACE, "w:$name")

    private fun docxFlagIsOff(parser: XmlPullParser): Boolean =
        docxAttribute(parser, "val")?.lowercase() in setOf("0", "false", "off")

    private const val W_NAMESPACE = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    // ------------------------------------------------------------ Plain text

    fun extractPlainLines(text: String): List<StyledLine> =
        text.lines().mapIndexedNotNull { index, raw ->
            val line = raw.replace('\u00A0', ' ').trim()
            if (line.isEmpty()) {
                null
            } else {
                StyledLine(
                    text = line,
                    page = 1,
                    x = 0f,
                    y = index * 20f,
                    fontSize = 12f,
                    isBold = isAllCapsHeading(line),
                )
            }
        }

    private fun isAllCapsHeading(line: String): Boolean {
        val letters = line.count { it.isLetter() }
        if (letters == 0) return false
        return line == line.uppercase() && line.split(Regex("""\s+""")).size <= 6
    }
}
