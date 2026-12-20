package com.jobradar.app.ui.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import com.jobradar.app.data.CvDraftInfo
import com.jobradar.app.data.RankedListing
import com.jobradar.app.ui.theme.LocalRadarColors
import com.jobradar.app.ui.theme.MonoTextStyle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.app.ui.components.EligibilityBadge
import com.jobradar.app.ui.components.SponsorshipBadge
import com.jobradar.app.ui.components.SponsorLicenceBadge
import com.jobradar.app.ui.components.RemoteScopeBadge
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.RemoteScope
import com.jobradar.core.contracts.SponsorLicence
import com.jobradar.core.contracts.SponsorshipState
import com.jobradar.core.match.MatchDna
import com.jobradar.core.trust.TrustAssessment
import com.jobradar.core.trust.TrustStatus

fun postedLabel(hours: Double): String = when {
    hours < 1 -> "just posted"
    hours < 48 -> "posted ${hours.toInt()}h ago"
    else -> "posted ${(hours / 24).toInt()}d ago"
}

@Composable
fun TrustPill(trust: TrustAssessment, modifier: Modifier = Modifier) {
    val extras = LocalRadarColors.current
    val (background, content) = when (trust.status) {
        TrustStatus.VERIFIED_DIRECT -> ApplyAllTheme.palette.accentPill to ApplyAllTheme.palette.onAccentPill
        TrustStatus.VERIFIED_BOARD_AGENCY -> ApplyAllTheme.palette.accentPill.copy(alpha = 0.35f) to
            MaterialTheme.colorScheme.onSurface
        TrustStatus.PLAUSIBLE -> extras.warning.copy(alpha = 0.16f) to extras.warning
        TrustStatus.UNCERTAIN -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        TrustStatus.QUARANTINED -> extras.danger.copy(alpha = 0.14f) to extras.danger
        TrustStatus.CLOSED_OR_REMOVED -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    val icon = when (trust.status) {
        TrustStatus.VERIFIED_DIRECT -> Icons.Filled.CheckCircle
        TrustStatus.VERIFIED_BOARD_AGENCY -> Icons.Filled.Info
        else -> Icons.Filled.Warning
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(12.dp), tint = content)
            Text(
                text = trust.status.label,
                style = MaterialTheme.typography.labelSmall,
                color = content,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * Blocked text for a ranked listing, or null when no gate blocks it.
 * The reason comes from the backend decision, so the card never invents one.
 */
fun blockedBadgeText(ranked: RankedListing): String? = ranked.score.blockedBadge

/** Blocked-state badge, following the same icon + text pill pattern as TrustPill. */
@Composable
fun BlockedPill(badge: String, modifier: Modifier = Modifier) {
    val danger = LocalRadarColors.current.danger
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(danger.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(12.dp), tint = danger)
            Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall,
                color = danger,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
fun MatchDnaStrip(dna: MatchDna, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        DnaBar("Skills", dna.skillBar)
        DnaBar("Experience", dna.experienceBar)
        DnaBar("Domain", dna.domainBar)
    }
}

@Composable
private fun DnaBar(label: String, value: Float) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(70.dp),
        )
        Box(
            Modifier
                .weight(1f)
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(value.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(ApplyAllTheme.palette.accentPill),
            )
        }
    }
}

@Composable
fun MatchScoreBadge(
    percent: Int,
    tierLabel: String,
    blocked: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.width(88.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Text(
            // The fit score is retained even when a hard gate blocks the role.
            text = "$percent%",
            style = MaterialTheme.typography.headlineSmall.merge(MonoTextStyle),
            fontWeight = FontWeight.Bold,
            color = if (blocked) LocalRadarColors.current.danger else MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = if (blocked) "blocked" else tierLabel,
            style = MaterialTheme.typography.labelSmall,
            color = if (blocked) LocalRadarColors.current.danger else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JobCard(
    ranked: RankedListing,
    saved: Boolean,
    reported: Boolean = false,
    applied: Boolean = false,
    onOpen: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    draft: CvDraftInfo? = null,
    onReviewDraft: () -> Unit = {},
) {
    val listing = ranked.listing
    val salary = if (listing.salaryMin != null || listing.salaryMax != null) {
        "${listing.salaryMin ?: ""}–${listing.salaryMax ?: ""}".trim('–')
    } else listing.employmentType
    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(listing.title, style = MaterialTheme.typography.titleLarge)
                    Text(
                        "${listing.employer} · ${listing.location} · $salary",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    blockedBadgeText(ranked)?.let { reason ->
                        BlockedPill(badge = reason)
                    }
                    @OptIn(ExperimentalLayoutApi::class)
                    // Only known facts are shown; an unclear or unknown state is not a pill.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (listing.eligibility != EligibilityState.UNCLEAR) EligibilityBadge(listing.eligibility)
                        if (listing.sponsorship != SponsorshipState.UNKNOWN) SponsorshipBadge(listing.sponsorship)
                        if (listing.sponsorLicence != SponsorLicence.UNKNOWN) SponsorLicenceBadge(listing.sponsorLicence)
                        if (listing.remoteScope != RemoteScope.UNCLEAR) {
                            RemoteScopeBadge(
                                listing.remoteScope,
                                region = listing.remoteRegion,
                                countries = listing.remoteCountries,
                            )
                        }
                    }
                }
                Box(
                    Modifier
                        .background(ApplyAllTheme.palette.matchBadgeBg, RoundedCornerShape(999.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        ranked.fit.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = ApplyAllTheme.palette.matchBadgeText,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Button(
                onClick = onOpen,
                modifier = Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = ApplyAllTheme.palette.accentPill,
                    contentColor = ApplyAllTheme.palette.onAccentPill,
                ),
            ) { Text("Tailor CV") }
        }
    }
}
