package com.jarvis.agent.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.HudColors
import com.jarvis.agent.LedgerSectionLabel
import com.jarvis.agent.MarcusFonts
import com.jarvis.agent.abilities.Ability
import com.jarvis.agent.abilities.AbilityCatalog
import com.jarvis.agent.service.StarkPhoneState
import com.jarvis.agent.tactileClickable

/**
 * A readable view of the same bundled registry used by the Ability Matrix.
 * This is an implementation catalog, not a live activity or connector-status feed.
 */
@Composable
fun DashboardScreen(
    catalog: AbilityCatalog,
    phoneState: StarkPhoneState,
    brainConfigured: Boolean,
    modifier: Modifier = Modifier
) {
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val filtered = remember(selectedCategory, catalog.abilities) {
        catalog.abilities.filter { selectedCategory == null || it.category == selectedCategory }
    }
    val counts = catalog.counts

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp)
    ) {
        item("header") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LedgerSectionLabel("Ability index", "Bundled registry · not live activity")
                Text(
                    "Capabilities, without the inflated claims.",
                    fontFamily = MarcusFonts.Editorial,
                    fontSize = 30.sp,
                    color = HudColors.Ivory,
                    lineHeight = 36.sp
                )
                Text(
                    "Ready describes an implementation path, not a successful execution. Setup entries require a connector, model or device hook that is not implemented.",
                    color = HudColors.Ash,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            }
        }
        item("counts") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DashboardStat("ENTRIES", counts.total.toString(), HudColors.Champagne, Modifier.weight(1f))
                DashboardStat("READY*", counts.ready.toString(), HudColors.Sage, Modifier.weight(1f))
                DashboardStat("SETUP", counts.setup.toString(), HudColors.Amber, Modifier.weight(1f))
            }
        }
        item("categories") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                item("all") {
                    DashboardCategoryChip("All", selectedCategory == null) { selectedCategory = null }
                }
                items(catalog.categories) { category ->
                    DashboardCategoryChip(category, selectedCategory == category) {
                        selectedCategory = if (selectedCategory == category) null else category
                    }
                }
            }
        }
        item("legend") {
            Text(
                "${counts.limited} limited · ${counts.api} API · ${counts.setup} setup. * Ready means an implementation path exists; permissions, target-app support, provider configuration and real-world effects still apply. Expand an entry for this handset's detectable warnings.",
                fontFamily = MarcusFonts.Mono,
                fontSize = 9.sp,
                color = HudColors.Muted,
                lineHeight = 15.sp
            )
        }
        if (filtered.isEmpty()) {
            item("empty") {
                Text("No abilities in this category.", color = HudColors.Ash, fontSize = 13.sp)
            }
        }
        items(filtered, key = { it.id }) { ability ->
            DashboardAbilityRow(
                ability = ability,
                expanded = expandedId == ability.id,
                attention = if (expandedId == ability.id) {
                    catalog.attentionRequired(ability, phoneState, brainConfigured)
                } else {
                    emptyList()
                },
                onToggle = { expandedId = if (expandedId == ability.id) null else ability.id }
            )
        }
    }
}

@Composable
private fun DashboardCategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontSize = 11.sp, maxLines = 1) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = HudColors.Champagne.copy(alpha = 0.13f),
            selectedLabelColor = HudColors.SoftBrass,
            containerColor = HudColors.Recessed,
            labelColor = HudColors.Ash
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = HudColors.Hairline,
            selectedBorderColor = HudColors.ChampagneDim
        )
    )
}

@Composable
private fun DashboardStat(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(HudColors.Graphite, RoundedCornerShape(12.dp))
            .border(1.dp, HudColors.Hairline, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(value, fontFamily = MarcusFonts.Editorial, fontSize = 25.sp, color = color)
        Text(label, fontFamily = MarcusFonts.Mono, fontSize = 8.sp, letterSpacing = 0.6.sp, color = HudColors.Ash)
    }
}

@Composable
private fun DashboardAbilityRow(
    ability: Ability,
    expanded: Boolean,
    attention: List<String>,
    onToggle: () -> Unit
) {
    val accent = dashboardStatusColor(ability.status)
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .tactileClickable(onClick = onToggle)
                .padding(vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .size(7.dp)
                            .background(accent, CircleShape)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(ability.name, color = HudColors.Ivory, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            ability.category.uppercase(),
                            fontFamily = MarcusFonts.Mono,
                            fontSize = 8.sp,
                            letterSpacing = 0.6.sp,
                            color = HudColors.Muted
                        )
                    }
                }
                Text(
                    ability.status.uppercase(),
                    fontFamily = MarcusFonts.Mono,
                    fontSize = 9.sp,
                    color = accent,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            Text(ability.description, color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp)
            Text(
                "${ability.execution.uppercase()}  ·  ${if (expanded) "COLLAPSE ▲" else "DETAILS ▼"}",
                fontFamily = MarcusFonts.Mono,
                fontSize = 8.sp,
                color = HudColors.Champagne
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .background(HudColors.Recessed, RoundedCornerShape(12.dp))
                    .padding(13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(ability.details, color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp)
                Text("REQUIREMENTS", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Champagne)
                ability.requirements.forEach { requirement ->
                    Text("• $requirement", color = HudColors.Ivory, fontSize = 12.sp, lineHeight = 18.sp)
                }
                Text("CURRENT PHONE / SETUP", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Amber)
                if (attention.isEmpty()) {
                    Text(
                        "No missing permission was detectable in this snapshot. This does not verify a target app, provider or real-world effect.",
                        color = HudColors.Ash,
                        fontSize = 11.sp,
                        lineHeight = 17.sp
                    )
                } else {
                    attention.forEach { warning ->
                        Text("• $warning", color = HudColors.Amber, fontSize = 11.sp, lineHeight = 17.sp)
                    }
                }
            }
        }
        HorizontalDivider(color = HudColors.Hairline)
    }
}

private fun dashboardStatusColor(status: String): Color = when (status) {
    "ready" -> HudColors.Sage
    "limited" -> HudColors.Amber
    "api" -> HudColors.Champagne
    else -> HudColors.Oxide
}
