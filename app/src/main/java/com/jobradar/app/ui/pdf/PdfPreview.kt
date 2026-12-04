package com.jobradar.app.ui.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.jobradar.app.ui.theme.LocalRadarColors
import java.io.File

/**
 * Renders the exact pending single-column CV PDF with PdfRenderer, so the
 * preview is the same bytes that the export buttons will publish.
 */
@Composable
fun PdfPagePreview(path: String?, modifier: Modifier = Modifier) {
    val extras = LocalRadarColors.current
    val bitmaps = remember(path) { path?.let { renderAllPages(File(it)) } }
    if (bitmaps == null || bitmaps.isEmpty()) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "PDF preview is rendering…",
                style = MaterialTheme.typography.bodySmall,
                color = extras.muted,
            )
            Text(
                "The first Keep / Revert / Edit re-renders this preview.",
                style = MaterialTheme.typography.labelSmall,
                color = extras.muted,
            )
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            bitmaps.forEachIndexed { index, bitmap ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "Page ${index + 1} of ${bitmaps.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Pending PDF page ${index + 1}",
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(androidx.compose.ui.graphics.Color.White)
                            .padding(4.dp),
                    )
                }
            }
        }
    }
}

private fun renderAllPages(file: File): List<Bitmap>? {
    if (!file.exists() || file.length() == 0L) return null
    return runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                if (renderer.pageCount == 0) return null
                (0 until renderer.pageCount).map { index ->
                    renderer.openPage(index).use { page ->
                        val scale = 1240f / page.width
                        val bitmap = Bitmap.createBitmap(
                            (page.width * scale).toInt(),
                            (page.height * scale).toInt(),
                            Bitmap.Config.ARGB_8888,
                        )
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap
                    }
                }
            }
        }
    }.getOrNull()
}

private fun renderFirstPage(file: File): Bitmap? {
    if (!file.exists() || file.length() == 0L) return null
    return runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                if (renderer.pageCount == 0) return null
                renderer.openPage(0).use { page ->
                    val scale = 1240f / page.width
                    val bitmap = Bitmap.createBitmap(
                        (page.width * scale).toInt(),
                        (page.height * scale).toInt(),
                        Bitmap.Config.ARGB_8888,
                    )
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }
        }
    }.getOrNull()
}
