package com.jobradar.app.ui.job

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jobradar.app.RadarUiState
import com.jobradar.app.RadarViewModel
import com.jobradar.app.data.CompanyAggregator
import com.jobradar.app.data.RankedListing
import com.jobradar.app.ui.components.EligibilityBadge
import com.jobradar.app.ui.components.SponsorshipBadge
import com.jobradar.app.ui.components.SponsorLicenceBadge
import com.jobradar.app.ui.components.RemoteScopeBadge
import com.jobradar.app.ui.feed.postedLabel
import com.jobradar.app.ui.theme.ApplyAllTheme
import com.jobradar.core.contracts.EligibilityState
import com.jobradar.core.insidetrack.OrgChart
import com.jobradar.core.jobs.DescriptionBlock
import com.jobradar.core.jobs.JobDescription
import com.jobradar.core.jobs.JobDescriptionFormatter
import com.jobradar.core.match.MatchNarrative
import com.jobradar.core.match.eligibilityReasonLabels
import com.jobradar.core.match.label
import com.jobradar.core.trust.EmployerLegitimacy
import com.jobradar.core.trust.ListingAuthenticity
import com.jobradar.core.trust.RecruitmentActivity
import com.jobradar.core.trust.TrustStatus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JobDeepDiveScreen(
    ranked: RankedListing,
    state: RadarUiState,
    vm: RadarViewModel,
) {
    val listing = ranked.listing
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val extras = ApplyAllTheme.extras
    val lifecycleOwner = LocalLifecycleOwner.current
    var paused by remember { mutableStateOf(false) }
    var trustExpanded by remember { mutableStateOf(false) }

    BackHandler { vm.closeJob() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    paused = true
                    vm.recordCustomTabEvent("pause", listing.applyUrl)
                }
                Lifecycle.Event.ON_RESUME -> if (paused) {
                    paused = false
                    vm.onReturnFromApply()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.urlCheck) {
        val check = state.urlCheck ?: return@LaunchedEffect
        if (check.ok) {
            vm.markApplyLaunched(listing.applyUrl)
            // Record launch timestamp on Custom Tab navigation/start.
            vm.recordCustomTabEvent("launch", listing.applyUrl)
            val uri = Uri.parse(listing.applyUrl)
            // No Custom Tabs capable browser: open the same link in any browser.
            runCatching {
                CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
            }.onFailure {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            }
        }
    }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.closeJob() }) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back to radar")
                }
                Text(
                    "Job deep dive",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.requestReport(listing.id) }) { Text("Report") }
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(listing.title, style = MaterialTheme.typography.headlineLarge)
                    Text(
                        "${postedLabel(listing.postedHoursAgo)} · ${listing.sourceName.ifBlank { listing.sourceLabel }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                DeepDiveBentoHeader(ranked = ranked, onTrustClick = { trustExpanded = true })

                TimelineStrip(listing)

                if (!ranked.score.eligible) {
                    SectionCard {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = extras.warning)
                            Text("Hard eligibility gate", style = MaterialTheme.typography.titleMedium)
                        }
                        ranked.score.blockers.forEach { blocker ->
                            Text("· $blocker", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            "Gates are shown separately from the score; this listing keeps its suitability score and carries a Blocked badge.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                        )
                    }
                }

                SectionCard {
                    Text("Match breakdown", style = MaterialTheme.typography.titleMedium)
                    val match = ranked.matchResult
                    val hasProfile = state.profile != null
                    Text(
                        if (match.isUnparsed) "Score unavailable" else MatchNarrative.scoreText(match),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (match.isUnparsed) {
                        Text(
                            MatchNarrative.recommendation(match, hasProfile),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            MatchNarrative.recommendation(match, hasProfile),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val matched = match.matchedSkills.take(12)
                        Text("Matched", style = MaterialTheme.typography.labelSmall, color = extras.success)
                        if (matched.isEmpty()) {
                            Text(
                                if (hasProfile) "No matched skills recorded." else "Upload your CV in Tailor CV to unlock personalized skill gaps.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                matched.forEach { skill ->
                                    Box(
                                        Modifier
                                            .background(ApplyAllTheme.palette.chipSelectedBg, RoundedCornerShape(999.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                    ) { Text(skill.canonical, style = MaterialTheme.typography.labelSmall, color = ApplyAllTheme.palette.chipSelectedText) }
                                }
                            }
                        }
                        val missingRequired = match.missingRequired.take(12)
                        val missingPreferred = match.missingPreferred.take(12)
                        if (missingRequired.isNotEmpty()) {
                            Text("Missing required", style = MaterialTheme.typography.labelSmall, color = extras.warning)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                missingRequired.forEach { skill ->
                                    Box(
                                        Modifier
                                            .background(extras.warningBg, RoundedCornerShape(999.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                    ) { Text(skill.canonical, style = MaterialTheme.typography.labelSmall, color = extras.warning) }
                                }
                            }
                        }
                        if (missingPreferred.isNotEmpty()) {
                            Text("Missing preferred", style = MaterialTheme.typography.labelSmall, color = extras.warning)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                missingPreferred.forEach { skill ->
                                    Box(
                                        Modifier
                                            .background(extras.warningBg, RoundedCornerShape(999.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                    ) { Text(skill.canonical, style = MaterialTheme.typography.labelSmall, color = extras.warning) }
                                }
                            }
                        }
                        if (missingRequired.isEmpty() && missingPreferred.isEmpty()) {
                            Text(
                                "No missing required or preferred skills recorded.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("Score breakdown", style = MaterialTheme.typography.titleSmall)
                        PlainBreakdownBar("Skills", (match.skillsScore ?: 0) / 100.0)
                        PlainBreakdownBar("Experience", (match.experienceScore ?: 0) / 100.0)
                        PlainBreakdownBar("Domain", (match.domainScore ?: 0) / 100.0)
                    }
                    Text(
                        "Fit and eligibility are separate. A strong fit does not change whether you are eligible.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }

                SectionCard {
                    Text("Eligibility, sponsorship & remote scope", style = MaterialTheme.typography.titleMedium)
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
                    ) {
                        EligibilityBadge(listing.eligibility)
                        SponsorshipBadge(listing.sponsorship)
                        SponsorLicenceBadge(listing.sponsorLicence)
                        RemoteScopeBadge(
                            listing.remoteScope,
                            region = listing.remoteRegion,
                            countries = listing.remoteCountries,
                        )
                    }
                    if (listing.eligibility == EligibilityState.UNCLEAR &&
                        listing.eligibilityBlockers.isNotEmpty()
                    ) {
                        Text("Why eligibility is unclear", style = MaterialTheme.typography.titleSmall)
                        eligibilityReasonLabels(listing.eligibilityBlockers).forEach { line ->
                            Text("· $line", style = MaterialTheme.typography.bodySmall, color = extras.muted)
                        }
                        Text(
                            "Add your residence country or work authorisation in your profile to check this.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                        )
                    }
                    if (listing.eligibilityEvidence.isNotEmpty()) {
                        Text("Eligibility evidence", style = MaterialTheme.typography.titleSmall)
                        listing.eligibilityEvidence.forEach { line ->
                            Text("· $line", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (listing.eligibility == EligibilityState.NOT_ELIGIBLE &&
                        listing.eligibilityBlockers.isNotEmpty()
                    ) {
                        Text("Blockers", style = MaterialTheme.typography.titleSmall)
                        eligibilityReasonLabels(listing.eligibilityBlockers).forEach { line ->
                            Text("! $line", style = MaterialTheme.typography.bodySmall, color = extras.danger)
                        }
                    }
                    if (listing.remoteCountries.isNotEmpty()) {
                        Text(
                            "Remote scope: ${listing.remoteScope.name.lowercase().replaceFirstChar { it.uppercase() }} · " +
                                listing.remoteCountries.joinToString(", "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                SectionCard {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Is this listing safe?", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { trustExpanded = !trustExpanded }) {
                            Text(if (trustExpanded) "Hide" else "Show why")
                        }
                    }
                    if (trustExpanded) {
                        TrustDimension("Employer legitimacy", listing.trust.employer.name)
                        TrustDimension("Listing authenticity", listing.trust.listing.name)
                        TrustDimension("Recruitment activity", listing.trust.activity.name)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        ranked.trust.evidence.forEach { line ->
                            Text("· $line", style = MaterialTheme.typography.bodySmall)
                        }
                        if (ranked.trust.blockers.isNotEmpty()) {
                            ranked.trust.blockers.forEach { line ->
                                Text("! $line", style = MaterialTheme.typography.bodySmall, color = extras.danger)
                            }
                        }
                    } else {
                        Text(
                            "Open the checklist to see why this listing has its trust status.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                val parsedDescription = remember(listing.description) { JobDescriptionFormatter.parse(listing.description) }
                var showMore by remember(listing.id) { mutableStateOf(false) }
                SectionCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Role Highlights", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        parsedDescription.compensation?.let { comp ->
                            Box(
                                Modifier
                                    .background(ApplyAllTheme.palette.chipSelectedBg, RoundedCornerShape(999.dp))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) { Text(comp, style = MaterialTheme.typography.labelSmall, color = ApplyAllTheme.palette.chipSelectedText) }
                        }
                    }
                    if (listing.isTruncated) {
                        Text(
                            "This posting may be cut off at the source.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.warning,
                        )
                    }
                    if (parsedDescription.roleSummary.isNotBlank()) {
                        Text("Overview", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            parsedDescription.roleSummary,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 4,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                    if (parsedDescription.responsibilities.isNotEmpty()) {
                        Text("Key Responsibilities", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        parsedDescription.responsibilities.take(4).forEach { bullet ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("•", style = MaterialTheme.typography.bodyMedium)
                                Text(bullet, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    if (parsedDescription.requirements.isNotEmpty()) {
                        Text("Key Requirements", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        parsedDescription.requirements.take(4).forEach { bullet ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("•", style = MaterialTheme.typography.bodyMedium)
                                Text(bullet, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    TextButton(onClick = { showMore = !showMore }) {
                        Text(if (showMore) "Hide full breakdown ▴" else "See more (full breakdown, company & legal) ▾")
                    }
                    if (showMore) {
                        if (parsedDescription.responsibilities.size > 4) {
                            Text("More Responsibilities", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            parsedDescription.responsibilities.drop(4).forEach { bullet ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("•", style = MaterialTheme.typography.bodyMedium)
                                    Text(bullet, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        if (parsedDescription.requirements.size > 4) {
                            Text("More Requirements", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            parsedDescription.requirements.drop(4).forEach { bullet ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("•", style = MaterialTheme.typography.bodyMedium)
                                    Text(bullet, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        if (parsedDescription.companyInfo.isNotEmpty()) {
                            Text("About Company", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            parsedDescription.companyInfo.forEach { p ->
                                Text(p, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        parsedDescription.additionalSections.forEach { section ->
                            Text(section.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            section.paragraphs.forEach { p -> Text(p, style = MaterialTheme.typography.bodyMedium) }
                            section.bullets.forEach { b ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("•", style = MaterialTheme.typography.bodyMedium)
                                    Text(b, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        if (parsedDescription.legalAndEeo.isNotEmpty()) {
                            Text("Legal / EEO", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            parsedDescription.legalAndEeo.forEach { p ->
                                Text(p, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                SectionCard {
                    val chart = remember(listing.id, listing.employer, listing.title, listing.description) {
                        OrgChart.extract(listing.employer, listing.title, listing.description)
                    }
                    val targetLinks = remember(listing.id, listing.employer, listing.title) {
                        OrgChart.inferTargetLinks(listing.employer, listing.title, listing.description)
                    }
                    var orgExpanded by remember(listing.id) { mutableStateOf(false) }
                    val reported = remember(listing.id) { mutableStateMapOf<String, Boolean>() }
                    Text(
                        if (chart.people.isEmpty()) "Hiring contacts & outreach" else "Inside Track · org chart",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        if (chart.named) "Hiring contacts named in this posting."
                        else "No named hiring contact in this posting.",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                    if (chart.people.isEmpty()) {
                        Text(
                            "Roles to target: hiring manager · recruiter · team lead.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = { openExternal(context, chart.searchUrl) },
                            label = { Text("Find on LinkedIn") },
                        )
                        if (chart.people.isNotEmpty()) {
                            TextButton(onClick = { orgExpanded = !orgExpanded }) {
                                Text(if (orgExpanded) "Hide org chart" else "Show org chart")
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        targetLinks.forEach { link ->
                            AssistChip(
                                onClick = { openExternal(context, link.queryUrl) },
                                label = { Text(link.label) },
                            )
                        }
                    }
                    val outreachDraft = remember(listing.id) {
                        OrgChart.buildOutreachDraft(
                            contactName = chart.people.firstOrNull { it.name.isNotBlank() }?.name,
                            company = listing.employer,
                            jobTitle = listing.title,
                            topSkills = if (ranked.matchResult.isUnparsed) emptyList() else ranked.matchResult.matchedSkills.map { it.canonical },
                        )
                    }
                    Text("Outreach message", style = MaterialTheme.typography.titleSmall)
                    Text(
                        outreachDraft,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(outreachDraft))
                        vm.update { it.copy(message = "Outreach message copied") }
                    }) { Text("Copy message") }
                    if (orgExpanded) {
                        chart.people.forEach { person ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        person.name.ifBlank { person.roleTitle },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    val detail = listOfNotNull(
                                        person.roleTitle.takeIf { person.name.isNotBlank() },
                                        person.email,
                                    ).joinToString(" · ")
                                    if (detail.isNotBlank()) {
                                        Text(detail, style = MaterialTheme.typography.labelSmall, color = extras.muted)
                                    }
                                    Text(person.sourceNote, style = MaterialTheme.typography.labelSmall, color = extras.muted)
                                }
                                when {
                                    person.name.isNotBlank() -> {
                                        val key = person.name
                                        TextButton(
                                            onClick = {
                                                reported[key] = true
                                                vm.report("Wrong person: $key (${person.roleTitle}) at ${listing.employer}")
                                            },
                                            enabled = reported[key] != true,
                                        ) {
                                            Text(if (reported[key] == true) "Reported" else "Wrong person")
                                        }
                                    }
                                    !person.email.isNullOrBlank() -> TextButton(
                                        onClick = { openExternal(context, "mailto:${person.email}") },
                                    ) { Text("Email") }
                                }
                            }
                        }
                    }
                }

                val company = remember(listing.id, state.feed) {
                    CompanyAggregator.buildSnapshot(ranked, state.feed)
                }
                val otherRoles = company.others(ranked)
                SectionCard {
                    var companyExpanded by remember(listing.id) { mutableStateOf(false) }
                    Text("Company snapshot", style = MaterialTheme.typography.titleMedium)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "${company.openRoles.size}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = ApplyAllTheme.palette.accentPill,
                        )
                        Text(
                            if (company.openRoles.size == 1) "open role in your feed" else "open roles in your feed",
                            style = MaterialTheme.typography.labelSmall,
                            color = extras.muted,
                        )
                    }
                    Text(
                        listOfNotNull(
                            company.primaryLocation?.takeIf { it.isNotBlank() },
                            company.domain,
                            if (company.activeHirer) "Hiring more than one role" else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (otherRoles.isNotEmpty()) {
                        TextButton(onClick = { companyExpanded = !companyExpanded }) {
                            Text(
                                if (companyExpanded) "Hide other roles"
                                else "View all ${otherRoles.size} other roles ▾",
                            )
                        }
                        if (companyExpanded) {
                            otherRoles.take(20).forEach { other ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            other.listing.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            "${other.listing.location} · ${postedLabel(other.listing.postedHoursAgo)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = extras.muted,
                                        )
                                    }
                                    TextButton(onClick = { vm.openJob(other.listing.id) }) { Text("Open") }
                                }
                            }
                        }
                    }
                }

                val check = state.urlCheck
                if (check != null) {
                    Text(
                        if (check.ok) "Link revalidated (${check.detail})" else "Pre-apply check failed: ${check.detail}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (check.ok) extras.success else extras.danger,
                    )
                }

            }

            // Sticky bottom bar: track the role or start tailoring from any scroll position.
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { vm.toggleSave(listing.id) },
                    modifier = Modifier.weight(1f),
                ) { Text(if (listing.id in state.saved) "Tracked" else "Track") }
                OutlinedButton(
                    onClick = { vm.checkApplyLink() },
                    enabled = !state.applyInFlight,
                    modifier = Modifier.weight(1f),
                ) { Text(if (state.applyInFlight) "Checking…" else "Apply") }
                val match = ranked.matchResult
                Button(
                    onClick = {
                        val draft = state.drafts[listing.id]
                        if (draft != null) vm.reviewDraft(listing.id) else vm.openSniper()
                    },
                    enabled = state.profile != null && !match.isUnparsed,
                    modifier = Modifier.weight(2f),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = ApplyAllTheme.palette.accentPill,
                        contentColor = ApplyAllTheme.palette.onAccentPill,
                    ),
                ) { Text(if (match.isUnparsed) "Review posting first" else "Tailor CV") }
            }
        }
    }
}

/** POSTED / CLOSES / SOURCE strip. */
@Composable
private fun TimelineStrip(listing: com.jobradar.app.data.Listing) {
    val extras = ApplyAllTheme.extras
    val posted = (dateLabel(listing.postedAt) ?: postedLabel(listing.postedHoursAgo))
        .replace(Regex("^posted\\s+", RegexOption.IGNORE_CASE), "")
    val closes = closingLabel(listing.closingAt)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TimelineCell("POSTED", posted, Modifier.weight(1f))
        TimelineCell("CLOSES", closes, Modifier.weight(1f))
        TimelineCell("SOURCE", listing.sourceName.ifBlank { listing.sourceLabel }, Modifier.weight(1f))
    }
}

@Composable
private fun TimelineCell(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier,
    ) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = ApplyAllTheme.extras.muted,
            )
            Text(value, style = MaterialTheme.typography.labelLarge, maxLines = 2)
        }
    }
}

private fun parseInstant(value: String?): java.time.Instant? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { java.time.Instant.parse(text) }.getOrNull()
        ?: runCatching { java.time.OffsetDateTime.parse(text).toInstant() }.getOrNull()
}

private fun dateLabel(value: String?): String? {
    val instant = parseInstant(value) ?: return null
    return java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.US)
        .withZone(java.time.ZoneOffset.UTC)
        .format(instant)
}

private fun closingLabel(value: String?): String {
    val instant = parseInstant(value) ?: return "Not listed"
    val days = java.time.Duration.between(java.time.Instant.now(), instant).toDays()
    val date = dateLabel(value)
    return when {
        days < 0 -> "Closed"
        days == 0L -> "Today"
        else -> "$date · ${days}d left"
    }
}

private fun openExternal(context: Context, target: String) {
    if (target.isBlank()) return
    runCatching {
        if (target.startsWith("mailto:")) {
            context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(target)))
        } else {
            CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, Uri.parse(target))
        }
    }
}

/** Structured description: headings, paragraphs, bullets, links, EEO toggle. */
@Composable
private fun JobDescriptionBody(raw: String) {
    val parsed = remember(raw) { JobDescription.parse(raw) }
    var showEeo by remember(raw) { mutableStateOf(false) }
    val linkColor = MaterialTheme.colorScheme.primary
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        parsed.body.forEach { block -> DescriptionBlockView(block, linkColor) }
        val eeo = parsed.eeo
        if (eeo != null) {
            if (showEeo) eeo.forEach { block -> DescriptionBlockView(block, linkColor) }
            TextButton(
                onClick = { showEeo = !showEeo },
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(
                    if (showEeo) "Hide EEO notice" else "Show EEO notice",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DescriptionBlockView(block: DescriptionBlock, linkColor: Color) {
    when (block) {
        is DescriptionBlock.Heading -> Text(
            block.text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        is DescriptionBlock.Bullet -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("•", style = MaterialTheme.typography.bodyMedium)
            Text(
                linkifiedText(block.text, linkColor),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        is DescriptionBlock.Paragraph -> Text(
            linkifiedText(block.text, linkColor),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** Makes emails and URLs tappable without pulling in a Markdown dependency. */
private fun linkifiedText(text: String, linkColor: Color): AnnotatedString = buildAnnotatedString {
    val pattern = Regex("""(https?://[^\s<>()]+)|([A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,})""")
    var cursor = 0
    pattern.findAll(text).forEach { match ->
        append(text.substring(cursor, match.range.first))
        val raw = match.value
        var visible = raw
        var trailing = ""
        while (visible.isNotEmpty() && visible.last() in ".,;:)]}") {
            trailing = visible.last() + trailing
            visible = visible.dropLast(1)
        }
        if (visible.isNotEmpty()) {
            val target = if (match.groupValues[1].isNotEmpty()) visible else "mailto:$visible"
            withLink(
                LinkAnnotation.Url(
                    target,
                    TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                ),
            ) { append(visible) }
            append(trailing)
        } else {
            append(raw)
        }
        cursor = match.range.last + 1
    }
    append(text.substring(cursor))
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}

@Composable
private fun TrustDimension(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun BreakdownRow(label: String, value: Double) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(220.dp))
        Box(
            Modifier
                .weight(1f)
                .height(6.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(value.coerceIn(0.0, 1.0).toFloat())
                    .fillMaxHeight()
                    .background(
                        ApplyAllTheme.palette.accentPill,
                        RoundedCornerShape(3.dp),
                    ),
            )
        }
        Text("${(value * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
    }
}

/** Plain-English label above a bar. No method names, no model names. */
@Composable
private fun PlainBreakdownBar(label: String, value: Double) {
    val safe = value.coerceIn(0.0, 1.0)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text("${(safe * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(safe.toFloat())
                    .fillMaxHeight()
                    .background(ApplyAllTheme.palette.accentPill, RoundedCornerShape(3.dp)),
            )
        }
    }
}

/** One Bento block that lists skills as chips, or a single plain sentence. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BentoSkillCard(
    title: String,
    subtitle: String,
    skills: List<String>,
    emptyText: String,
    positive: Boolean,
) {
    val extras = ApplyAllTheme.extras
    SectionCard {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(subtitle, style = MaterialTheme.typography.labelSmall, color = extras.muted)
        if (skills.isEmpty()) {
            Text(
                emptyText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                skills.forEach { skill ->
                    Box(
                        Modifier
                            .background(
                                if (positive) ApplyAllTheme.palette.chipSelectedBg else extras.warningBg,
                                RoundedCornerShape(999.dp),
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            skill,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (positive) ApplyAllTheme.palette.chipSelectedText else extras.warning,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Bento header: monogram, trust chip, a 2x2 grid of fit and freshness, the
 * matched and missing skills, and the work setup.
 */
@Composable
private fun DeepDiveBentoHeader(ranked: RankedListing, onTrustClick: () -> Unit) {
    val listing = ranked.listing
    val extras = ApplyAllTheme.extras
    val match = ranked.matchResult
    val verified = ranked.trust.status == TrustStatus.VERIFIED_DIRECT ||
        ranked.trust.status == TrustStatus.VERIFIED_BOARD_AGENCY

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    listing.employer.take(2).uppercase(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(listing.employer, style = MaterialTheme.typography.bodyMedium)
                Text(listing.location, style = MaterialTheme.typography.labelSmall, color = extras.muted)
            }
            AssistChip(
                onClick = onTrustClick,
                label = { Text(if (verified) "✓ Verified listing" else "⚠ Check source") },
            )
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.weight(1f),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        match.overallScore?.let { "$it%" } ?: "—",
                        style = MaterialTheme.typography.headlineMedium,
                        color = ApplyAllTheme.palette.accentPill,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(match.tier.label, style = MaterialTheme.typography.labelLarge, color = ApplyAllTheme.palette.accentPill)
                    Text(
                        if (match.isUnparsed) "Parsing pending" else "Single score",
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.weight(1f),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        postedLabel(listing.postedHoursAgo),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text("Freshness", style = MaterialTheme.typography.labelSmall, color = extras.muted)
                    Text(
                        listing.employmentType.ifBlank { "Full-Time" },
                        style = MaterialTheme.typography.labelSmall,
                        color = extras.muted,
                    )
                }
            }
        }

        val unparsedText = if (match.isUnparsed) "Score unavailable until this posting is parsed." else null
        BentoSkillCard(
            title = "Your edge",
            subtitle = "Skills that match this role",
            skills = if (match.isUnparsed) emptyList() else match.matchedSkills.map { it.canonical }.take(12),
            emptyText = unparsedText ?: "No matched skills recorded.",
            positive = true,
        )
        BentoSkillCard(
            title = "Gap to address",
            subtitle = "Highlight these in your CV",
            skills = if (match.isUnparsed) emptyList() else match.missingSkills.map { it.canonical }.take(12),
            emptyText = unparsedText ?: "No missing skills recorded.",
            positive = false,
        )

        val visaText = when (listing.sponsorship.name) {
            "PROVIDED" -> "Visa sponsored ✓"
            "NOT_PROVIDED" -> "No visa sponsorship"
            else -> "Visa: not mentioned"
        }
        val remoteText = when (listing.workMode.lowercase()) {
            "remote" -> "Remote"
            "hybrid" -> "Hybrid"
            "onsite" -> "On-site"
            else -> "On-site / unspecified"
        }
        SectionCard {
            Text("Work setup & visa", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "${listing.location} · $remoteText · $visaText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
