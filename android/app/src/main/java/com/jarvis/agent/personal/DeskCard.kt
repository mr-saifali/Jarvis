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

private val VoidBlack = Color(0xFF030508)
private val GlassSurface = Color(0xB00B111A)
private val GlassBorder = Color(0x2900E5FF)
private val ArcCyan = Color(0xFF00E5FF)
private val TitaniumGold = Color(0xFFF5C451)
private val IceWhite = Color(0xFFF2F8FF)
private val MutedSlate = Color(0xFF6C8198)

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
            .background(GlassSurface)
            .border(1.dp, GlassBorder, RoundedCornerShape(18.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "LOCAL VAULT // PRIVATE",
                fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp,
                color = TitaniumGold,
                modifier = Modifier.background(TitaniumGold.copy(alpha = 0.1f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Text("Personal Desk", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = IceWhite)
        Text("Private memory & focus planner · runs on this phone", fontSize = 13.sp, color = MutedSlate)

        Button(
            enabled = !busy,
            onClick = { open = !open; input = ""; output = "" },
            modifier = Modifier.shadow(8.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)),
            colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidBlack),
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
        ) {
            Text(if (open) "HIDE DESK" else "LAUNCH DESK →", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 0.5.sp)
        }

        if (open) {
            Text(
                "Save: yaad rakho: bike B2\nRecall: find bike\nPriority task: task! 15: pay bill\nNormal task: task 10: revise notes\nPlan: mere paas 25 min hain\nManage: list · done #2 · forget #1",
                fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MutedSlate,
                modifier = Modifier.background(VoidBlack.copy(alpha = 0.5f), RoundedCornerShape(8.dp)).padding(10.dp)
            )
            OutlinedTextField(
                value = input, onValueChange = { input = it.take(550) }, singleLine = true, enabled = !busy,
                label = { Text("Private command", color = MutedSlate, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ArcCyan, unfocusedBorderColor = GlassBorder,
                    focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = ArcCyan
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
                colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidBlack),
                shape = RoundedCornerShape(24.dp)
            ) { Text(if (busy) "RUNNING…" else "RUN LOCALLY", fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
            if (output.isNotEmpty()) Text(output, fontSize = 12.sp, color = IceWhite, fontFamily = FontFamily.Monospace)
        }
    }
}
