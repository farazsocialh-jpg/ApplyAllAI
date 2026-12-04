package com.jobradar.app.ui.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.jobradar.app.ui.theme.LocalRadarColors
import java.io.File

/**
 * Renders the exact pending single-column CV PDF with PdfRenderer, so the
 * preview is the same bytes that the export buttons will publish. Pinch to zoom
 * (spec 2.3 stage 5); every page is rendered, not just the first.
 */
@Composable
fun PdfPagePreview(path: String?, modifier: Modifier = Modifier) {
    val extras = LocalRadarColors.current
    val pages = remember(path) { path?.let { renderPages(File(it)) }.orEmpty() }
    var zoom by remember(path) { mutableStateOf(1f) }
    val transformState = rememberTransformableState { zoomChange, _, _ ->
        zoom = (zoom * zoomChange).coerceIn(1f, 4f)
    }
    if (pages.isEmpty()) {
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
            modifier = modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                }
                .transformable(transformState),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            pages.forEachIndexed { index, bitmap ->
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "Pending CV PDF preview, page ${index + 1}",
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

private fun renderPages(file: File): List<Bitmap> {
    if (!file.exists() || file.length() == 0L) return emptyList()
    return runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                (0 until renderer.pageCount).mapNotNull { index ->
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
    }.getOrDefault(emptyList())
}
