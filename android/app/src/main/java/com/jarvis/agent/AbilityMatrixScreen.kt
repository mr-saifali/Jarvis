package com.jarvis.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.jarvis.agent.abilities.Ability
import com.jarvis.agent.abilities.AbilityCatalog
import com.jarvis.agent.service.StarkPhoneState

@Composable
fun AbilityMatrixScreen(
    catalog: AbilityCatalog,
    phoneState: StarkPhoneState,
    brainConfigured: Boolean,
    modifier: Modifier = Modifier,
    onUseCommand: (String) -> Unit,
    onOpenSetup: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val filtered = remember(query, category, catalog.abilities) { catalog.filter(query, category) }
    val counts = catalog.counts

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item("header") {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                LedgerSectionLabel("Ability index", "Searchable on-device catalog · expandable implementation details")
                Text("What Marcus can actually do.", fontFamily = MarcusFonts.Editorial, fontSize = 32.sp, color = HudColors.Ivory)
                Text(
                    "${counts.total} entries · ${counts.ready} ready · ${counts.limited} limited · ${counts.api} API · ${counts.setup} setup · ${counts.voice} voice examples",
                    fontFamily = MarcusFonts.Mono,
                    fontSize = 9.sp,
                    color = HudColors.Champagne,
                    lineHeight = 15.sp
                )
                Text("A label is not a promise about every phone, target app or provider. Current warnings come from this handset's snapshot.", color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        item("search") {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Search abilities, commands or permissions") },
                placeholder = { Text("Try brightness, WhatsApp, weather, OAuth…") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = MarcusFieldColors()
            )
        }
        item("categories") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                item {
                    AbilityFilterChip("All", category == null) { category = null }
                }
                items(catalog.categories) { item ->
                    AbilityFilterChip(item, category == item) { category = if (category == item) null else item }
                }
            }
        }
        item("legend") {
            Column(modifier = Modifier.fillMaxWidth().background(HudColors.Recessed, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("READY  Implementation exists; permissions and device support still apply.\nLIMITED  Android, provider or verification limits apply.\nAPI  Named Brain skill; not necessarily a voice command.\nSETUP  Connector, model or device hook is not implemented.", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Ash, lineHeight = 15.sp)
                TextButton(onClick = onOpenSetup, modifier = Modifier.align(Alignment.End)) { Text("Open Setup & access →", color = HudColors.Champagne) }
            }
        }
        if (filtered.isEmpty()) {
            item("empty") {
                Column(modifier = Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("No matching ability", color = HudColors.Ivory, fontWeight = FontWeight.Medium)
                    Text("Clear the search or choose another category. The catalog does not invent unsupported abilities.", color = HudColors.Ash, fontSize = 12.sp)
                }
            }
        }
        items(filtered, key = { it.id }) { ability ->
            AbilityLedgerRow(
                ability = ability,
                expanded = expandedId == ability.id,
                attention = if (expandedId == ability.id) catalog.attentionRequired(ability, phoneState, brainConfigured) else emptyList(),
                onToggle = { expandedId = if (expandedId == ability.id) null else ability.id },
                onUseCommand = onUseCommand
            )
        }
        item("footer") {
            Text("Sensitive actions keep their validated Brain path and explicit approval where marked. Calls, SMS, messaging and deletions never bypass those gates through local-first mode.", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Muted, lineHeight = 15.sp)
        }
    }
}

@Composable
private fun AbilityFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontSize = 11.sp) },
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
private fun AbilityLedgerRow(
    ability: Ability,
    expanded: Boolean,
    attention: List<String>,
    onToggle: () -> Unit,
    onUseCommand: (String) -> Unit
) {
    val accent = abilityColor(ability.status)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .tactileClickable(onClick = onToggle)
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.Top) {
                androidx.compose.foundation.layout.Box(modifier = Modifier.size(7.dp).padding(top = 5.dp).background(accent, CircleShape))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(ability.name, color = HudColors.Ivory, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(ability.category.uppercase(), fontFamily = MarcusFonts.Mono, fontSize = 8.sp, letterSpacing = 0.7.sp, color = HudColors.Muted)
                }
            }
            Text(ability.status.uppercase(), fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = accent, modifier = Modifier.padding(start = 8.dp))
        }
        Text(ability.description, color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(ability.execution.uppercase(), fontFamily = MarcusFonts.Mono, fontSize = 8.sp, color = HudColors.Champagne)
            if (ability.voice) Text("VOICE", fontFamily = MarcusFonts.Mono, fontSize = 8.sp, color = HudColors.Sage)
            if (ability.sensitive) Text("SENSITIVE", fontFamily = MarcusFonts.Mono, fontSize = 8.sp, color = HudColors.Oxide)
            Text(if (expanded) "COLLAPSE ▲" else "DETAILS ▼", fontFamily = MarcusFonts.Mono, fontSize = 8.sp, color = HudColors.Muted)
        }
        if (expanded) {
            Column(modifier = Modifier.fillMaxWidth().background(HudColors.Recessed, RoundedCornerShape(12.dp)).padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ability.details, color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp)
                Text("REQUIREMENTS", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Champagne)
                ability.requirements.forEach { requirement -> Text("• $requirement", color = HudColors.Ivory, fontSize = 12.sp, lineHeight = 18.sp) }
                Text("CURRENT PHONE / SETUP", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Amber)
                if (attention.isNotEmpty()) {
                    attention.forEach { warning -> Text("• $warning", color = HudColors.Amber, fontSize = 12.sp, lineHeight = 18.sp) }
                } else {
                    Text("No missing permission was detectable in this snapshot. Target-app, provider and real-world effects are still verified at execution.", color = HudColors.Ash, fontSize = 11.sp, lineHeight = 17.sp)
                }
                Text("EXAMPLES", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Champagne)
                ability.examples.forEach { example ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(example, modifier = Modifier.weight(1f), fontFamily = MarcusFonts.Mono, fontSize = 10.sp, color = HudColors.Ivory)
                        if (ability.voice) TextButton(onClick = { onUseCommand(example) }) { Text("Use", color = HudColors.Champagne) }
                    }
                }
                if (ability.sensitive) Text("Review recipient, content and consequence. Explicit approval is required where marked; delivery is never fabricated.", color = HudColors.Oxide, fontSize = 11.sp, lineHeight = 17.sp)
            }
        }
    }
    HorizontalDivider(color = HudColors.Hairline)
}

private fun abilityColor(status: String): Color = when (status) {
    "ready" -> HudColors.Sage
    "limited" -> HudColors.Amber
    "api" -> HudColors.Champagne
    else -> HudColors.Oxide
}
