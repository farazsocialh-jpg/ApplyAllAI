package com.jobradar.app.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.jobradar.core.audit.CvAuditResult
import com.jobradar.core.templates.AtsTemplate
import com.jobradar.core.templates.AtsTemplateStudio
import java.io.File
import java.util.UUID

private const val MARGIN = 48f
private const val CONTENT_WIDTH = 595f - 2 * MARGIN
private const val FOOTER_HEIGHT = 22f

/**
 * Local single-column PDF export.
 *
 * This is real PdfDocument rendering on the device. The server-side Typst +
 * PyMuPDF re-parse/validation pipeline is not built yet, so exported files are
 * NOT validated here; the export history is recorded locally in Room.
 */
object PdfExport {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 48f
    private const val CONTENT_WIDTH = PAGE_WIDTH - 2 * MARGIN
    private const val FOOTER_HEIGHT = 22f

    fun pendingCv(
        context: Context,
        profile: Profile,
        audit: CvAuditResult?,
        templateId: String,
        summary: String,
        bullets: List<String>,
        skills: List<String>? = null,
        fileName: String = "pending-cv.pdf",
    ): File {
        val template = AtsTemplateStudio.template(templateId)
        val dir = File(context.filesDir, "preview").apply { mkdirs() }
        val file = File(dir, fileName)
        writeCv(file, profile, audit, template, summary, bullets, skills)
        return file
    }

    fun exportCv(
        context: Context,
        profile: Profile,
        audit: CvAuditResult?,
        templateId: String,
        summary: String,
        bullets: List<String>,
        jobId: String? = null,
        skills: List<String>? = null,
    ): File {
        val template = AtsTemplateStudio.template(templateId)
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val safeJob = jobId?.replace(Regex("""[^a-z0-9-]"""), "-") ?: "profile"
        val file = File(dir, "APPLYALLAI-CV-$safeJob-${System.currentTimeMillis()}.pdf")
        writeCv(file, profile, audit, template, summary, bullets, skills)
        return file
    }

    fun pendingCover(
        context: Context,
        profile: Profile,
        subject: String,
        paragraphs: List<String>,
        templateId: String,
        fileName: String = "pending-cover.pdf",
    ): File {
        val template = AtsTemplateStudio.template(templateId)
        val dir = File(context.filesDir, "preview").apply { mkdirs() }
        val file = File(dir, fileName)
        writeCover(file, profile, template, subject, paragraphs)
        return file
    }

    fun exportCover(
        context: Context,
        profile: Profile,
        subject: String,
        paragraphs: List<String>,
        templateId: String,
        jobId: String? = null,
    ): File {
        val template = AtsTemplateStudio.template(templateId)
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val safeJob = jobId?.replace(Regex("""[^a-z0-9-]"""), "-") ?: "profile"
        val file = File(dir, "APPLYALLAI-CoverLetter-$safeJob-${System.currentTimeMillis()}.pdf")
        writeCover(file, profile, template, subject, paragraphs)
        return file
    }

    private fun writeCover(
        file: File,
        profile: Profile,
        template: AtsTemplate,
        subject: String,
        paragraphs: List<String>,
    ) {
        val writer = PageWriter(template)
        writer.heading(profile.fullName, template.headingSize * 1.8f)
        writer.body(profile.contactEmail)
        writer.space(10f)
        writer.heading(subject, template.headingSize * 1.3f)
        writer.space(6f)
        paragraphs.forEach { paragraph ->
            writer.body(paragraph)
            writer.space(8f)
        }
        writer.footer(AtsTemplateStudio.DISCLAIMER)
        writer.finish(file)
    }

