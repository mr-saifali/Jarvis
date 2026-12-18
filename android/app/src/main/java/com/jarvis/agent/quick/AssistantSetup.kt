package com.jarvis.agent.quick

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val VoidBlack = Color(0xFF030508)
private val GlassSurface = Color(0xB00B111A)
private val GlassBorder = Color(0x2900E5FF)
private val ArcCyan = Color(0xFF00E5FF)
private val IceWhite = Color(0xFFF2F8FF)
private val MutedSlate = Color(0xFF6C8198)

@Composable
internal fun AssistantSetup() {
    val context = LocalContext.current
    val fallback = "Open Android Settings → Default apps → Digital assistant app."
    fun selected(): Boolean = Build.VERSION.SDK_INT >= 29 &&
        context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
    var held by remember { mutableStateOf(selected()) }
    var hint by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        held = selected()
        hint = if (held) "Jarvis is your default assistant." else fallback
    }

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
        Text(
            "SYSTEM OVERRIDE",
            fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp,
            color = ArcCyan,
            modifier = Modifier.background(ArcCyan.copy(alpha = 0.1f), RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
        Text("Assistant shortcut", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = IceWhite)
        Text(
            "Use your phone's assistant gesture to bring up Jarvis over the app you're using. No floating-window or accessibility permission needed.",
            fontSize = 13.sp, color = MutedSlate
        )
        Button(
            onClick = {
                try {
                    val manager = if (Build.VERSION.SDK_INT >= 29) context.getSystemService(RoleManager::class.java) else null
                    val intent = if (Build.VERSION.SDK_INT >= 29 && manager != null && manager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !manager.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                        manager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
                    } else Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                    picker.launch(intent)
                } catch (_: ActivityNotFoundException) { hint = fallback }
                catch (_: SecurityException) { hint = fallback }
            },
            modifier = Modifier.shadow(8.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)),
            colors = ButtonDefaults.buttonColors(containerColor = if (held) ArcCyan else Color(0x2200E5FF), contentColor = if (held) VoidBlack else ArcCyan),
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
        ) {
            Text(
                if (held) "MANAGE DEFAULT ASSISTANT" else "CHOOSE JARVIS AS ASSISTANT",
                fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = 0.5.sp
            )
        }
        if (hint.isNotEmpty()) Text(hint, fontSize = 12.sp, color = MutedSlate, fontFamily = FontFamily.Monospace)
    }
}
