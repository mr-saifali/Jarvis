package com.jarvis.agent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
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
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item("header") {
            HudGlassCard(accent = HudColors.TitaniumGold) {
                Text("STARK ABILITY MATRIX", fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 1.6.sp, color = HudColors.TitaniumGold, fontWeight = FontWeight.Bold)
                Text("${counts.total} detailed ability areas", style = MaterialTheme.typography.headlineSmall, color = HudColors.IceWhite, fontWeight = FontWeight.Bold)
                Text(
                    "An implementation label is not a promise that every phone, app, or provider supports it. Expand any entry for exact requirements and current phone warnings.",
                    fontSize = 12.sp,
                    color = HudColors.MutedSlate
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DiagChip("READY", counts.ready.toString(), HudColors.SuccessNeon, Modifier.weight(1f))
                    DiagChip("LIMITED", counts.limited.toString(), HudColors.TitaniumGold, Modifier.weight(1f))
                    DiagChip("API", counts.api.toString(), HudColors.ArcCyan, Modifier.weight(1f))
                    DiagChip("SETUP", counts.setup.toString(), HudColors.ErrorRed, Modifier.weight(1f))
                }
                Text("${counts.voice} entries include natural-language examples  //  Catalog stored on-device", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = HudColors.ArcCyan)
            }
        }
        item("search") {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Search abilities, commands, or permissions") },
                placeholder = { Text("Try brightness, WhatsApp, weather, OAuth…") },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = HudColors.ArcCyan,
                    unfocusedBorderColor = HudColors.GlassBorder,
                    cursorColor = HudColors.ArcCyan
                )
            )
        }
        item("categories") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(selected = category == null, onClick = { category = null }, label = { Text("All") })
                }
                items(catalog.categories) { item ->
                    FilterChip(selected = category == item, onClick = { category = if (category == item) null else item }, label = { Text(item, fontSize = 11.sp) })
                }
            }
        }
        item("legend") {
            HudGlassCard {
                Text("STATUS KEY", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = HudColors.ArcCyan)
                Text("READY  Implementation exists; permissions and device support still apply.\nLIMITED  Android, provider, or verification limits apply.\nAPI  Named Brain API skill; not necessarily a voice command.\nSETUP  Connector, model, or device hook is not implemented yet.", fontSize = 11.sp, color = HudColors.MutedSlate, lineHeight = 18.sp)
                TextButton(onClick = onOpenSetup, modifier = Modifier.align(Alignment.End)) { Text("OPEN CLEARANCE MATRIX →", color = HudColors.ArcCyan) }
            }
        }
        if (filtered.isEmpty()) {
            item("empty") {
                HudGlassCard {
                    Text("No matching ability", style = MaterialTheme.typography.titleMedium, color = HudColors.IceWhite)
                    Text("Clear the search or choose another category. The catalog does not invent unsupported abilities.", color = HudColors.MutedSlate)
                }
            }
        }
        items(filtered, key = { it.id }) { ability ->
            AbilityCard(
                ability = ability,
                expanded = expandedId == ability.id,
                attention = if (expandedId == ability.id) catalog.attentionRequired(ability, phoneState, brainConfigured) else emptyList(),
                onToggle = { expandedId = if (expandedId == ability.id) null else ability.id },
                onUseCommand = onUseCommand
            )
        }
        item("footer") {
            Text(
                "Sensitive actions are never executed by the local-first parser. Calls, SMS, messaging, deletions, and uncertain requests require the validated Brain path and explicit approval where marked.",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = HudColors.TitaniumGold,
                lineHeight = 16.sp,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun AbilityCard(
    ability: Ability,
    expanded: Boolean,
    attention: List<String>,
    onToggle: () -> Unit,
    onUseCommand: (String) -> Unit
) {
    val accent = abilityColor(ability.status)
    HudGlassCard(modifier = Modifier.clickable(onClick = onToggle), accent = accent) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(ability.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = HudColors.IceWhite)
                Text(ability.category.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.sp, color = HudColors.MutedSlate)
            }
            HudBadge(ability.status, accent)
        }
        Text(ability.description, fontSize = 13.sp, color = HudColors.IceWhite)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HudBadge(ability.execution, HudColors.ArcCyan)
            if (ability.voice) HudBadge("VOICE", HudColors.SuccessNeon)
            if (ability.sensitive) HudBadge("SENSITIVE", HudColors.ErrorRed)
        }
        Text(if (expanded) "TAP TO COLLAPSE  ▲" else "DETAILS & EXAMPLES  ▼", fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = accent)

        if (expanded) {
            HorizontalDivider(color = HudColors.GlassBorder)
            Text(ability.details, fontSize = 12.sp, color = HudColors.MutedSlate, lineHeight = 19.sp)
            Text("REQUIREMENTS", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = HudColors.TitaniumGold)
            ability.requirements.forEach { requirement ->
                Text("• $requirement", fontSize = 12.sp, color = HudColors.IceWhite)
            }
            if (attention.isNotEmpty()) {
                Text("CURRENT PHONE / SETUP WARNINGS", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = HudColors.AmberWarning)
                attention.forEach { warning -> Text("• $warning", fontSize = 12.sp, color = HudColors.AmberWarning) }
            } else {
                Text(
                    "No missing permission was detectable in this snapshot. Target-app, provider, and real-world effects are still verified at execution.",
                    fontSize = 11.sp,
                    color = HudColors.MutedSlate
                )
            }
            Text("EXAMPLES", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = HudColors.ArcCyan)
            ability.examples.forEach { example ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(example, modifier = Modifier.weight(1f), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = HudColors.IceWhite)
                    if (ability.voice) {
                        TextButton(onClick = { onUseCommand(example) }) { Text("USE", color = HudColors.ArcCyan) }
                    }
                }
            }
            if (ability.sensitive) {
                Text("Sensitive: review the recipient, content, and consequence. Explicit approval is required where marked; no delivery or real-world outcome is fabricated.", fontSize = 11.sp, color = HudColors.ErrorRed)
            }
        }
    }
}

private fun abilityColor(status: String): Color = when (status) {
    "ready" -> HudColors.SuccessNeon
    "limited" -> HudColors.TitaniumGold
    "api" -> HudColors.ArcCyan
    else -> HudColors.ErrorRed
}
