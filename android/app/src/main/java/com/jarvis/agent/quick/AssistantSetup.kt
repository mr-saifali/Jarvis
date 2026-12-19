package com.jarvis.agent.quick

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.HudGlassCard
import com.jarvis.agent.MarcusColors
import com.jarvis.agent.MarcusFonts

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

    HudGlassCard {
        Text(
            "Assistant access",
            fontFamily = MarcusFonts.Mono,
            fontSize = 10.sp,
            letterSpacing = 1.2.sp,
            color = MarcusColors.current.accent
        )
        Text(
            "Assistant shortcut",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MarcusColors.current.text
        )
        Text(
            "Use your phone's assistant gesture to bring up Marcus over the app you're using. No floating-window or accessibility permission needed.",
            fontSize = 13.sp,
            color = MarcusColors.current.secondaryText,
            lineHeight = 19.sp
        )
        Button(
            onClick = {
                try {
                    val manager = if (Build.VERSION.SDK_INT >= 29) {
                        context.getSystemService(RoleManager::class.java)
                    } else {
                        null
                    }
                    val intent = if (Build.VERSION.SDK_INT >= 29 && manager != null &&
                        manager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) &&
                        !manager.isRoleHeld(RoleManager.ROLE_ASSISTANT)
                    ) {
                        manager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
                    } else {
                        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                    }
                    picker.launch(intent)
                } catch (_: ActivityNotFoundException) {
                    hint = fallback
                } catch (_: SecurityException) {
                    hint = fallback
                }
            },
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (held) {
                    MarcusColors.current.accent
                } else {
                    MarcusColors.current.accent.copy(alpha = 0.13f)
                },
                contentColor = if (held) MarcusColors.current.onAccent else MarcusColors.current.accent
            ),
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
        ) {
            Text(
                if (held) "Manage default assistant" else "Choose Marcus as assistant",
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp
            )
        }
        if (hint.isNotEmpty()) {
            Text(
                hint,
                fontSize = 12.sp,
                color = MarcusColors.current.secondaryText,
                fontFamily = MarcusFonts.Mono,
                lineHeight = 18.sp
            )
        }
    }
}
