package com.jarvis.agent.quick

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.jarvis.agent.HudColors
import com.jarvis.agent.service.JarvisCommandProcessor
import kotlinx.coroutines.launch

class QuickCommandActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) { finish(); return }
        setContent {
            var text by rememberSaveable { mutableStateOf("") }
            var result by rememberSaveable { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reply ->
                if (reply.resultCode == Activity.RESULT_OK) {
                    reply.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { text = it.take(1000) }
                }
            }
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = HudColors.ArcCyan,
                    background = HudColors.VoidBlack,
                    surface = HudColors.GlassSurface,
                    onPrimary = HudColors.VoidBlack,
                    onBackground = HudColors.IceWhite,
                    onSurface = HudColors.IceWhite
                )
            ) {
                Surface(color = HudColors.VoidBlack) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("J.A.R.V.I.S. // QUICK COMMAND", style = MaterialTheme.typography.titleLarge, color = HudColors.ArcCyan)
                        Text(
                            "LOCAL FIRST  •  SENSITIVE ACTIONS NEED APPROVAL",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            color = HudColors.MutedSlate
                        )
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it.take(1000) },
                            enabled = !busy,
                            label = { Text("Command for this phone") },
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = HudColors.ArcCyan,
                                unfocusedBorderColor = HudColors.GlassBorder,
                                cursorColor = HudColors.ArcCyan
                            )
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled = !busy, onClick = {
                                try {
                                    dictate.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to JARVIS"))
                                } catch (_: ActivityNotFoundException) {
                                    result = "Voice input unavailable. Type your command instead."
                                }
                            }) { Text("Dictate", color = HudColors.ArcCyan) }
                            Button(enabled = !busy && text.isNotBlank(), onClick = {
                                val prompt = text.trim()
                                busy = true
                                result = "JARVIS is processing…"
                                lifecycleScope.launch {
                                    try {
                                        val outcome = JarvisCommandProcessor(applicationContext).process(prompt)
                                        result = "${outcome.statusLabel}\n${outcome.message}"
                                        text = ""
                                    } catch (_: Exception) {
                                        result = "NOT CONFIRMED\nCheck command history before retrying."
                                    } finally {
                                        busy = false
                                    }
                                }
                            }) { Text(if (busy) "Working…" else "Send") }
                            TextButton(onClick = { finish() }) { Text("Close", color = HudColors.MutedSlate) }
                        }
                        if (result.isNotEmpty()) {
                            Text(
                                result,
                                color = if (result.startsWith("NOT CONFIRMED")) HudColors.ErrorRed else HudColors.IceWhite,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }
    }
}
