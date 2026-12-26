package com.jobradar.app.ui.feed

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jobradar.app.data.RankedListing
import com.jobradar.app.ui.components.EligibilityBadge
import com.jobradar.app.ui.components.RemoteScopeBadge
import com.jobradar.app.ui.components.SponsorLicenceBadge
import com.jobradar.app.ui.components.SponsorshipBadge
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.contracts.RemoteScope
import com.jobradar.core.contracts.SponsorLicence
import com.jobradar.core.contracts.SponsorshipState
import com.jobradar.core.match.MatchTier
import com.jobradar.core.match.label
import kotlin.math.roundToInt

@Composable
fun SegmentedPillTabBar(
    selected: JobsTab,
    onSelect: (JobsTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = ApplyAllTheme.palette
    Row(
        modifier
            .fillMaxWidth()
            .background(p.surfaceTrack, RoundedCornerShape(999.dp))
            .border(1.dp, p.border, RoundedCornerShape(999.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        JobsTab.entries.forEach { tab ->
            val isSelected = tab == selected
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (isSelected) p.accentPill else Color.Transparent)
                    .clickable { onSelect(tab) }
                    .padding(vertical = 9.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    tab.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) p.onAccentPill else p.secondaryText,
                )
            }
        }
    }
}

@Composable
fun SearchAndFilterBar(
    query: String,
    placeholder: String,
    activeFilters: Int = 0,
    onQueryChange: (String) -> Unit,
    locationLabel: String = "All",
    onLocationClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val p = ApplyAllTheme.palette
    val dividerColor = if (p.isDark) Color(0xFF3B434E) else Color(0xFFD0D7DE)
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = true,
        shape = RoundedCornerShape(999.dp),
        trailingIcon = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 4.dp),
            ) {
                Box(
                    Modifier
                        .padding(vertical = 6.dp)
                        .size(width = 1.dp, height = 20.dp)
                        .background(dividerColor),
                )
                Spacer(Modifier.size(4.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onLocationClick() }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        Icons.Filled.LocationOn,
                        contentDescription = "Location",
                        tint = p.secondaryText,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        locationLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = p.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 56.dp),
                    )
                    Icon(
                        Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        tint = p.secondaryText,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        },
    )
}

@Composable
fun QuickChipRow(
    chips: List<QuickChipSpec>,
    modifier: Modifier = Modifier,
) {
    val p = ApplyAllTheme.palette
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        chips.forEach { chip ->
            val bg = if (chip.selected) p.chipSelectedBg else p.chipUnselectedBg
            val border = if (chip.selected) p.chipSelectedBorder else p.chipUnselectedBorder
            val textColor = if (chip.selected) p.chipSelectedText else p.chipUnselectedText
            Row(
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(bg, RoundedCornerShape(999.dp))
                    .border(
                        BorderStroke(if (chip.selected) 1.5.dp else 1.dp, border),
                        RoundedCornerShape(999.dp),
                    )
                    .clickable(onClick = chip.onClick)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(chip.label, style = MaterialTheme.typography.labelSmall, color = textColor)
            }
        }
    }
}

