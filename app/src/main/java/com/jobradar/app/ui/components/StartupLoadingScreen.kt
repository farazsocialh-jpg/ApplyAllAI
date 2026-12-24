package com.jobradar.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.StartupGateState
import com.jobradar.app.StartupStepStatus
import com.jobradar.app.ui.theme.ApplyAllTheme

@Composable
fun StartupLoadingScreen(
    state: RadarUiState,
    onRetry: () -> Unit,
    onContinueOffline: () -> Unit,
) {
    val startup = state.startup
    val extras = ApplyAllTheme.extras
    val dark = ApplyAllTheme.palette.isDark
    val track = if (dark) ApplyAllTheme.palette.surfaceTrack.copy(alpha = 0.7f)
        else ApplyAllTheme.palette.surfaceTrack

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(12.dp))
            RadarSplashEmblem()
            Spacer(Modifier.height(16.dp))
            Text(
                "Building your job radar",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            Text(
                "This only takes a few seconds.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.weight(1f))
            StartupChecklistCard(startup, track, onRetry, onContinueOffline, extras)
            Spacer(Modifier.weight(1f))

            Text(
                "All CV parsing stays private on your device.",
                style = MaterialTheme.typography.labelSmall,
                color = extras.muted,
                modifier = Modifier.padding(bottom = 8.dp),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun RadarSplashEmblem() {
    val transition = rememberInfiniteTransition(label = "radar-sweep")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "radar-progress",
    )
    val sweepAngle = progress * 360f
    val ring1Scale = 0.6f + 0.7f * progress
    val ring1Alpha = 0.5f * (1f - progress)
    val ring2Progress = (progress + 0.5f) % 1f
    val ring2Scale = 0.6f + 0.7f * ring2Progress
    val ring2Alpha = 0.5f * (1f - ring2Progress)

    val scaleAnim = remember { androidx.compose.animation.core.Animatable(0.85f) }
    val alphaAnim = remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        scaleAnim.animateTo(1f, animationSpec = spring(dampingRatio = 0.7f, stiffness = 300f))
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        alphaAnim.animateTo(1f, animationSpec = tween(durationMillis = 600))
    }
    val scaleEntrance = scaleAnim.value
    val alphaEntrance = alphaAnim.value

    Box(Modifier.size(160.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(160.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension / 2f
            // pulsing rings
            drawCircle(
                color = Color(0xFF58A6FF).copy(alpha = ring1Alpha),
                radius = radius * ring1Scale,
                center = center,
                style = Stroke(width = 2.dp.toPx()),
            )
            drawCircle(
                color = Color(0xFF58A6FF).copy(alpha = ring2Alpha),
                radius = radius * ring2Scale,
                center = center,
                style = Stroke(width = 2.dp.toPx()),
            )
            // sweep arc
            drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        Color(0xFF58A6FF).copy(alpha = 0.45f),
                        Color.Transparent,
                    ),
                    center = center,
                ),
                startAngle = sweepAngle,
                sweepAngle = 90f,
                useCenter = true,
                topLeft = Offset(center.x - radius, center.y - radius),
                size = Size(radius * 2f, radius * 2f),
            )
        }
        Box(
            Modifier
                .size(64.dp)
                .graphicsLayerScale(scaleEntrance)
                .graphicsLayerAlpha(alphaEntrance),
            contentAlignment = Alignment.Center,
        ) {
            ApplyAllLogoMark(Modifier.size(64.dp))
        }
    }
}

// extension helpers to avoid import of graphicsLayer lambda ambiguity
private fun Modifier.graphicsLayerScale(scale: Float): Modifier =
    this.then(androidx.compose.ui.Modifier.graphicsLayer { scaleX = scale; scaleY = scale })

private fun Modifier.graphicsLayerAlpha(alpha: Float): Modifier =
    this.then(androidx.compose.ui.Modifier.graphicsLayer { this.alpha = alpha })

@Composable
private fun StartupChecklistCard(
    startup: StartupGateState,
    track: Color,
    onRetry: () -> Unit,
    onContinueOffline: () -> Unit,
    extras: com.jobradar.app.ui.theme.RadarExtraColors,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = startup.progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 420),
        label = "startup-progress",
    )
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // slim rounded pill progress bar
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(track),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(animatedProgress)
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF58A6FF)),
                )
            }

            StartupStepRowNew(
                pending = "Checking saved cache",
                done = "Saved cache checked",
                status = startup.cacheStatus,
                trailing = when {
                    startup.cacheStatus == StartupStepStatus.PENDING -> null
                    startup.savedCount > 0 -> "${startup.savedCount} saved"
                    else -> "Fresh start"
                },
            )
            StartupStepRowNew(
                pending = "Fetching latest jobs",
                done = "Latest jobs loaded",
                status = startup.fetchStatus,
                offlineFallback = startup.hasOfflineFallback,
                trailing = when {
                    startup.fetchStatus == StartupStepStatus.FAILED && startup.hasOfflineFallback ->
                        "Offline — using cache"
                    startup.fetchedCount > 0 -> "${startup.fetchedCount} jobs"
                    else -> null
                },
            )
            StartupStepRowNew(
                pending = "Matching roles & skills",
                done = "Roles & skills matched",
                status = startup.matchingStatus,
                trailing = if (startup.matchTotal > 0) "${startup.matchProcessed} / ${startup.matchTotal}" else null,
            )
            StartupStepRowNew(
                pending = "Ranking your best fits",
                done = "Best fits ranked",
                status = startup.rankingStatus,
                trailing = startup.matchCount?.let { "$it matches" },
            )

            if (startup.errorMessage != null && !startup.hasOfflineFallback) {
                Text(
                    startup.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = extras.warning,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.OutlinedButton(onClick = onRetry) { Text("Retry") }
                }
            }
        }
    }
}

@Composable
private fun StartupStepRowNew(
    pending: String,
    done: String,
    status: StartupStepStatus,
    offlineFallback: Boolean = false,
    trailing: String? = null,
) {
    val extras = ApplyAllTheme.extras
    val offline = status == StartupStepStatus.FAILED && offlineFallback
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when {
                offline -> Box(
                    Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(extras.muted.copy(alpha = 0.6f)),
                )
                status == StartupStepStatus.DONE -> Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = Color(0xFF238636),
                    modifier = Modifier.size(18.dp),
                )
                status == StartupStepStatus.IN_PROGRESS -> CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = Color(0xFF58A6FF),
                )
                else -> Box(
                    Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(extras.muted.copy(alpha = 0.4f)),
                )
            }
        }
        Text(
            text = when {
                offline -> "Offline mode · Using saved jobs"
                status == StartupStepStatus.DONE -> done
                else -> pending
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (status == StartupStepStatus.PENDING || offline) extras.muted else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 12.dp).weight(1f),
        )
        if (trailing != null && status != StartupStepStatus.PENDING) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Text(
                    trailing,
                    style = MaterialTheme.typography.labelSmall,
                    color = extras.muted,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}
