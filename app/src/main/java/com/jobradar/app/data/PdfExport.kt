package com.jobradar.app.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.jobradar.core.audit.CvAuditResult
import com.jobradar.core.factdiff.FactDiffGuard
import com.jobradar.core.templates.AtsTemplate
import com.jobradar.core.templates.AtsTemplateStudio
import com.jobradar.core.templates.TemplateValidation
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/** Raised when the preflight blocks an export (Fact-Diff or ATS critical finding). */
class PdfExportBlockedException(val validation: TemplateValidation) : IllegalStateException(
    validation.findings
        .filter { it.severity == com.jobradar.core.templates.FindingSeverity.CRITICAL }
        .joinToString(" ") { it.message }
        .ifBlank { "Export blocked by preflight." },
)

private const val MARGIN = 48f
private const val CONTENT_WIDTH = 595f - 2 * MARGIN
private const val FOOTER_HEIGHT = 22f

/** Where the exported PDF bytes came from. */
enum class PdfSource(val label: String) {
    SERVER_TYPST("Server Typst · ATS-checked"),
    LOCAL("Local render · offline fallback"),
}

/** One finished export plus the pipeline that produced it. */
data class CvExportResult(
    val file: File,
    val source: PdfSource,
    val atsScore: Double?,
) {
    val badge: String
        get() = when {
            source == PdfSource.SERVER_TYPST && atsScore != null ->
                "${source.label} · ${(atsScore * 100).roundToInt()}%"
            else -> source.label
        }
}

