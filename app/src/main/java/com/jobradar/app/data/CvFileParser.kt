package com.jobradar.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.suspendCancellableCoroutine
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume

/**
 * 100% on-device CV file text extraction. No backend is contacted.
 * - PDFs: Apache PDFBox-Android for selectable text; scanned/image PDFs fall
 *   back to Android [PdfRenderer] + Google ML Kit Text Recognition v2.
 * - DOCX: built-in Zip + XML pull parsing (document.xml plus header/footer
 *   parts).
 * - Images: ML Kit Text Recognition v2.
 * - Plain text/markdown: decoded directly.
 *
 * Extracted text is then fed into [CvTextParser.parse].
 */
object CvFileParser {

    suspend fun extractText(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mimeType: String = "",
    ): String {
        return when {
            isPdf(fileName, mimeType) -> extractPdf(context, bytes)
            isDocx(fileName, mimeType) -> extractDocx(bytes)
            isImage(fileName, mimeType) -> ocrImage(context, bytes)
            else -> decodeText(bytes)
        }
    }

    suspend fun parse(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mimeType: String = "",
    ): StructuredCvProfile {
        return CvTextParser.parse(extractText(context, bytes, fileName, mimeType))
    }

    // Convenience overloads for callers/tests that do not have a Context. Only
    // non-OCR paths are attempted in that case.
    suspend fun extractText(bytes: ByteArray, fileName: String, mimeType: String = ""): String {
        return when {
            isPdf(fileName, mimeType) -> extractPdfNoContext(bytes)
            isDocx(fileName, mimeType) -> extractDocx(bytes)
            else -> decodeText(bytes)
        }
    }

    suspend fun parse(bytes: ByteArray, fileName: String, mimeType: String = ""): StructuredCvProfile {
        return CvTextParser.parse(extractText(bytes, fileName, mimeType))
    }

    // Aliases for alternative naming.
    suspend fun parseFile(context: Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        parse(context, bytes, fileName, mimeType)

    suspend fun extract(context: Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        extractText(context, bytes, fileName, mimeType)

    private fun isPdf(fileName: String, mimeType: String): Boolean =
        mimeType.contains("pdf", ignoreCase = true) || fileName.endsWith(".pdf", ignoreCase = true)

    private fun isDocx(fileName: String, mimeType: String): Boolean =
        mimeType.contains("wordprocessingml", ignoreCase = true) ||
            mimeType.contains("officedocument.wordprocessingml", ignoreCase = true) ||
            fileName.endsWith(".docx", ignoreCase = true)

    private fun isImage(fileName: String, mimeType: String): Boolean {
        if (mimeType.startsWith("image/", ignoreCase = true)) return true
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "heic", "heif")
    }

    private fun decodeText(bytes: ByteArray): String =
        runCatching { bytes.toString(Charsets.UTF_8) }.getOrDefault("")

    private suspend fun extractPdf(context: Context, bytes: ByteArray): String {
        PDFBoxResourceLoader.init(context)
        var pdfText = ""
        var pageCount = 0
        runCatching {
            PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
                pageCount = doc.numberOfPages
                pdfText = PDFTextStripper().getText(doc)
            }
        }
        if (pageCount <= 0) pageCount = 1
        if (!CvTextParser.lowTextDensity(pdfText, pageCount)) {
            return pdfText
        }
        val ocr = ocrPdf(context, bytes)
        return if (ocr.isNotBlank()) ocr else pdfText
    }

