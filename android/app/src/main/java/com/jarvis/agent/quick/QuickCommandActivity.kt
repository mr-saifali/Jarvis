package com.jarvis.agent.quick

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.jarvis.agent.ExecutionStore
import com.jarvis.agent.MainActivity
import com.jarvis.agent.MarcusButton
import com.jarvis.agent.MarcusColors
import com.jarvis.agent.MarcusFieldColors
import com.jarvis.agent.MarcusMonogram
import com.jarvis.agent.MarcusTheme
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.friendlyStatusLabel
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandState
import com.jarvis.agent.service.MarcusCommandProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Assistant-gesture quick panel (v3 clean style). Behaviour is unchanged:
 * it only ever submits after the user taps Send, and sensitive actions still
 * land in Marcus chat for review.
 */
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
                        text = it.take(4000)
                    }
                }
            }
            MarcusTheme(mode = themeMode) {
                val palette = MarcusColors.current
                Surface(color = palette.background) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            MarcusMonogram(size = 36)
                            Column(
                                modifier = Modifier.weight(1f).padding(start = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Text(
                                    "Marcus",
                                    color = palette.text,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Quick command · sensitive actions need approval",
                                    color = palette.secondaryText,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp
                                )
                            }
                            IconButton(onClick = { finish() }) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Close",
                                    tint = palette.text
                                )
                            }
                        }
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it.take(4000) },
                            enabled = !busy,
                            label = { Text("Message Marcus") },
                            placeholder = { Text("What should Marcus do on this phone?") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                            colors = MarcusFieldColors()
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                enabled = !busy,
                                onClick = {
                                    try {
                                        dictate.launch(
                                            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Marcus")
                                        )
                                    } catch (_: ActivityNotFoundException) {
                                        result = "Voice input unavailable. Type your command instead."
                                        resultFailed = true
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Mic,
                                    contentDescription = "Dictate",
                                    tint = palette.text
                                )
                            }
                            if (busy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                    color = palette.text
                                )
                            } else {
                                MarcusButton(
                                    text = "Send",
                                    onClick = {
                                        val prompt = text.trim()
                                        val id = ExecutionStore.begin(prompt, AutonomyMode.AUTO, "Quick Command")
                                        busy = true
                                        resultFailed = false
                                        needsReview = false
                                        result = "Marcus is working…"
                                        lifecycleScope.launch {
                                            try {
                                                val outcome = MarcusCommandProcessor(applicationContext).process(prompt)
                                                ExecutionStore.complete(id, outcome)
                                                needsReview = outcome.state == CommandState.APPROVAL
                                                result = "${friendlyStatusLabel(outcome.state)}\n${outcome.message}" +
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
                                                result = "Not confirmed\nCheck command history before retrying."
                                                resultFailed = true
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    primary = true,
                                    enabled = !busy && text.isNotBlank()
                                )
                            }
                        }
                        if (needsReview) {
                            MarcusButton(
                                text = "Review in Marcus",
                                onClick = {
                                    startActivity(
                                        Intent(this@QuickCommandActivity, MainActivity::class.java)
                                            .putExtra(MainActivity.OPEN_CONSOLE, true)
                                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                    )
                                    finish()
                                },
                                modifier = Modifier.fillMaxWidth(),
                                primary = true
                            )
                        }
                        if (result.isNotEmpty()) {
                            Surface(
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                                color = palette.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    result,
                                    modifier = Modifier.padding(14.dp),
                                    color = when {
                                        resultFailed -> palette.error
                                        needsReview -> palette.warning
                                        else -> palette.text
                                    },
                                    fontSize = 14.sp,
                                    lineHeight = 21.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
