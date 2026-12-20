package com.jarvis.agent

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

import androidx.core.view.doOnLayout
import com.jarvis.agent.service.DynamicIslandDiagnosticsStore
import com.jarvis.agent.service.DynamicIslandMode
import com.jarvis.agent.service.DynamicIslandPosition
import com.jarvis.agent.service.DynamicIslandPositionManager
import com.jarvis.agent.service.DynamicIslandSettings
import com.jarvis.agent.service.DynamicIslandStrategy
import com.jarvis.agent.service.FloatingChatHeadService
import com.jarvis.agent.service.LiveUpdatePurpose
import com.jarvis.agent.service.evaluateLiveUpdate
import kotlin.math.roundToInt

class DynamicIslandDiagnosticActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF55DFF5),
                    surface = Color(0xFF090D12),
                    onSurface = Color(0xFFEDF7FA)
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    DynamicIslandDiagnosticScreen(onClose = ::finish)
                }
            }
        }
    }
}

@Composable
internal fun DynamicIslandDiagnosticScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val manager = remember { DynamicIslandPositionManager(context) }
    val snapshot by DynamicIslandDiagnosticsStore.snapshot.collectAsState()
    val overlayRunning by FloatingChatHeadService.running.collectAsState()
    var mode by remember { mutableStateOf(DynamicIslandSettings.mode(context)) }
    var offset by remember { mutableIntStateOf(DynamicIslandSettings.calibrationOffsetDp(context)) }
    var localPosition by remember { mutableStateOf<DynamicIslandPosition?>(null) }
    var localError by remember { mutableStateOf("") }

    LaunchedEffect(view, mode, offset) {
        view.doOnLayout {
            val density = view.resources.displayMetrics.density
            localError = ""
            localPosition = try {
                manager.capture(
                    windowInsets = ViewCompat.getRootWindowInsets(view)?.let { WindowInsetsCompat.toWindowInsetsCompat(it) },
                    desiredWidth = (120 * density).roundToInt(),
                    desiredHeight = (40 * density).roundToInt(),
                    mode = mode,
                    calibrationOffsetDp = offset,
                    expanded = false
                )
            } catch (e: Exception) {
                localError = "Diagnostic capture failed: ${e.javaClass.simpleName}: ${e.message}"
                null
            }
        }
    }

    val target = snapshot.position ?: localPosition
    val metrics = context.resources.displayMetrics
    val liveUpdate = snapshot.liveUpdate ?: evaluateLiveUpdate(
        sdkInt = Build.VERSION.SDK_INT,
        purpose = LiveUpdatePurpose.ACTIVE_VOICE,
        userInitiated = true,
        active = false,
        finite = true
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Dynamic Island diagnostics", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "Requested and measured coordinates are diagnostic samples, not proof that an OEM allows status-bar overlap.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        SectionCard("Device and platform") {
            InfoRow("Device", "${Build.MANUFACTURER} ${Build.MODEL}")
            InfoRow("Android", "${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
            InfoRow("App target SDK", context.applicationInfo.targetSdkVersion.toString())
            InfoRow(
                "Display",
                "${metrics.widthPixels} × ${metrics.heightPixels} px · ${metrics.density} density · ${metrics.densityDpi} dpi"
            )
            InfoRow("Overlay permission", Settings.canDrawOverlays(context).toString())
            InfoRow("Notifications enabled", NotificationManagerCompat.from(context).areNotificationsEnabled().toString())
            InfoRow("Companion service", if (overlayRunning) "RUNNING" else "STOPPED")
        }

        SectionCard("Selected rendering strategy") {
            if (target == null) {
                Text("No geometry sample is available yet.")
            } else {
                InfoRow("Strategy", target.strategy.name)
                InfoRow("Reason", target.reason)
                InfoRow("Mode", target.mode.name)
                InfoRow("Position relation", target.positionRelation)
                InfoRow("Potential status-bar bounds overlap", target.overlapsStatusBarBounds.toString())
                InfoRow("Reported cutout intersection", target.intersectsCutout.toString())
                InfoRow("Top safe area", "${target.topSafeArea} px")
                InfoRow("Status-bar inset", "${target.statusBarInsetTop} px")
                InfoRow("Safe L/T/R/B", "${target.safeLeft}/${target.topSafeArea}/${target.safeRight}/${target.safeBottom} px")
                InfoRow("Cutout centre", "${target.cutoutCenterX ?: "not exposed"}, ${target.cutoutCenterY ?: "not exposed"}")
                InfoRow(
                    "Cutout bounds",
                    target.cutoutBounds.joinToString(" · ") {
                        "[${it.left},${it.top} → ${it.right},${it.bottom}]"
                    }.ifBlank { "None exposed; inset is not treated as camera proof" }
                )
            }
        }

        SectionCard("Coordinates") {
            InfoRow(
                "Service requested L/T/W/H",
                listOf(snapshot.requestedLeft, snapshot.requestedTop, snapshot.requestedWidth, snapshot.requestedHeight)
                    .joinToString(" / ") { it?.toString() ?: "—" } + " px"
            )
            InfoRow(
                "Measured view L/T/W/H",
                listOf(snapshot.measuredLeft, snapshot.measuredTop, snapshot.measuredWidth, snapshot.measuredHeight)
                    .joinToString(" / ") { it?.toString() ?: "—" } + " px"
            )
            InfoRow("Measured window visible", snapshot.windowVisible.toString())
            if (target != null) {
                HorizontalDivider()
                InfoRow("Calculated target L/T/W/H", "${target.left} / ${target.top} / ${target.width} / ${target.height} px")
                InfoRow("Gravity X/Y offset", "${target.windowX} / ${target.windowY} px")
                InfoRow("Target centre X/Y", "${target.targetCenterX} / ${target.targetCenterY} px")
            }
            Text(
                "TOP|CENTER_HORIZONTAL uses windowX as an offset from display centre. Measured coordinates come from getLocationOnScreen after WindowManager updates.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard("Calibration") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DynamicIslandMode.entries.forEach { candidate ->
                    FilterChip(
                        selected = mode == candidate,
                        onClick = { mode = candidate },
                        label = { Text(candidate.name) }
                    )
                }
            }
            Text("Visual offset: $offset dp", fontWeight = FontWeight.Medium)
            Slider(
                value = offset.toFloat(),
                onValueChange = { offset = it.roundToInt().coerceIn(-32, 64) },
                valueRange = -32f..64f,
                steps = 95
            )
            Text(
                "AUTO uses actual top-centre cutout bounds when available, otherwise the safe fallback. BEST_EFFORT permits potential status-bar overlap for diagnosis. FALLBACK stays below the safe inset. Negative fallback offsets and cutout intersections are clamped by the manager.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = {
                    DynamicIslandSettings.save(context, mode, offset)
                    FloatingChatHeadService.recalculate(context)
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Apply & recalculate")
            }
            Text(
                "You can also drag vertically on the compact overlay to adjust the same bounded dp offset. Absolute X/Y coordinates are never persisted.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard("Live Updates and OEM limitations") {
            InfoRow("Platform supported", liveUpdate.platformSupported.toString())
            InfoRow("Policy eligible", liveUpdate.policyEligible.toString())
            InfoRow("Promoted posting implemented", liveUpdate.postingImplemented.toString())
            Text(liveUpdate.reason, fontSize = 12.sp)
            if (Build.VERSION.SDK_INT < 36) {
                Text(
                    "Strategy B is unavailable on this Android 15 device. No promoted Live Update is being posted.",
                    fontWeight = FontWeight.Medium
                )
            }
            Text(
                if (snapshot.error.isNotBlank() || localError.isNotBlank()) {
                    listOf(snapshot.error, localError).filter { it.isNotBlank() }.joinToString("\n")
                } else {
                    "No window error was reported. OEM clipping, z-order, touch occlusion, and rotation behaviour still require physical verification."
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error
            )
        }

        SectionCard("Physical device checks") {
            Text("A/B: Compare the requested/measured top-centre coordinates with the visible status bar and actual camera. Record whether the capsule is occluded, straddles the safe area, or sits below it.")
            Text("C: Rotate and change display size. Confirm that target coordinates are recomputed and no old absolute Y is restored.")
            Text("I/J: Touch outside the capsule, test cutout avoidance, then select FALLBACK and verify ordinary interaction remains usable.")
        }

        OutlinedButton(
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    )
                }.onFailure { localError = it.message ?: "Overlay settings unavailable" }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Open overlay permission") }
        OutlinedButton(
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    )
                }.onFailure { localError = it.message ?: "Notification settings unavailable" }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Open notification settings") }
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Close") }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable Column.() -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 13.sp)
    }
}
