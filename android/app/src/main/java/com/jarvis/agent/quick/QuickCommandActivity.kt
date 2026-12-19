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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.jarvis.agent.ExecutionStore
import com.jarvis.agent.MainActivity
import com.jarvis.agent.MarcusColors
import com.jarvis.agent.MarcusFieldColors
import com.jarvis.agent.MarcusFonts
import com.jarvis.agent.MarcusTheme
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandState
import com.jarvis.agent.service.MarcusCommandProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class QuickCommandActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) {
            finish()
            return
        }
        setContent {
            val config = remember { MarcusConfig(applicationContext) }
            val themeMode by config.themeModeFlow.collectAsState()
            var text by rememberSaveable { mutableStateOf("") }
            var result by rememberSaveable { mutableStateOf("") }
            var resultFailed by rememberSaveable { mutableStateOf(false) }
            var needsReview by remember { mutableStateOf(false) }
            var busy by remember { mutableStateOf(false) }
            val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reply ->
                if (reply.resultCode == Activity.RESULT_OK) {
                    reply.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
                        text = it.take(1000)
                    }
                }
            }
            MarcusTheme(mode = themeMode) {
                Surface(color = MarcusColors.current.background) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "MARCUS // QUICK COMMAND",
                            style = MaterialTheme.typography.titleLarge,
                            color = MarcusColors.current.accent
                        )
                        Text(
                            "LOCAL FIRST  •  SENSITIVE ACTIONS NEED APPROVAL",
                            fontFamily = MarcusFonts.Mono,
                            fontSize = 9.sp,
                            color = MarcusColors.current.secondaryText
                        )
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it.take(1000) },
                            enabled = !busy,
                            label = { Text("Command for this phone") },
                            modifier = Modifier.fillMaxWidth(),
                            colors = MarcusFieldColors()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled = !busy, onClick = {
                                try {
                                    dictate.launch(
                                        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to MARCUS")
                                    )
                                } catch (_: ActivityNotFoundException) {
                                    result = "Voice input unavailable. Type your command instead."
                                    resultFailed = true
                                }
                            }) {
                                Text("Dictate", color = MarcusColors.current.accent)
                            }
                            Button(enabled = !busy && text.isNotBlank(), onClick = {
                                val prompt = text.trim()
                                val id = ExecutionStore.begin(prompt, AutonomyMode.AUTO, "Quick Command")
                                busy = true
                                resultFailed = false
                                needsReview = false
                                result = "MARCUS is processing…"
                                lifecycleScope.launch {
                                    try {
                                        val outcome = MarcusCommandProcessor(applicationContext).process(prompt)
                                        ExecutionStore.complete(id, outcome)
                                        needsReview = outcome.state == CommandState.APPROVAL
                                        result = "${outcome.statusLabel}\n${outcome.message}" +
                                            if (needsReview) "\n\nOpen Marcus to review the exact action details before approval." else ""
                                        resultFailed = outcome.state in setOf(
                                            CommandState.LOCAL_FAILED,
                                            CommandState.FAILED,
                                            CommandState.SANDBOX_FAILED,
                                            CommandState.ERROR
                                        )
                                        text = ""
                                    } catch (e: CancellationException) {
                                        ExecutionStore.event(id, "Request cancelled", "No result is assumed.")
                                        throw e
                                    } catch (_: Exception) {
                                        ExecutionStore.event(id, "Request not confirmed", "Check command history before retrying.")
                                        result = "NOT CONFIRMED\nCheck command history before retrying."
                                        resultFailed = true
                                    } finally {
                                        busy = false
                                    }
                                }
                            }) {
                                Text(if (busy) "Working…" else "Send")
                            }
                            TextButton(onClick = { finish() }) {
                                Text("Close", color = MarcusColors.current.secondaryText)
                            }
                        }
                        if (needsReview) {
                            Button(
                                onClick = {
                                    startActivity(
                                        Intent(this@QuickCommandActivity, MainActivity::class.java)
                                            .putExtra(MainActivity.OPEN_CONSOLE, true)
                                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                    )
                                    finish()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Review in Marcus")
                            }
                        }
                        if (result.isNotEmpty()) {
                            Text(
                                result,
                                color = when {
                                    resultFailed -> MarcusColors.current.error
                                    needsReview -> MarcusColors.current.warning
                                    else -> MarcusColors.current.text
                                },
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }
    }
}
