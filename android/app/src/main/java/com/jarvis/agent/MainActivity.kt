package com.jarvis.agent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.service.MarcusVoiceEngine
import com.jarvis.agent.worker.MarcusHeartbeatWorker

class MainActivity : ComponentActivity() {
    companion object { const val OPEN_CONSOLE = "com.jarvis.agent.OPEN_CONSOLE" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val config = MarcusConfig(applicationContext)
        MarcusVoiceEngine.init(applicationContext)
        MarcusHeartbeatWorker.schedule(applicationContext)
        setContent {
            MarcusTheme {
                MarcusApp(
                    config = config,
                    openConsole = intent?.getBooleanExtra(OPEN_CONSOLE, false) == true
                )
            }
        }
    }
}

@Composable
private fun MarcusTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = androidx.compose.material3.darkColorScheme(
            primary = HudColors.Champagne,
            onPrimary = HudColors.Carbon,
            secondary = HudColors.SoftBrass,
            onSecondary = HudColors.Carbon,
            background = HudColors.Carbon,
            onBackground = HudColors.Ivory,
            surface = HudColors.Graphite,
            onSurface = HudColors.Ivory,
            surfaceVariant = HudColors.Recessed,
            onSurfaceVariant = HudColors.Ash,
            outline = HudColors.Hairline,
            error = HudColors.Oxide,
            onError = HudColors.Ivory
        ),
        typography = MarcusTypography,
        content = content
    )
}