    private fun writeCv(
        file: File,
        profile: Profile,
        audit: CvAuditResult?,
        template: AtsTemplate,
        summary: String,
        bullets: List<String>,
        skills: List<String>? = null,
    ) {
        val writer = PageWriter(template)
        writer.heading(profile.fullName, template.headingSize * 1.8f)
        writer.body(profile.contactEmail)
        writer.space(template.sectionSpacing / 2f)

        if (summary.isNotBlank()) {
            writer.heading("Summary", template.headingSize)
            writer.body(summary)
            writer.space(template.sectionSpacing / 2f)
        }

        if (profile.experiences.isNotEmpty()) {
            writer.heading("Experience", template.headingSize)
            profile.experiences.forEach { experience ->
                val titleLine = listOf(experience.title, experience.employer)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                val period = experiencePeriod(experience.startYm, experience.endYm)
                if (titleLine.isNotBlank()) writer.body(titleLine)
                if (period.isNotBlank()) writer.muted(period)
                experience.bullets.filter { it.isNotBlank() }.forEach { writer.bullet(it) }
                writer.space(6f)
            }
            writer.space(template.sectionSpacing / 2f)
        } else if (bullets.isNotEmpty()) {
            writer.heading("Experience", template.headingSize)
            bullets.forEach { bullet ->
                writer.bullet(bullet)
            }
            writer.space(template.sectionSpacing / 2f)
        }

        if (profile.education.isNotEmpty()) {
            writer.heading("Education", template.headingSize)
            profile.education.forEach { education ->
                val line = listOf(education.credential, education.institution)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                val period = experiencePeriod(education.startYm, education.endYm)
                if (line.isNotBlank()) writer.body(line)
                if (period.isNotBlank()) writer.muted(period)
            }
            writer.space(template.sectionSpacing / 2f)
        }

        if (profile.certifications.isNotEmpty()) {
            writer.heading("Certifications", template.headingSize)
            profile.certifications.filter { it.isNotBlank() }.forEach { writer.bullet(it) }
            writer.space(template.sectionSpacing / 2f)
        }

        if (profile.projects.isNotEmpty()) {
            writer.heading("Projects", template.headingSize)
            profile.projects.filter { it.isNotBlank() }.forEach { writer.bullet(it) }
            writer.space(template.sectionSpacing / 2f)
        }

        val effectiveSkills = skills ?: profile.skills
        if (effectiveSkills.isNotEmpty()) {
            writer.heading("Skills", template.headingSize)
            writer.body(effectiveSkills.joinToString(" · "))
        }

        writer.footer(AtsTemplateStudio.DISCLAIMER)
        writer.finish(file)
    }

    private fun experiencePeriod(startYm: String, endYm: String): String = when {
        startYm.isBlank() && endYm.isBlank() -> ""
        startYm.isBlank() -> endYm
        endYm.isBlank() -> "$startYm–Present"
        else -> "$startYm–$endYm"
    }

    /**
     * Publish a finished PDF into Downloads (API 29+) or app-scoped storage,
     * then return the visible location. No storage permission is required.
     */
    fun publish(context: Context, source: File, displayName: String): String = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return@runCatching source.absolutePath
            resolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Downloads/$displayName"
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: context.filesDir
            val target = File(dir, displayName)
            source.copyTo(target, overwrite = true)
            target.absolutePath
        }
    }.getOrElse { source.absolutePath }

    /** Share the exact exported PDF through a content:// FileProvider URI. */
    fun share(context: Context, file: File): Intent? = runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.exports",
            file,
        )
        Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }.getOrNull()

    fun record(
        kind: String,
        label: String,
        templateId: String,
        fileName: String,
        jobId: String? = null,
    ): ExportRecordEntity = ExportRecordEntity(
        exportId = UUID.randomUUID().toString(),
        createdAt = System.currentTimeMillis(),
        kind = kind,
        label = label,
        templateId = templateId,
        fileName = fileName,
        jobId = jobId,
    )

    const val KIND_CV = "cv"
    const val KIND_COVER_LETTER = "cover_letter"
}

private class PageWriter(private val template: AtsTemplate) {

    private val document = PdfDocument()
    private var pageNumber = 1
    private var page: PdfDocument.Page = newPage()
    private var canvas: Canvas = page.canvas
    private var y = MARGIN