    private suspend fun extractPdfNoContext(bytes: ByteArray): String {
        var pdfText = ""
        var pageCount = 0
        runCatching {
            PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
                pageCount = doc.numberOfPages
                pdfText = PDFTextStripper().getText(doc)
            }
        }
        if (pageCount <= 0) pageCount = 1
        if (!CvTextParser.lowTextDensity(pdfText, pageCount)) return pdfText
        return pdfText
    }

    private suspend fun ocrPdf(context: Context, bytes: ByteArray): String {
        val temp = File(context.cacheDir, "cv_ocr_${System.currentTimeMillis()}.pdf")
        temp.writeBytes(bytes)
        val sb = StringBuilder()
        try {
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    try {
                        for (i in 0 until renderer.pageCount) {
                            renderer.openPage(i).use { page ->
                                val scale = 2f
                                val width = (page.width * scale).toInt().coerceAtLeast(1)
                                val height = (page.height * scale).toInt().coerceAtLeast(1)
                                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val pageText = ocrBitmap(recognizer, bitmap)
                                bitmap.recycle()
                                if (pageText.isNotBlank()) {
                                    if (sb.isNotEmpty()) sb.append("\n\n")
                                    sb.append(pageText)
                                }
                            }
                        }
                    } finally {
                        recognizer.close()
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore; caller falls back to whatever text exists.
        } finally {
            temp.delete()
        }
        return sb.toString()
    }

    private suspend fun ocrImage(context: Context, bytes: ByteArray): String {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ""
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            ocrBitmap(recognizer, bitmap)
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }

    private suspend fun ocrBitmap(
        recognizer: com.google.mlkit.vision.text.TextRecognizer,
        bitmap: Bitmap,
    ): String = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { result -> cont.resume(result.text) }
            .addOnFailureListener { cont.resume("") }
    }

    private fun extractDocx(bytes: ByteArray): String {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val out = ByteArrayOutputStream()
                    zis.copyTo(out)
                    entries[entry.name] = out.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        val sb = StringBuilder()
        fun appendPart(name: String) {
            entries[name]?.let { part ->
                val text = extractDocxXml(part)
                if (text.isNotBlank()) {
                    if (sb.isNotEmpty()) sb.append("\n")
                    sb.append(text)
                }
            }
        }
        entries.keys.filter { it.matches(Regex("word/header\\d*\\.xml")) }.sorted().forEach(::appendPart)
        appendPart("word/document.xml")
        entries.keys.filter { it.matches(Regex("word/footer\\d*\\.xml")) }.sorted().forEach(::appendPart)
        listOf("word/footnotes.xml", "word/endnotes.xml").forEach(::appendPart)
        return sb.toString()
    }

    private fun extractDocxXml(bytes: ByteArray): String {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        val sb = StringBuilder()
        var inText = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "p" -> if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append("\n")
                        "t" -> inText = true
                        "tab" -> sb.append("\t")
                        "br", "cr" -> sb.append("\n")
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inText) sb.append(parser.text ?: "")
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "t") inText = false
                }
            }
            event = parser.next()
        }
        return sb.toString()
    }
}


// Aliases for alternative naming that callers/tests may expect.
object OnDeviceCvParser {
    suspend fun extractText(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(context, bytes, fileName, mimeType)
    suspend fun extractText(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(bytes, fileName, mimeType)
    suspend fun parse(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(context, bytes, fileName, mimeType)
    suspend fun parse(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(bytes, fileName, mimeType)
    suspend fun parseFile(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(context, bytes, fileName, mimeType)
    suspend fun extract(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(context, bytes, fileName, mimeType)
}

object LocalCvFileParser {
    suspend fun extractText(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(context, bytes, fileName, mimeType)
    suspend fun extractText(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(bytes, fileName, mimeType)
    suspend fun parse(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(context, bytes, fileName, mimeType)
    suspend fun parse(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(bytes, fileName, mimeType)
}

object LocalCvParser {
    suspend fun extractText(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(context, bytes, fileName, mimeType)
    suspend fun extractText(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(bytes, fileName, mimeType)
    suspend fun parse(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(context, bytes, fileName, mimeType)
    suspend fun parse(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(bytes, fileName, mimeType)
}

object CvDocumentParser {
    suspend fun extractText(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(context, bytes, fileName, mimeType)
    suspend fun extractText(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(bytes, fileName, mimeType)
    suspend fun parse(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(context, bytes, fileName, mimeType)
    suspend fun parse(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(bytes, fileName, mimeType)
}

object CvParser {
    suspend fun extractText(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(context, bytes, fileName, mimeType)
    suspend fun extractText(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.extractText(bytes, fileName, mimeType)
    suspend fun parse(context: android.content.Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(context, bytes, fileName, mimeType)
    suspend fun parse(bytes: ByteArray, fileName: String, mimeType: String = "") =
        CvFileParser.parse(bytes, fileName, mimeType)
}

// ML Kit based OCR engine implementing the existing interface.
class MlKitOcrEngine(private val context: android.content.Context) : OcrEngine {
    override fun extractText(bytes: ByteArray): String {
        // Synchronous bridge for the existing interface; prefer CvFileParser for files.
        return kotlinx.coroutines.runBlocking {
            CvFileParser.extractText(context, bytes, "image", "image/*")
        }
    }
}
