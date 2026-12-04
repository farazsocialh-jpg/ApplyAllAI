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
import com.jobradar.core.templates.TemplateStudioDesign
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object PdfExport {
    fun pendingCv(
        context: Context,
        profile: com.jobradar.core.profile.Profile,
        audit: CvAuditResult,
        template: AtsTemplate,
        summary: String,
        bullets: List<String>,
        skills: List<String>? = null,
        fileName: String = "pending-cv.pdf",
    ): File {
        val file = File(context.cacheDir, fileName)
        writeCv(file, profile, audit, template, summary, bullets, skills)
        return file
    }

    fun exportCv(
        context: Context,
        profile: com.jobradar.core.profile.Profile,
        audit: CvAuditResult,
        template: AtsTemplate,
        summary: String,
        bullets: List<String>,
        skills: List<String>? = null,
        jobId: String? = null,
        fileName: String = "cv.pdf",
    ): File {
        val safeJob = jobId?.replace(Regex("[^a-z0-9-]"), "-") ?: "profile"
        val file = File(context.cacheDir, "${safeJob}-${fileName}")
        writeCv(file, profile, audit, template, summary, bullets, skills)
        return file
    }

    fun pendingCover(
        context: Context,
        profile: com.jobradar.core.profile.Profile,
        subject: String,
        paragraphs: List<String>,
        templateId: String,
        fileName: String = "pending-cover.pdf",
    ): File {
        val file = File(context.cacheDir, fileName)
        writeCover(file, profile, subject, paragraphs, templateId)
        return file
    }

    fun exportCover(
        context: Context,
        profile: com.jobradar.core.profile.Profile,
        subject: String,
        paragraphs: List<String>,
        templateId: String,
        jobId: String? = null,
        fileName: String = "cover.pdf",
    ): File {
        val safeJob = jobId?.replace(Regex("[^a-z0-9-]"), "-") ?: "profile"
        val file = File(context.cacheDir, "${safeJob}-${fileName}")
        writeCover(file, profile, subject, paragraphs, templateId)
        return file
    }

    private fun writeCv(
        file: File,
        profile: com.jobradar.core.profile.Profile,
        audit: CvAuditResult,
        template: AtsTemplate,
        summary: String,
        bullets: List<String>,
        skills: List<String>? = null,
    ) {
        val effectiveSkills = skills ?: profile.skills
        val document = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(pageWidth(), pageHeight(), 1).create()
        val page = document.startPage(pageInfo)
        val canvas = page.canvas
        val paint = Paint()
        paint.textSize = 12f
        paint.typeface = Typeface.DEFAULT
        var y = 50f
        canvas.drawText(profile.fullName, 50f, y, paint)
        y += paint.textSize * 1.5f
        canvas.drawText(summary, 50f, y, paint)
        y += paint.textSize * 1.5f
        for (bullet in bullets) {
            canvas.drawText("- $bullet", 50f, y, paint)
            y += paint.textSize * 1.3f
        }
        y += paint.textSize * 0.5f
        for (skill in effectiveSkills) {
            canvas.drawText(skill, 50f, y, paint)
            y += paint.textSize * 1.3f
        }
        document.finishPage(page)
        FileOutputStream(file).use { document.writeTo(it) }
        document.close()
    }

    private fun writeCover(
        file: File,
        profile: com.jobradar.core.profile.Profile,
        subject: String,
        paragraphs: List<String>,
        templateId: String,
    ) {
        val document = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(pageWidth(), pageHeight(), 1).create()
        val page = document.startPage(pageInfo)
        val canvas = page.canvas
        val paint = Paint()
        paint.textSize = 12f
        paint.typeface = Typeface.DEFAULT
        var y = 50f
        canvas.drawText(subject, 50f, y, paint)
        y += paint.textSize * 1.5f
        for (paragraph in paragraphs) {
            canvas.drawText(paragraph, 50f, y, paint)
            y += paint.textSize * 1.3f
        }
        document.finishPage(page)
        FileOutputStream(file).use { document.writeTo(it) }
        document.close()
    }

    internal fun PdfExport.pageWidth(): Int = 595

    internal fun PdfExport.pageHeight(): Int = 842
}