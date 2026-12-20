package com.jobradar.app.ui.audit

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jobradar.app.ui.theme.MonoTextStyle
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.core.audit.AuditPillar
import com.jobradar.core.audit.PillarScore
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val axisLabels = mapOf(
    AuditPillar.QUANTIFIABLE_IMPACT to "Impact",
    AuditPillar.LIVE_MARKET_FIT to "Market fit",
    AuditPillar.ATS_PARSEABILITY to "ATS",
    AuditPillar.LANGUAGE_AND_CLARITY to "Clarity",
    AuditPillar.HYGIENE_AND_CONSISTENCY to "Hygiene",
)

/**
 * 5-axis radar chart (spec 1.1 step 8). Each axis is a pillar normalised to its
 * own maximum, so a 20/20 ATS pillar reads as full length next to the 30-point
 * Impact axis.
 */
@Composable
fun AuditRadarChart(
    pillars: List<PillarScore>,
    modifier: Modifier = Modifier,
    inkColor: Color? = null,
    gridColor: Color? = null,
) {
    val resolvedInk = inkColor ?: MaterialTheme.colorScheme.onBackground
    val resolvedGrid = gridColor ?: MaterialTheme.colorScheme.outline
    val accent = ApplyAllTheme.palette.accentPill
    val measurer = rememberTextMeasurer()
    val labelStyle = MonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = resolvedInk)
    Canvas(modifier = modifier.fillMaxWidth().height(260.dp)) {
        val topInset = 6.dp.toPx()
        val labelInset = 34.dp.toPx()
        val center = Offset(size.width / 2f, size.height / 2f + topInset)
        val radius = min(size.width, size.height) / 2f - labelInset
        if (radius <= 0f) return@Canvas
        val count = 5

        fun point(index: Int, factor: Float): Offset {
            val angle = -Math.PI / 2 + index * 2 * Math.PI / count
            return Offset(
                x = center.x + (cos(angle) * radius * factor).toFloat(),
                y = center.y + (sin(angle) * radius * factor).toFloat(),
            )
        }

        // Grid rings + axes.
        listOf(0.25f, 0.5f, 0.75f, 1f).forEach { ring ->
            val path = Path()
            for (i in 0 until count) {
                val p = point(i, ring)
                if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            path.close()
            drawPath(path, color = resolvedGrid, style = Stroke(width = 1f))
        }
        for (i in 0 until count) {
            drawLine(resolvedGrid, center, point(i, 1f), strokeWidth = 1f)
        }

        // Value polygon.
        val scores = (0 until count).map { index ->
            val pillar = pillars.getOrNull(index) ?: return@map 0f
            (pillar.score / pillar.pillar.maxScore).toFloat().coerceIn(0f, 1f)
        }
        val polygon = Path()
        scores.forEachIndexed { index, value ->
            val p = point(index, value)
            if (index == 0) polygon.moveTo(p.x, p.y) else polygon.lineTo(p.x, p.y)
        }
        polygon.close()
        drawPath(polygon, color = accent.copy(alpha = 0.45f))
        drawPath(polygon, color = resolvedInk, style = Stroke(width = 2f))
        scores.forEachIndexed { index, value ->
            drawCircle(resolvedInk, radius = 3.5f, center = point(index, value))
        }

        // Axis labels, offset slightly away from the chart.
        scores.indices.forEach { index ->
            val anchor = point(index, 1.18f)
            val label = axisLabels[pillars.getOrNull(index)?.pillar] ?: ""
            val layout = measurer.measure(label, labelStyle)
            drawText(
                textLayoutResult = layout,
                topLeft = Offset(
                    anchor.x - layout.size.width / 2f,
                    anchor.y - layout.size.height / 2f,
                ),
            )
        }
    }
}
