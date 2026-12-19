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

private val Carbon = Color(0xFF09090B)
private val Graphite = Color(0xFF101115)
private val Hairline = Color(0x33C9A86A)
private val Champagne = Color(0xFFC9A86A)
private val Ivory = Color(0xFFF3EFE6)
private val Ash = Color(0xFF948F86)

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
        hint = if (held) "Marcus is your default assistant." else fallback
    }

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
        Text(
            "SYSTEM OVERRIDE",
            fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp,
            color = Champagne,
            modifier = Modifier.background(Champagne.copy(alpha = 0.1f), RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
        Text("Assistant shortcut", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Ivory)
        Text(
            "Use your phone's assistant gesture to bring up Marcus over the app you're using. No floating-window or accessibility permission needed.",
            fontSize = 13.sp, color = Ash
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
            colors = ButtonDefaults.buttonColors(containerColor = if (held) Champagne else Color(0x22C9A86A), contentColor = if (held) Carbon else Champagne),
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
        ) {
            Text(
                if (held) "MANAGE DEFAULT ASSISTANT" else "CHOOSE MARCUS AS ASSISTANT",
                fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = 0.5.sp
            )
        }
        if (hint.isNotEmpty()) Text(hint, fontSize = 12.sp, color = Ash, fontFamily = FontFamily.Monospace)
    }
}
