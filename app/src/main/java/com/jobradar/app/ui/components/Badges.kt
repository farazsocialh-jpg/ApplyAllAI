package com.jobradar.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.jobradar.app.ui.theme.LocalRadarColors
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.RemoteScope
import com.jobradar.core.contracts.SponsorLicence
import com.jobradar.core.contracts.SponsorshipState

/** Small pill used for status badges. */
@Composable
fun StatusPillBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val bg = color.copy(alpha = 0.14f)
    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .background(bg, RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        )
    }
}

@Composable
fun EligibilityBadge(state: EligibilityState, modifier: Modifier = Modifier) {
    val extras = LocalRadarColors.current
    val (text, color) = when (state) {
        EligibilityState.ELIGIBLE -> "Eligible" to extras.success
        EligibilityState.UNCLEAR -> "Eligibility unclear" to extras.muted
        EligibilityState.NOT_ELIGIBLE -> "Not eligible" to extras.danger
    }
    StatusPillBadge(text = text, color = color, modifier = modifier)
}

@Composable
fun SponsorshipBadge(state: SponsorshipState, modifier: Modifier = Modifier) {
    val extras = LocalRadarColors.current
    val (text, color) = when (state) {
        SponsorshipState.PROVIDED -> "Sponsors visa" to extras.success
        SponsorshipState.NOT_PROVIDED -> "No sponsorship" to extras.danger
        SponsorshipState.UNKNOWN -> "Sponsorship unknown" to extras.muted
    }
    StatusPillBadge(text = text, color = color, modifier = modifier)
}

@Composable
fun SponsorLicenceBadge(licence: SponsorLicence, modifier: Modifier = Modifier) {
    val extras = LocalRadarColors.current
    val (text, color) = when (licence) {
        SponsorLicence.LICENSED -> "Licensed sponsor" to extras.success
        SponsorLicence.NOT_LISTED -> "Not on register" to extras.muted
        SponsorLicence.UNKNOWN -> "Licence unknown" to extras.muted
    }
    StatusPillBadge(text = text, color = color, modifier = modifier)
}

@Composable
fun RemoteScopeBadge(scope: RemoteScope, region: String? = null, countries: List<String> = emptyList(), modifier: Modifier = Modifier) {
    val extras = LocalRadarColors.current
    val text = when (scope) {
        RemoteScope.WORLDWIDE -> "Worldwide remote"
        RemoteScope.REGION -> "Region: ${region ?: "region"}"
        RemoteScope.COUNTRY -> "Remote: ${countries.take(3).joinToString(", ")}"
        RemoteScope.UNCLEAR -> "Remote scope unclear"
    }
    StatusPillBadge(text = text, color = extras.muted, modifier = modifier)
}

@Composable
fun EvidenceRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        )
    }
}
