package com.jobradar.app.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.jobradar.app.RadarUiState
import com.jobradar.app.StartupGateState
import com.jobradar.app.StartupStepStatus
import com.jobradar.app.ui.theme.ApplyAllTheme


/**
 * Option 2 startup screen: brand mark, one pill progress bar, and the three
 * real bootstrap steps. It covers the whole window, so the feed never flashes
 * half-loaded underneath it.
 */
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
            Spacer(Modifier.height(24.dp))
            ApplyAllLogoMark(Modifier.size(72.dp))
            Spacer(Modifier.height(16.dp))
            Text(
                "ApplyAllAI",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                "AI Job Application Assistant",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.weight(1f))
            StartupChecklistCard(startup, track, onRetry, onContinueOffline)
            Spacer(Modifier.weight(1f))

            Text(
                "Building your job radar",
                style = MaterialTheme.typography.labelSmall,
                color = extras.muted,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
    }

}

@Composable
private fun StartupChecklistCard(
    startup: StartupGateState,
    track: Color,
    onRetry: () -> Unit,
    onContinueOffline: () -> Unit,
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(track),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(animatedProgress)
                            .height(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(ApplyAllTheme.palette.accentPill),
                    )
                }
                Text(
                    "${(animatedProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }

            StartupStepRow(
                "Waking search service...",
                "Search service ready",
                startup.serviceStatus,
                offlineFallback = startup.hasOfflineFallback,
            )
            StartupStepRow("Loading filters & locations...", "Filters & locations loaded", startup.filtersStatus)
            StartupStepRow(
                "Fetching job listings...",
                "Job listings ready",
                startup.listingsStatus,
                offlineFallback = startup.hasOfflineFallback,
            )
            StartupStepRow(
                pending = "Matching roles to your CV profile...",
                done = "Profile matches ready",
                status = startup.matchingStatus,
            )

            if (startup.errorMessage != null && !startup.hasOfflineFallback) {
                Text(
                    startup.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = ApplyAllTheme.extras.warning,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onRetry) { Text("Retry") }
                    if (startup.hasOfflineFallback) {
                        TextButton(onClick = onContinueOffline) { Text("Continue offline") }
                    }
                }
            }
        }
    }
}

@Composable
private fun StartupStepRow(
    pending: String,
    done: String,
    status: StartupStepStatus,
    offlineFallback: Boolean = false,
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
                    tint = ApplyAllTheme.palette.accentPill,
                    modifier = Modifier.size(18.dp),
                )
                status == StartupStepStatus.IN_PROGRESS -> CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = ApplyAllTheme.palette.accentPill,
                )
                status == StartupStepStatus.FAILED -> Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = extras.warning,
                    modifier = Modifier.size(18.dp),
                )
                else -> Box(
                    Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(extras.muted.copy(alpha = 0.6f)),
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
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}
