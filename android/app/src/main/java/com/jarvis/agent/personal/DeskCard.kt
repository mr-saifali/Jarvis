package com.jarvis.agent.personal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Carbon = Color(0xFF09090B)
private val Graphite = Color(0xFF101115)
private val Hairline = Color(0x33C9A86A)
private val Champagne = Color(0xFFC9A86A)
private val SoftBrass = Color(0xFFE5D3B3)
private val Ivory = Color(0xFFF3EFE6)
private val Ash = Color(0xFF948F86)

@Composable
internal fun DeskCard() {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { DeskStore(context) }
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(Graphite)
            .border(1.dp, Hairline, RoundedCornerShape(18.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "LOCAL VAULT // PRIVATE",
                fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp,
                color = SoftBrass,
                modifier = Modifier.background(SoftBrass.copy(alpha = 0.1f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Text("Personal Desk", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Ivory)
        Text("Private memory & focus planner · runs on this phone", fontSize = 13.sp, color = Ash)

        Button(
            enabled = !busy,
            onClick = { open = !open; input = ""; output = "" },
            modifier = Modifier.shadow(8.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)),
            colors = ButtonDefaults.buttonColors(containerColor = Champagne, contentColor = Carbon),
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
        ) {
            Text(if (open) "HIDE DESK" else "LAUNCH DESK →", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 0.5.sp)
        }

        if (open) {
            Text(
                "Save: yaad rakho: bike B2\nRecall: find bike\nPriority task: task! 15: pay bill\nNormal task: task 10: revise notes\nPlan: mere paas 25 min hain\nManage: list · done #2 · forget #1",
                fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Ash,
                modifier = Modifier.background(Carbon.copy(alpha = 0.5f), RoundedCornerShape(8.dp)).padding(10.dp)
            )
            OutlinedTextField(
                value = input, onValueChange = { input = it.take(550) }, singleLine = true, enabled = !busy,
                label = { Text("Private command", color = Ash, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Champagne, unfocusedBorderColor = Hairline,
                    focusedTextColor = Ivory, unfocusedTextColor = Ivory, cursorColor = Champagne
                ),
                shape = RoundedCornerShape(12.dp)
            )
            Button(
                enabled = input.isNotBlank() && !busy,
                onClick = {
                    val command = input; busy = true
                    scope.launch {
                        try { output = withContext(Dispatchers.IO) { store.run(command) }; input = "" }
                        catch (_: Exception) { output = "Cannot open or save this desk." }
                        finally { busy = false }
                    }
                },
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)),
                colors = ButtonDefaults.buttonColors(containerColor = Champagne, contentColor = Carbon),
                shape = RoundedCornerShape(24.dp)
            ) { Text(if (busy) "RUNNING…" else "RUN LOCALLY", fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
            if (output.isNotEmpty()) Text(output, fontSize = 12.sp, color = Ivory, fontFamily = FontFamily.Monospace)
        }
    }
}
