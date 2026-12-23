package com.jarvis.agent

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusThemeMode
import com.jarvis.agent.service.MarcusVoiceEngine
import com.jarvis.agent.worker.MarcusHeartbeatWorker

class MainActivity : ComponentActivity() {
    companion object {
        const val OPEN_CONSOLE = "com.jarvis.agent.OPEN_CONSOLE"

        /**
         * Sirf tab true jab Marcus ka UI visible ho. Photo capture background se
         * tabhi start ho sakta hai jab "Display over other apps" granted ho ya
         * yeh flag true ho (Android while-in-use camera rules).
         */
        @Volatile
        var isUiVisible: Boolean = false
    }

    override fun onResume() {
        super.onResume()
        isUiVisible = true
    }

    override fun onPause() {
        isUiVisible = false
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val config = MarcusConfig(applicationContext)
        ExecutionStore.init(applicationContext)
        MarcusVoiceEngine.init(applicationContext)
        MarcusHeartbeatWorker.schedule(applicationContext)
        setContent {
            val themeMode by config.themeModeFlow.collectAsState()
            val dark = when (themeMode) {
                MarcusThemeMode.SYSTEM -> isSystemInDarkTheme()
                MarcusThemeMode.LIGHT -> false
                MarcusThemeMode.DARK -> true
            }
            LaunchedEffect(dark) {
                val barStyle = if (dark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }
            MarcusTheme(mode = themeMode) {
                MarcusApp(
                    config = config,
                    openConsole = intent?.getBooleanExtra(OPEN_CONSOLE, false) == true,
                    themeMode = themeMode,
                    onThemeModeChange = { config.themeMode = it }
                )
            }
        }
    }
}
