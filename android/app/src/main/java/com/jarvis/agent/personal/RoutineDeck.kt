package com.jarvis.agent.personal
import com.jarvis.agent.MarcusFonts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.service.DeviceActionExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val Carbon = Color(0xFF09090B)
private val Graphite = Color(0xFF101115)
private val Champagne = Color(0xFFC9A86A)
private val SoftBrass = Color(0xFFE5D3B3)
private val Ivory = Color(0xFFF3EFE6)
private val Ash = Color(0xFF948F86)
private val Sage = Color(0xFF5B9A7E)
private val Oxide = Color(0xFFB85448)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutineDeck() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var selected by rememberSaveable { mutableStateOf(0) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val mission = phoneMissions[selected]
    val statuses = remember(mission) { mutableStateListOf<String>().apply { repeat(mission.steps.size) { add("Not run") } } }
    var message by remember(mission) { mutableStateOf("") }
    var messageSucceeded by remember(mission) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()

            .clip(RoundedCornerShape(18.dp))
            .background(Graphite)
            .border(1.dp, SoftBrass.copy(alpha = 0.2f), RoundedCornerShape(18.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "ROUTINES // ON-DEVICE",
            fontFamily = MarcusFonts.Mono, fontSize = 10.sp, letterSpacing = 1.5.sp,
            color = SoftBrass,
            modifier = Modifier.background(SoftBrass.copy(alpha = 0.1f), RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
        Text("One tap, one routine", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Ivory)
        Text("Preview the steps first. No pairing or AI key needed.", fontSize = 13.sp, color = Ash)

        Button(
            onClick = { expanded = !expanded }, enabled = !busy,
            modifier = Modifier.clip(RoundedCornerShape(16.dp)),
            colors = ButtonDefaults.buttonColors(containerColor = SoftBrass, contentColor = Carbon),
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
        ) {
            Text(if (expanded) "HIDE ROUTINES" else "CHOOSE A ROUTINE →", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 0.5.sp)
        }

        if (expanded) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                phoneMissions.forEachIndexed { i, preset ->
                    FilterChip(
                        selected = i == selected, onClick = { selected = i }, enabled = !busy,
                        label = { Text(preset.title, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Champagne.copy(alpha = 0.2f),
                            selectedLabelColor = Champagne
                        )
                    )
                }
            }
            Text(mission.hint, fontSize = 12.sp, color = Ash, fontFamily = MarcusFonts.Mono)
            mission.steps.forEachIndexed { i, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(8.dp).clip(RoundedCornerShape(2.dp))
                            .background(if (statuses[i] == "Accepted") Sage else if (statuses[i] == "Failed") Oxide else SoftBrass)
                    )
                    Text("${i + 1}. ${step.title}  ·  ${statuses[i]}", fontSize = 13.sp, color = Ivory)
                }
            }
            Text("Android settings may remain changed. Review each effect and restore settings yourself when needed.", style = MaterialTheme.typography.bodySmall, color = Ash)
            Button(
                enabled = !busy,
                onClick = {
                    busy = true; message = ""; statuses.indices.forEach { statuses[it] = "Not run" }
                    scope.launch {
                        try {
                            val executor = DeviceActionExecutor(context)
                            val ok = runMission(mission, { i, state -> statuses[i] = state }) { step ->
                                val action = JSONObject().put("type", step.type).put(step.key, step.value).put("label", step.title).put("requiresUnlock", step.unlock)
                                val (_, results) = executor.executeActions(JSONArray().put(action), silent = true)
                                results.optJSONObject(0)?.optString("status") == "done"
                            }
                            messageSucceeded = ok
                            message = if (ok) "All steps were accepted by Android. Other-app effects still need visual confirmation." else "Stopped at a failed or blocked step; later steps were skipped."
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            messageSucceeded = false
                            message = "Routine could not be confirmed: ${e.message ?: "unexpected error"}. Check each step before retrying."
                        } finally { busy = false }
                    }
                },
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)),
                colors = ButtonDefaults.buttonColors(containerColor = Champagne, contentColor = Carbon),
                shape = RoundedCornerShape(16.dp)
            ) { Text(if (busy) "RUNNING…" else "RUN ${mission.title}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
            if (message.isNotBlank()) Text(message, fontSize = 12.sp, color = if (messageSucceeded) Sage else Oxide, fontFamily = MarcusFonts.Mono)
        }
    }
}
