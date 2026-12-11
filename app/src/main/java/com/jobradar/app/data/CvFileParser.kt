package com.jobradar.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/**
 * 100% on-device CV file text extraction. No backend is contacted.
 *
 * PDF and DOCX text comes from [LayoutCvExtractor], the same positional reader
 * the layout pass uses, so there is one extractor and the plain-text view
 * cannot disagree with the layout view. Images (and scanned PDFs, inside the
 * extractor) use Google ML Kit Text Recognition v2.
 *
 * Extracted text is then fed into [CvTextParser.parse].
 */
object CvFileParser {

    suspend fun extractText(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mimeType: String = "",
    ): String = when {
        isPdf(fileName, mimeType) ->
            LayoutCvExtractor.extractPdfLines(context, bytes).joinToString("\n") { it.text }
        isDocx(fileName, mimeType) ->
            LayoutCvExtractor.extractDocxLines(bytes).joinToString("\n") { it.text }
        isImage(fileName, mimeType) -> ocrImage(context, bytes)
        else -> decodeText(bytes)
    }

    suspend fun parse(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mimeType: String = "",
    ): StructuredCvProfile = CvTextParser.parse(
        extractText(context, bytes, fileName, mimeType),
        fromOcr = isImage(fileName, mimeType),
    )

    // Convenience overloads for callers/tests that do not have a Context. Only
    // non-OCR paths are attempted in that case.
    suspend fun extractText(bytes: ByteArray, fileName: String, mimeType: String = ""): String =
        when {
            isPdf(fileName, mimeType) -> extractPdfNoContext(bytes)
            isDocx(fileName, mimeType) ->
                LayoutCvExtractor.extractDocxLines(bytes).joinToString("\n") { it.text }
            else -> decodeText(bytes)
        }

    suspend fun parse(bytes: ByteArray, fileName: String, mimeType: String = ""): StructuredCvProfile =
        CvTextParser.parse(extractText(bytes, fileName, mimeType))

    // Aliases for alternative naming.
    suspend fun parseFile(context: Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        parse(context, bytes, fileName, mimeType)

    suspend fun extract(context: Context, bytes: ByteArray, fileName: String, mimeType: String = "") =
        extractText(context, bytes, fileName, mimeType)

    private fun isPdf(fileName: String, mimeType: String): Boolean =
        mimeType.contains("pdf", ignoreCase = true) || fileName.endsWith(".pdf", ignoreCase = true)

    private fun isDocx(fileName: String, mimeType: String): Boolean =
        mimeType.contains("wordprocessingml", ignoreCase = true) ||
            fileName.endsWith(".docx", ignoreCase = true)

    private fun isImage(fileName: String, mimeType: String): Boolean {
        if (mimeType.startsWith("image/", ignoreCase = true)) return true
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "heic", "heif")
    }

    private fun decodeText(bytes: ByteArray): String =
        runCatching { bytes.toString(Charsets.UTF_8) }.getOrDefault("")

    private fun extractPdfNoContext(bytes: ByteArray): String {
        var pdfText = ""
        runCatching {
            PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
                pdfText = PDFTextStripper().getText(doc)
            }
        }
        return pdfText
    }

    private suspend fun ocrImage(context: Context, bytes: ByteArray): String {
        PDFBoxResourceLoader.init(context)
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