    private val bodyPaint = Paint().apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = template.bodySize * 1.25f
        isAntiAlias = true
    }
    private val bulletPaint = Paint(bodyPaint)
    private val mutedPaint = Paint().apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = template.bodySize
        color = 0xFF6E6E73.toInt()
        isAntiAlias = true
    }

    private fun newPage(): PdfDocument.Page = document.startPage(
        PdfDocument.PageInfo.Builder(PdfExport.pageWidth(), PdfExport.pageHeight(), pageNumber).create(),
    )

    private var footerText: String? = null

    private fun drawFooter(target: Canvas) {
        val text = footerText ?: return
        val paint = Paint().apply {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            textSize = 7f
            color = 0xFF6E6E73.toInt()
            isAntiAlias = true
        }
        target.drawText(text, MARGIN, PdfExport.pageHeight() - MARGIN, paint)
    }

    private fun ensure(space: Float) {
        if (y + space > PdfExport.pageHeight() - MARGIN - FOOTER_HEIGHT) {
            drawFooter(canvas)
            document.finishPage(page)
            pageNumber += 1
            page = newPage()
            canvas = page.canvas
            y = MARGIN
        }
    }

    fun heading(text: String, size: Float) {
        val paint = Paint().apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textSize = size
            isAntiAlias = true
        }
        ensure(size * 2.2f)
        y = drawWrapped(text, paint) + 3f
    }

    fun body(text: String) {
        if (text.isBlank()) return
        ensure(bodyPaint.textSize * 1.6f)
        y = drawWrapped(text, bodyPaint) + 2f
    }

    fun muted(text: String) {
        ensure(mutedPaint.textSize * 1.6f)
        y = drawWrapped(text, mutedPaint) + 2f
    }

    fun bullet(text: String) {
        ensure(bodyPaint.textSize * 1.6f)
        canvas.drawText("•", MARGIN, y + bodyPaint.textSize, bulletPaint)
        y = drawWrapped(text, bodyPaint, left = MARGIN + 12f, maxWidth = CONTENT_WIDTH - 12f) + 4f
    }

    /** Link text with URL-safe character wrapping (avoids overflow on long URLs). */
    fun link(label: String, url: String) {
        ensure(bodyPaint.textSize * 1.6f)
        val text = if (label.isBlank()) url else "$label: $url"
        y = drawWrappedUrl(text, mutedPaint) + 2f
    }

    fun space(value: Float) {
        y += value
    }

    fun footer(text: String) {
        footerText = text
    }

    fun finish(file: File) {
        drawFooter(canvas)
        document.finishPage(page)
        file.outputStream().use { output -> document.writeTo(output) }
        document.close()
    }

    private fun drawWrapped(
        text: String,
        paint: Paint,
        left: Float = MARGIN,
        maxWidth: Float = CONTENT_WIDTH,
    ): Float {
        var cursor = y + paint.textSize
        val words = text.split(Regex("""\s+"""))
        var line = ""
        words.forEach { word ->
            if (paint.measureText(word) > maxWidth) {
                if (line.isNotEmpty()) {
                    canvas.drawText(line, left, cursor, paint)
                    cursor += paint.textSize * 1.35f
                    y = cursor - paint.textSize
                    ensure(paint.textSize * 1.6f)
                    cursor = y + paint.textSize
                    line = ""
                }
                var remaining = word
                while (remaining.isNotEmpty()) {
                    val fit = paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
                    val chunk = remaining.substring(0, fit)
                    canvas.drawText(chunk, left, cursor, paint)
                    remaining = remaining.substring(chunk.length)
                    cursor += paint.textSize * 1.35f
                    y = cursor - paint.textSize
                    if (remaining.isNotEmpty()) {
                        ensure(paint.textSize * 1.6f)
                        cursor = y + paint.textSize
                    }
                }
                return@forEach
            }
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(candidate) > maxWidth && line.isNotEmpty()) {
                canvas.drawText(line, left, cursor, paint)
                cursor += paint.textSize * 1.35f
                y = cursor - paint.textSize
                ensure(paint.textSize * 1.6f)
                cursor = y + paint.textSize
                line = word
            } else {
                line = candidate
            }
        }
        if (line.isNotEmpty()) {
            canvas.drawText(line, left, cursor, paint)
            cursor += paint.textSize * 1.35f
        }
        y = cursor - paint.textSize
        return cursor
    }

    /**
     * Wraps URL-like text allowing breaks after '/', '?', '&', '=', '-', '_', '.' so long
     * links do not overflow the content width (fix for broken URL wrapping).
     */
    private fun drawWrappedUrl(
        text: String,
        paint: Paint,
        left: Float = MARGIN,
        maxWidth: Float = CONTENT_WIDTH,
    ): Float {
        var cursor = y + paint.textSize
        val tokens = text.split(Regex("""(?<=[/\?&=\-_.])|(?=\s)""")).filter { it.isNotEmpty() }
        var line = ""
        fun flush() {
            if (line.isNotEmpty()) {
                canvas.drawText(line, left, cursor, paint)
                cursor += paint.textSize * 1.35f
                y = cursor - paint.textSize
                ensure(paint.textSize * 1.6f)
                cursor = y + paint.textSize
                line = ""
            }
        }
        tokens.forEach { token ->
            val t = token.trimEnd()
            if (t.isEmpty()) return@forEach
            if (paint.measureText(t) > maxWidth) {
                flush()
                var remaining = t
                while (remaining.isNotEmpty()) {
                    val fit = paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
                    val chunk = remaining.substring(0, fit)
                    canvas.drawText(chunk, left, cursor, paint)
                    remaining = remaining.substring(chunk.length)
                    cursor += paint.textSize * 1.35f
                    y = cursor - paint.textSize
                    if (remaining.isNotEmpty()) {
                        ensure(paint.textSize * 1.6f)
                        cursor = y + paint.textSize
                    }
                }
                return@forEach
            }
            val candidate = if (line.isEmpty()) t else "$line$t"
            if (paint.measureText(candidate) > maxWidth && line.isNotEmpty()) {
                flush()
                line = t.trimStart()
            } else {
                line = candidate
            }
        }
        if (line.isNotEmpty()) {
            canvas.drawText(line, left, cursor, paint)
            cursor += paint.textSize * 1.35f
        }
        y = cursor - paint.textSize
        return cursor
    }
}

internal fun PdfExport.pageWidth(): Int = 595

internal fun PdfExport.pageHeight(): Int = 842