@Composable
fun ResultsMetaRow(
    count: Int,
    sort: JobsSort,
    onSortChange: (JobsSort) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = ApplyAllTheme.palette
    var open by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$count ${if (count == 1) "job" else "jobs"}",
            style = MaterialTheme.typography.labelSmall,
            color = p.secondaryText,
            modifier = Modifier.weight(1f),
        )
        Box {
            Row(
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { open = true }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(sort.label, style = MaterialTheme.typography.labelSmall, color = p.primaryText)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = p.secondaryText)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                JobsSort.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = {
                            open = false
                            onSortChange(option)
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JobsHubCard(
    ranked: RankedListing,
    saved: Boolean,
    onOpen: () -> Unit,
    onTailor: () -> Unit,
) {
    val listing = ranked.listing
    val p = ApplyAllTheme.palette
    val match = ranked.matchResult
    val weakMatch = ranked.isWeakMatch()
    val strongPill = !match.isUnparsed &&
        (match.tier == MatchTier.STRONG_FIT || match.tier == MatchTier.GOOD_FIT)
    val badgeBg = if (strongPill) p.matchBadgeBg else p.chipSelectedBg
    val badgeBorder = if (strongPill) p.matchBadgeBorder else p.chipSelectedBorder
    val badgeText = if (strongPill) p.matchBadgeText else p.chipSelectedText
    val monogram = listing.employer.trim().firstOrNull()?.uppercase() ?: "?"
    Surface(
        color = p.surfaceCard,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, p.border),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.surfaceTrack),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(monogram, style = MaterialTheme.typography.labelLarge, color = p.accentPill)
                }
                Text(
                    listing.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .background(badgeBg, RoundedCornerShape(999.dp))
                        .border(1.dp, badgeBorder, RoundedCornerShape(999.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        if (match.isUnparsed) "Parsing pending" else "${match.overallScore}% · ${match.tier.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeText,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Text(
                "${listing.employer} · ${listing.location} · " +
                    if (listing.remote) "Remote" else listing.employmentType,
                style = MaterialTheme.typography.bodySmall,
                color = p.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!match.isUnparsed) {
                Text(
                    "${match.matchedSkills.size} matched · ${match.missingSkills.size} missing",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.secondaryText,
                )
            } else {
                Text(
                    "Job data incomplete · skills not parsed",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.secondaryText,
                )
            }
            blockedBadgeText(ranked)?.let { reason ->
                BlockedPill(badge = reason, modifier = Modifier.fillMaxWidth())
            }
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
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    postedLabel(listing.postedHoursAgo).replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.labelSmall,
                    color = p.secondaryText,
                )
                val salary = when {
                    listing.salaryMin != null && listing.salaryMax != null ->
                        "${formatSalary(listing.salaryMin!!)} – ${formatSalary(listing.salaryMax!!)}"
                    listing.salaryMin != null -> "From ${formatSalary(listing.salaryMin!!)}"
                    listing.salaryMax != null -> "Up to ${formatSalary(listing.salaryMax!!)}"
                    else -> null
                }
                if (salary != null) {
                    Text(salary, style = MaterialTheme.typography.labelSmall, color = p.secondaryText)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listing.skills.take(3).forEach { skill ->
                        Box(
                            Modifier
                                .background(p.chipSelectedBg, RoundedCornerShape(999.dp))
                                .border(1.dp, p.chipSelectedBorder.copy(alpha = 0.4f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                skill,
                                style = MaterialTheme.typography.labelSmall,
                                color = p.chipSelectedText,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (saved) {
                    Text("Saved", style = MaterialTheme.typography.labelSmall, color = p.accentPill)
                }
                TextButton(onClick = onTailor) { Text(if (weakMatch) "View gaps" else "Tailor CV →") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AllFiltersBottomSheet(
    draft: JobFilterState,
    previewCount: Int,
    showMatchControls: Boolean,
    onChange: (JobFilterState) -> Unit,
    onDismiss: () -> Unit,
    onReset: () -> Unit,
    onApply: () -> Unit,
) {
    val p = ApplyAllTheme.palette
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("All filters", style = MaterialTheme.typography.titleLarge)
            Text("Date posted", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "Any", 1 to "24h", 7 to "7d", 30 to "30d").forEach { (days, label) ->
                    FilterPill(
                        label = label,
                        selected = draft.postedWithinDays == days,
                        onClick = { onChange(draft.copy(postedWithinDays = days)) },
                    )
                }
            }
            Text("Work mode", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("All", "Remote", "Hybrid", "Onsite").forEach { label ->
                    val modeKey = when (label) {
                        "All" -> "all"
                        "Onsite" -> "onsite"
                        else -> label.lowercase()
                    }
                    FilterPill(
                        label = label,
                        selected = if (label == "All") draft.workModes.isEmpty() else modeKey in draft.workModes,
                        onClick = {
                            val next = com.jobradar.app.data.toggleWorkMode(draft.workModes, modeKey)
                            onChange(draft.copy(workModes = next))
                        },
                    )
                }
            }
            Text("Job type", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Full-time", "Part-time", "Contract", "Fractional", "Internship").forEach { value ->
                    FilterPill(
                        label = value,
                        selected = value in draft.employmentTypes,
                        onClick = {
                            val next = if (value in draft.employmentTypes) {
                                draft.employmentTypes - value
                            } else {
                                draft.employmentTypes + value
                            }
                            onChange(draft.copy(employmentTypes = next))
                        },
                    )
                }
            }
            Text("Experience level", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Intern", "Junior", "Mid", "Senior", "Lead", "Principal", "Director").forEach { value ->
                    FilterPill(
                        label = value,
                        selected = value in draft.seniorities,
                        onClick = {
                            val next = if (value in draft.seniorities) {
                                draft.seniorities - value
                            } else {
                                draft.seniorities + value
                            }
                            onChange(draft.copy(seniorities = next))
                        },
                    )
                }
            }
            Text(
                "Salary range · ${formatSalary(draft.minSalary)} – ${formatSalary(draft.maxSalary)}",
                style = MaterialTheme.typography.titleSmall,
            )
            RangeSlider(
                value = draft.minSalary.toFloat()..draft.maxSalary.toFloat(),
                onValueChange = { range ->
                    val low = ((range.start / 5000f).roundToInt() * 5000).coerceIn(0, 300_000)
                    val high = ((range.endInclusive / 5000f).roundToInt() * 5000).coerceIn(low, 300_000)
                    onChange(draft.copy(minSalary = low, maxSalary = high))
                },
                valueRange = 0f..300_000f,
                steps = 59,
            )
            ToggleRow(
                title = "Hide without salary",
                subtitle = "Show only jobs with a salary band.",
                checked = draft.hideWithoutSalary,
                onCheckedChange = { onChange(draft.copy(hideWithoutSalary = it)) },
            )
            Text("Location", style = MaterialTheme.typography.titleSmall)
            var locationQuery by remember(draft.location) { mutableStateOf("") }
            OutlinedTextField(
                value = locationQuery,
                onValueChange = { locationQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Type a city or country") },
                singleLine = true,
            )
            if (locationQuery.trim().isNotEmpty()) {
                val suggestions = com.jobradar.app.data.DiscoveryClient.searchLocations(locationQuery)
                Column(Modifier.fillMaxWidth()) {
                    suggestions.forEach { suggestion ->
                        TextButton(
                            onClick = {
                                val (countries, cities) = if (suggestion.type == "city") {
                                    com.jobradar.app.data.addLocationCity(
                                        draft.selectedCountries,
                                        draft.selectedCities,
                                        suggestion.name,
                                        suggestion.countryCode,
                                    )
                                } else {
                                    val nextCountries = (draft.selectedCountries + suggestion.code).distinct()
                                    nextCountries to draft.selectedCities
                                }
                                val display = (cities + countries).joinToString(", ")
                                onChange(
                                    draft.copy(
                                        selectedCountries = countries,
                                        selectedCities = cities,
                                        location = display,
                                    ),
                                )
                                locationQuery = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("${suggestion.name} (${suggestion.countryName})")
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                draft.selectedCities.forEach { city ->
                    Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(999.dp), color = ApplyAllTheme.palette.chipSelectedBg) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(city, modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.labelSmall)
                            TextButton(onClick = {
                                val nextCities = draft.selectedCities - city
                                onChange(draft.copy(selectedCities = nextCities, location = (nextCities + draft.selectedCountries).joinToString(", ")))
                            }) { Text("×") }
                        }
                    }
                }
                draft.selectedCountries.forEach { code ->
                    val (nextCountries, nextCities) = com.jobradar.app.data.removeLocationCountry(draft.selectedCountries, draft.selectedCities, code)
                    Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(999.dp), color = ApplyAllTheme.palette.chipUnselectedBg) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(code, modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.labelSmall)
                            TextButton(onClick = {
                                onChange(draft.copy(selectedCountries = nextCountries, selectedCities = nextCities, location = (nextCities + nextCountries).joinToString(", ")))
                            }) { Text("×") }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Also include global remote roles", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(
                    checked = draft.includeGlobalRemote,
                    onCheckedChange = { checked -> onChange(draft.copy(includeGlobalRemote = checked)) },
                )
            }
            ToggleRow(
                title = "Direct Apply",
                subtitle = "Hide aggregator redirect links.",
                checked = draft.directApplyOnly,
                onCheckedChange = { onChange(draft.copy(directApplyOnly = it)) },
            )
            ToggleRow(
                title = "Exclude agencies",
                subtitle = "Hide staffing and recruiting firms.",
                checked = draft.excludeAgencies,
                onCheckedChange = { onChange(draft.copy(excludeAgencies = it)) },
            )
            if (showMatchControls) {
                Text("Minimum match", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 60, 75, 90).forEach { value ->
                        FilterPill(
                            label = if (value == 0) "Any" else "$value%+",
                            selected = draft.minMatch == value,
                            onClick = { onChange(draft.copy(minMatch = value)) },
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onReset) { Text("Reset") }
                Button(
                    onClick = onApply,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                ) {
                    Text("Show $previewCount ${if (previewCount == 1) "Job" else "Jobs"}")
                }
            }
        }
    }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val p = ApplyAllTheme.palette
    val border = if (selected) p.chipSelectedBorder else p.chipUnselectedBorder
    val bg = if (selected) p.chipSelectedBg else p.chipUnselectedBg
    val textColor = if (selected) p.chipSelectedText else p.chipUnselectedText
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg, RoundedCornerShape(999.dp))
            .border(BorderStroke(if (selected) 1.5.dp else 1.dp, border), RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = textColor)
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val p = ApplyAllTheme.palette
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = p.primaryText)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = p.secondaryText)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