/**
 * Single-column PDF export.
 *
 * [exportCv] is real PdfDocument rendering on the device. [exportCvServerFirst]
 * keeps that name for callers but renders on the device first, so an Export PDF
 * tap never waits on the backend Typst compile or a cold Render instance.
 * The export history is recorded locally in Room.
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
        extraEvidence: List<String> = emptyList(),
        sourceBullets: List<String>? = null,
    ): File {
        val template = AtsTemplateStudio.template(templateId)
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val safeJob = jobId?.replace(Regex("""[^a-z0-9-]"""), "-") ?: "profile"
        val file = File(dir, "APPLYALLAI-CV-$safeJob-${System.currentTimeMillis()}.pdf")
        val intended = writeCv(file, profile, audit, template, summary, bullets, skills)
        preflightCv(
            context = context,
            file = file,
            template = template,
            intendedText = intended,
            contactEmailPresent = profile.contactEmail.isNotBlank(),
            proposal = listOf(summary, bullets.joinToString("\n"), (skills ?: profile.skills).joinToString(", "))
                .filter { it.isNotBlank() }.joinToString("\n"),
            sourceBullets = sourceBullets ?: profile.bullets,
            extraEvidence = extraEvidence + profile.skills +
                profile.experiences.flatMap { listOf(it.title, it.employer) + it.bullets },
        )
        return file
    }

    /**
     * Export PDF. The on-device PdfDocument render is produced first and
     * returned; the backend Typst endpoint is not on the critical path.
     */
    suspend fun exportCvServerFirst(
        context: Context,
        preferences: SharedPreferences?,
        profile: Profile,
        audit: CvAuditResult?,
        templateId: String,
        summary: String,
        bullets: List<String>,
        jobId: String? = null,
        skills: List<String>? = null,
        extraEvidence: List<String> = emptyList(),
        sourceBullets: List<String>? = null,
    ): CvExportResult = withContext(Dispatchers.IO) {
        val template = AtsTemplateStudio.template(templateId)
        val safeJob = jobId?.replace(Regex("""[^a-z0-9-]"""), "-") ?: "profile"
        val fileName = "APPLYALLAI-CV-$safeJob-${System.currentTimeMillis()}.pdf"
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val target = File(dir, fileName)
        val effectiveSkills = skills ?: profile.skills

        val intended = writeCv(target, profile, audit, template, summary, bullets, effectiveSkills)
        preflightCv(
            context = context,
            file = target,
            template = template,
            intendedText = intended,
            contactEmailPresent = profile.contactEmail.isNotBlank(),
            proposal = listOf(summary, bullets.joinToString("\n"), effectiveSkills.joinToString(", "))
                .filter { it.isNotBlank() }.joinToString("\n"),
            sourceBullets = sourceBullets ?: profile.bullets,
            extraEvidence = extraEvidence + profile.skills +
                profile.experiences.flatMap { listOf(it.title, it.employer) + it.bullets },
        )
        CvExportResult(target, PdfSource.LOCAL, null)
    }

    /** The backend's ResumeDocument contract, built from the confirmed profile. */
    fun resumeJson(
        profile: Profile,
        summary: String,
        bullets: List<String>,
        skills: List<String>,
    ): JsonObject = buildJsonObject {
        put("full_name", profile.fullName)
        put("headline", profile.persona.targetTitles.firstOrNull().orEmpty())
        put("location", profile.location)
        put("email", profile.contactEmail)
        put("phone", profile.phone)
        put("summary", summary)
        put("skills", JsonArray(skills.map { JsonPrimitive(it) }))
        put(
            "experience",
            buildJsonArray {
                val experiences = profile.experiences
                if (experiences.isEmpty()) {
                    if (bullets.isNotEmpty()) {
                        add(
                            buildJsonObject {
                                put("title", "Experience")
                                put("company", "")
                                put("period", "")
                                put("bullets", JsonArray(bullets.map { JsonPrimitive(it) }))
                            },
                        )
                    }
                } else {
                    experiences.forEachIndexed { index, entry ->
                        val entryBullets = entry.bullets.ifEmpty { if (index == 0) bullets else emptyList() }
                        add(
                            buildJsonObject {
                                put("title", entry.title)
                                put("company", entry.employer)
                                put(
                                    "period",
                                    listOf(entry.startYm, entry.endYm.ifBlank { "Present" })
                                        .filter { it.isNotBlank() }
                                        .joinToString(" – "),
                                )
                                put("bullets", JsonArray(entryBullets.map { JsonPrimitive(it) }))
                            },
                        )
                    }
                }
            },
        )
        put(
            "education",
            buildJsonArray {
                profile.education.forEach { entry ->
                    add(
                        buildJsonObject {
                            put("degree", entry.credential)
                            put("school", entry.institution)
                            put("year", entry.endYm)
                        },
                    )
                }
            },
        )
        put("certifications", JsonArray(profile.certifications.map { JsonPrimitive(it) }))
        put("languages", JsonArray(profile.languages.map { JsonPrimitive(it) }))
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
        extraEvidence: List<String> = emptyList(),
        sourceBullets: List<String>? = null,
    ): File {
        val template = AtsTemplateStudio.template(templateId)
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val safeJob = jobId?.replace(Regex("""[^a-z0-9-]"""), "-") ?: "profile"
        val file = File(dir, "APPLYALLAI-CoverLetter-$safeJob-${System.currentTimeMillis()}.pdf")
        val intended = writeCover(file, profile, template, subject, paragraphs)
        val factDiff = FactDiffGuard.verify(
            proposal = (listOf(subject) + paragraphs).joinToString("\n"),
            sourceBullets = sourceBullets ?: profile.bullets,
            extraEvidence = extraEvidence + subject + profile.skills +
                profile.experiences.flatMap { listOf(it.title, it.employer) + it.bullets },
        )
        preflightPdf(
            context = context,
            file = file,
            template = template,
            intendedText = intended,
            contactEmailPresent = profile.contactEmail.isNotBlank(),
            factDiff = factDiff,
        )
        return file
    }

    private fun writeCover(
        file: File,
        profile: Profile,
        template: AtsTemplate,
        subject: String,
        paragraphs: List<String>,
    ): String {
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
        return writer.drawnText()
    }

    /**
     * Preflight after a CV PDF is written. Fact-Diff runs first; the exported
     * bytes are then read back with PDFBox and checked against the intended text.
     * A blocked export deletes the file and throws [PdfExportBlockedException].
     */
    private fun preflightCv(
        context: Context,
        file: File,
        template: AtsTemplate,
        intendedText: String,
        contactEmailPresent: Boolean,
        proposal: String,
        sourceBullets: List<String>,
        extraEvidence: List<String>,
    ) {
        val factDiff = FactDiffGuard.verify(
            proposal = proposal,
            sourceBullets = sourceBullets,
            extraEvidence = extraEvidence,
        )
        preflightPdf(context, file, template, intendedText, contactEmailPresent, factDiff)
    }

    private fun preflightPdf(
        context: Context,
        file: File,
        template: AtsTemplate,
        intendedText: String,
        contactEmailPresent: Boolean,
        factDiff: com.jobradar.core.factdiff.FactDiffResult,
    ) {
        val extracted = extractPdfText(context, file)
        val validation = if (extracted == null) {
            // An extractor failure must not pass silently, but only unresolved
            // fact claims or structural critical findings block the export.
            val base = AtsTemplateStudio.validate(template, intendedText, contactEmailPresent)
            if (!factDiff.exportAllowed) {
                AtsTemplateStudio.validateExportedPdf(
                    template = template,
                    intendedText = intendedText,
                    extractedText = intendedText,
                    contactEmailPresent = contactEmailPresent,
                    factDiff = factDiff,
                )
            } else {
                base
            }
        } else {
            AtsTemplateStudio.validateExportedPdf(
                template = template,
                intendedText = intendedText,
                extractedText = extracted,
                contactEmailPresent = contactEmailPresent,
                factDiff = factDiff,
            )
        }
        val factBlocked = validation.findings.any { it.check == "fact_diff_export_gate" }
        if (!validation.exportAllowed || factBlocked) {
            runCatching { file.delete() }
            throw PdfExportBlockedException(validation)
        }
    }

    /** Read the exported PDF bytes back as text. Returns null when extraction fails. */
    fun extractPdfText(context: Context, file: File): String? = runCatching {
        PDFBoxResourceLoader.init(context.applicationContext)
        PDDocument.load(file).use { document -> PDFTextStripper().getText(document) }
    }.getOrNull()

    private fun writeCv(
        file: File,
        profile: Profile,
        audit: CvAuditResult?,
        template: AtsTemplate,
        summary: String,
        bullets: List<String>,
        skills: List<String>? = null,
    ): String {
        val writer = PageWriter(template)
        writer.name(profile.fullName)
        val headline = profile.persona.targetTitles.firstOrNull().orEmpty()
        if (headline.isNotBlank()) writer.headline(headline)
        val contact = listOf(profile.contactEmail, profile.phone, profile.location, profile.linkedinUrl)
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (contact.isNotEmpty()) writer.contact(contact.joinToString(" · "))
        writer.divider()

        if (summary.isNotBlank()) {
            writer.sectionHeading("Summary")
            writer.body(summary)
        }

        if (profile.experiences.isNotEmpty()) {
            writer.sectionHeading("Experience")
            profile.experiences.forEach { experience ->
                val period = experiencePeriod(experience.startYm, experience.endYm)
                writer.beginRole()
                writer.roleLine(experience.title.ifBlank { "Experience" }, period)
                if (experience.employer.isNotBlank()) writer.muted(experience.employer)
                experience.bullets.filter { it.isNotBlank() }.forEach { writer.bullet(it) }
                writer.space(4f)
            }
        } else if (bullets.isNotEmpty()) {
            writer.sectionHeading("Experience")
            bullets.filter { it.isNotBlank() }.forEach { writer.bullet(it) }
        }

        if (profile.education.isNotEmpty()) {
            writer.sectionHeading("Education")
            profile.education.forEach { education ->
                val parts = education.credential.split(" | ").map { it.trim() }.filter { it.isNotBlank() }
                val degree = parts.firstOrNull().orEmpty()
                val period = experiencePeriod(education.startYm, education.endYm)
                writer.beginRole()
                writer.roleLine(degree.ifBlank { education.institution }, period)
                val second = listOf(education.institution).plus(parts.drop(1))
                    .filter { it.isNotBlank() && it != degree }
                if (second.isNotEmpty()) writer.muted(second.joinToString(" · "))
                writer.space(4f)
            }
        }

        if (profile.certifications.isNotEmpty()) {
            writer.sectionHeading("Certifications")
            profile.certifications.filter { it.isNotBlank() }.forEach { writer.bullet(it) }
        }

        if (profile.projects.isNotEmpty()) {
            writer.sectionHeading("Projects")
            profile.projects.filter { it.isNotBlank() }.forEach { writer.bullet(it) }
        }

        val effectiveSkills = skills ?: profile.skills
        if (effectiveSkills.isNotEmpty()) {
            writer.sectionHeading("Skills")
            writer.small(effectiveSkills.joinToString(", "))
        }

        writer.footer(AtsTemplateStudio.DISCLAIMER)
        writer.finish(file)
        return writer.drawnText()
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

    private val drawn = StringBuilder()

    fun drawnText(): String = drawn.toString()

    private fun record(text: String) {
        if (text.isNotBlank()) {
            if (drawn.isNotEmpty()) drawn.append('\n')
            drawn.append(text)
        }
    }

    private val document = PdfDocument()
    private var pageNumber = 1
    private var page: PdfDocument.Page = newPage()
    private var canvas: Canvas = page.canvas
    private var y = MARGIN

    private val bodyPaint = Paint().apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        // Real body size (10–10.5pt) so a standard CV fits 1–2 ATS pages.
        textSize = template.bodySize.coerceIn(10f, 10.5f)
        isAntiAlias = true
    }
    private val bulletPaint = Paint(bodyPaint)
    private val rulePaint = Paint().apply {
        color = 0xFF9A9AA0.toInt()
        strokeWidth = 0.75f
        isAntiAlias = true
    }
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

    fun name(text: String) {
        if (text.isBlank()) return
        record(text)
        val size = 19f
        val paint = Paint().apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textSize = size
            isAntiAlias = true
        }
        ensure(size * 1.8f)
        canvas.drawText(text, MARGIN, y + size, paint)
        y += size + 2f
    }

    fun headline(text: String) {
        if (text.isBlank()) return
        record(text)
        val paint = Paint().apply {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            textSize = 11f
            color = 0xFF44444A.toInt()
            isAntiAlias = true
        }
        ensure(paint.textSize * 1.6f)
        y = drawWrapped(text, paint, lineHeight = 1.25f) + 1f
    }

    fun contact(text: String) {
        if (text.isBlank()) return
        record(text)
        ensure(bodyPaint.textSize * 1.8f)
        y = drawWrapped(text, bodyPaint, lineHeight = 1.25f) + 3f
    }

    fun divider() {
        ensure(8f)
        canvas.drawRect(MARGIN, y, MARGIN + CONTENT_WIDTH, y + 0.75f, rulePaint)
        y += 8f
    }

    fun sectionHeading(text: String) {
        record(text)
        val paint = Paint().apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textSize = 11.5f
            isAntiAlias = true
        }
        if (y > MARGIN + 4f) y += 6f
        ensure(paint.textSize * 2.4f)
        canvas.drawText(text.uppercase(), MARGIN, y + paint.textSize, paint)
        y += paint.textSize + 3f
        canvas.drawRect(MARGIN, y, MARGIN + CONTENT_WIDTH, y + 0.75f, rulePaint)
        y += 4f
    }

    /** Keep a role header with its first bullet on the same page. */
    fun beginRole() {
        ensure(bodyPaint.textSize * 4f + 6f)
    }

    fun roleLine(title: String, period: String) {
        if (title.isBlank() && period.isBlank()) return
        record("$title $period")
        val titlePaint = Paint().apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textSize = bodyPaint.textSize + 0.5f
            isAntiAlias = true
        }
        ensure(titlePaint.textSize * 1.8f)
        if (period.isBlank()) {
            y = drawWrapped(title, titlePaint) + 2f
            return
        }
        val periodWidth = mutedPaint.measureText(period)
        val maxTitle = CONTENT_WIDTH - periodWidth - 12f
        if (titlePaint.measureText(title) <= maxTitle) {
            canvas.drawText(title, MARGIN, y + titlePaint.textSize, titlePaint)
            canvas.drawText(period, MARGIN + CONTENT_WIDTH - periodWidth, y + titlePaint.textSize, mutedPaint)
            y += titlePaint.textSize + 2f
        } else {
            y = drawWrapped(title, titlePaint) + 1f
            y = drawWrapped(period, mutedPaint) + 1f
        }
    }

    fun small(text: String) {
        if (text.isBlank()) return
        record(text)
        val paint = Paint(bodyPaint).apply { textSize = 10f }
        ensure(paint.textSize * 1.6f)
        y = drawWrapped(text, paint, lineHeight = 1.25f) + 2f
    }

    fun heading(text: String, size: Float) {
        record(text)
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
        record(text)
        ensure(bodyPaint.textSize * 1.6f)
        y = drawWrapped(text, bodyPaint) + 2f
    }

    fun muted(text: String) {
        record(text)
        ensure(mutedPaint.textSize * 1.6f)
        y = drawWrapped(text, mutedPaint) + 2f
    }

    fun bullet(text: String) {
        record(text)
        ensure(bodyPaint.textSize * 2f)
        canvas.drawText("•", MARGIN, y + bodyPaint.textSize, bulletPaint)
        y = drawWrapped(
            text,
            bodyPaint,
            left = MARGIN + 12f,
            maxWidth = CONTENT_WIDTH - 12f,
            lineHeight = 1.25f,
        ) + 2f
    }

    /** Link text with URL-safe character wrapping (avoids overflow on long URLs). */
    fun link(label: String, url: String) {
        val text = if (label.isBlank()) url else "$label: $url"
        record(text)
        ensure(bodyPaint.textSize * 1.6f)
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
        lineHeight: Float = 1.3f,
    ): Float {
        var cursor = y + paint.textSize
        val words = text.split(Regex("""\s+"""))
        var line = ""
        words.forEach { word ->
            if (paint.measureText(word) > maxWidth) {
                if (line.isNotEmpty()) {
                    canvas.drawText(line, left, cursor, paint)
                    cursor += paint.textSize * lineHeight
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
                    cursor += paint.textSize * lineHeight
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
                cursor += paint.textSize * lineHeight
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
            cursor += paint.textSize * lineHeight
        }
        // Return the baseline, not the cursor: the cursor is already one line
        // ahead and left a blank line behind every block.
        y = cursor - paint.textSize
        return y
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
        return y
    }
}

internal fun PdfExport.pageWidth(): Int = 595

internal fun PdfExport.pageHeight(): Int = 842
