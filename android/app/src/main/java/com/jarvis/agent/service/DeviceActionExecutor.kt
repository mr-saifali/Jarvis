package com.jarvis.agent.service

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.Settings
import android.telephony.SmsManager
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.agent.MainActivity
import com.jarvis.agent.capture.PhotoCapture
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfileStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

class DeviceActionExecutor(private val context: Context) {

    companion object {
        private const val ALERT_CHANNEL = "jarvis_alerts"
        private val APPROVAL_REQUIRED_TYPES = setOf(
            "send_message", "send_sms", "make_call", "reply_notification",
            "take_screenshot", "take_photo", "ui_tap", "ui_scroll", "lock_screen",
            "summarize_notifications", "save_to_vault", "delete_memory",
            "delete_file", "delete_vault_entry", "run_sandbox_command"
        )
    }

    suspend fun executeActions(actions: JSONArray, speakResult: Boolean = false, silent: Boolean = false): Pair<String, JSONArray> {
        val resultActions = JSONArray()
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        var blocked = 0
        var brainIncomplete = 0
        var executed = 0
        var lastLabel = ""
        var spokeExplicitly = false

        for (i in 0 until actions.length()) {
            val original = actions.optJSONObject(i)
            if (original == null) {
                blocked++
                resultActions.put(
                    JSONObject()
                        .put("type", "unknown")
                        .put("label", "Malformed action ${i + 1}")
                        .put("status", "failed")
                        .put("receiptSource", "android")
                        .put("detail", "The action was not a JSON object; nothing was executed.")
                )
                continue
            }
            val action = JSONObject(original.toString())
            val type = action.optString("type", "")
            val requiresUnlock = action.optBoolean("requiresUnlock", false)

            // Terminal Brain receipts in mixed payloads are history, not new Android work.
            // In particular, never retry a cloud step that the Brain already blocked.
            val priorStatus = action.optString("status", "")
            if (priorStatus in setOf("done", "completed", "blocked", "failed", "skipped", "cancelled")) {
                action.put("receiptSource", "brain")
                if (priorStatus !in setOf("done", "completed")) brainIncomplete++
                resultActions.put(action)
                continue
            }
            // Local parsers never emit these types. This second gate also stops a
            // malformed or prematurely queued payload from bypassing Brain approval.
            if (type in APPROVAL_REQUIRED_TYPES && !action.optBoolean("approved", false)) {
                blocked++
                action.put("status", "blocked")
                action.put("receiptSource", "android")
                action.put("detail", "Explicit approval required — action was not executed")
                resultActions.put(action)
                continue
            }
            if ((blocked > 0 || brainIncomplete > 0) && action.optBoolean("stopOnFailure")) {
                resultActions.put(
                    action.put("status", "skipped")
                        .put("receiptSource", "android")
                        .put("detail", "Earlier workflow step failed")
                )
                continue
            }
            if (keyguard.isKeyguardLocked && requiresUnlock) {
                blocked++
                action.put("status", "blocked")
                action.put("receiptSource", "android")
                action.put("detail", "Device locked — UI action paused")
                resultActions.put(action)
                continue
            }

            val ok = executeSingle(type, action)
            action.put("status", if (ok) "done" else "failed")
            action.put("receiptSource", "android")
            if (action.optString("detail", "").isBlank()) {
                action.put(
                    "detail",
                    if (ok) {
                        "Android accepted this action; real-world and external effects are not independently verified."
                    } else {
                        "Android rejected the action or could not confirm it; no success is assumed."
                    }
                )
            }
            if (ok) {
                executed++
                lastLabel = action.optString("label", type)
                if (type == "speak_tts") spokeExplicitly = true
            } else {
                blocked++
            }
            resultActions.put(action)
        }

        val config = MarcusConfig(context)
        val status = if (actions.length() == 0 || blocked > 0 || brainIncomplete > 0) "failed" else "completed"
        if (!silent && status == "completed" && (speakResult || config.voiceFeedback) && !spokeExplicitly && executed > 0 && lastLabel.isNotBlank()) {
            val operator = OperatorProfileStore(context).profile
            withContext(Dispatchers.Main) {
                MarcusVoiceEngine.speak(
                    context,
                    "Android accepted, ${operator.name}. $lastLabel. Check the affected app for the final effect.",
                    operator.language
                )
            }
        }

        return status to resultActions
    }

    private suspend fun executeSingle(type: String, action: JSONObject): Boolean {
        return try {
            when (type) {
                "open_settings" -> {
                    val screen = when (action.optString("panel")) {
                        "wifi" -> Settings.ACTION_WIFI_SETTINGS
                        "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                        "sound" -> Settings.ACTION_SOUND_SETTINGS
                        "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
                        else -> return false
                    }
                    context.startActivity(Intent(screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }
                "open_app" -> openApp(action.optString("app", ""))
                "send_message" -> {
                    val recipient = action.optString("recipient", "")
                    val msg = action.optString("message", "")
                    val acc = MarcusAccessibilityService.instance ?: return false
                    acc.sendWhatsAppMessage(recipient, msg)
                }
                "reply_notification" -> {
                    MarcusNotificationService.sendQuickReply(
                        action.optString("app", "WhatsApp"),
                        action.optString("sender", ""),
                        action.optString("message", "")
                    )
                }
                "set_dnd" -> setDnd(action.optBoolean("enabled", true))
                "set_battery_saver" -> {
                    MarcusLogStore.append("Battery saver toggle is restricted; open Battery settings instead")
                    false
                }
                "set_brightness" -> setBrightness(action.optInt("level", 50), action)
                "set_flashlight" -> setFlashlight(action.optBoolean("enabled", true))
                "set_volume" -> setVolume(
                    action.optInt("level", 60),
                    action.optString("mode", "level")
                )
                "media_control" -> dispatchMediaKey(action.optString("command", "play_pause"))
                "speak_tts" -> {
                    val text = action.optString("text", action.optString("message", ""))
                    withContext(Dispatchers.Main) {
                        MarcusVoiceEngine.speak(context, text)
                    }
                    true
                }
                "ring_phone" -> ringPhone(action.optString("message", "Marcus is locating your phone"))
                "take_screenshot" -> MarcusAccessibilityService.instance?.takeScreenshotAction() ?: false
                "take_photo" -> takePhoto(action)
                "set_alarm" -> setAlarm(
                    action.optString("time", "06:30"),
                    action.optString("alarmLabel", "Marcus Alarm")
                )
                "set_timer" -> setTimer(
                    action.optInt("seconds", 60),
                    action.optString("timerLabel", "Marcus Timer")
                )
                "open_url" -> openUrl(action.optString("url", ""))
                "navigate_maps" -> openUrl("google.navigation:q=${Uri.encode(action.optString("destination", ""))}")
                "play_youtube" -> openUrl("https://www.youtube.com/results?search_query=${Uri.encode(action.optString("query", ""))}")
                "copy_clipboard" -> copyClipboard(action.optString("text", ""))
                "ui_tap" -> MarcusAccessibilityService.instance?.clickNodeByText(action.optString("target", "")) ?: false
                "ui_scroll" -> MarcusAccessibilityService.instance?.scroll(action.optString("direction", "down") != "up") ?: false
                "open_quick_settings" -> MarcusAccessibilityService.instance?.openQuickSettings() ?: false
                "open_notifications" -> MarcusAccessibilityService.instance?.openNotificationsShade() ?: false
                "send_sms" -> sendSms(action.optString("recipient", ""), action.optString("message", ""))
                "make_call" -> makeCall(action.optString("recipient", ""))
                "run_sandbox_command" -> runSandboxAction(action)
                "reminder" -> com.jarvis.agent.worker.showReminder(context, action.optString("message", "Reminder"))
                "notify" -> showNotification(action.optString("title", "MARCUS"), action.optString("message", ""))
                "lock_screen" -> MarcusAccessibilityService.instance?.lockScreen() ?: false
                "navigate_home" -> MarcusAccessibilityService.instance?.goHome() ?: false
                "navigate_back" -> MarcusAccessibilityService.instance?.goBack() ?: false
                else -> {
                    MarcusLogStore.append("Unsupported action rejected: $type")
                    false
                }
            }
        } catch (e: Exception) {
            MarcusLogStore.append("Action $type failed: ${e.message}")
            false
        }
    }


    /**
     * Sandbox terminal tool: the Brain planned this exact command and the user
     * approved it in chat. Runs one ephemeral command on the Brain sandbox
     * and reports the real receipt. Success requires exit code 0 AND a
     * confirmed cleanup; anything else is reported as not confirmed.
     */
    private suspend fun runSandboxAction(action: JSONObject): Boolean {
        val command = action.optString("command", "").trim()
        if (command.isEmpty() || command.length > 20_000) {
            action.put("detail", "Sandbox command is missing or too long (max 20000 characters); nothing was run.")
            return false
        }
        fun packages(key: String): List<String> {
            val arr = action.optJSONArray(key) ?: return emptyList()
            return List(arr.length()) { i -> arr.optString(i).trim() }
                .filter { it.isNotEmpty() }
                .take(10)
        }
        val pipPackages = packages("pipPackages")
        val npmPackages = packages("npmPackages")
        val hasInstall = pipPackages.isNotEmpty() || npmPackages.isNotEmpty()
        val timeoutMs = action.optInt("timeoutMs", 20_000).coerceIn(1_000, if (hasInstall) 120_000 else 30_000)
        val receipt = try {
            MarcusApiClient(MarcusConfig(context)).runSandboxTerminal(command, timeoutMs, pipPackages, npmPackages)
        } catch (e: Exception) {
            MarcusLogStore.append("Sandbox tool run could not be confirmed: ${e.message}")
            action.put(
                "detail",
                "Sandbox run could not be confirmed (${e.message}). No success is assumed; " +
                    "check the provider dashboard before retrying."
            )
            return false
        }
        val exitCode = receipt.optInt("exitCode", Int.MIN_VALUE)
        val cleanup = receipt.optString("cleanup", "not reported").ifBlank { "not reported" }
        val cleanupConfirmed = cleanup == "destroyed" || cleanup == "already_absent"
        val ok = receipt.optBoolean("ok", false) && exitCode == 0 && cleanupConfirmed
        val detail = buildString {
            append("Sandbox exit code ")
            append(if (exitCode == Int.MIN_VALUE) "not reported" else exitCode.toString())
            append(" · cleanup: ").append(cleanup).append(".")
            val installed = buildList {
                receipt.optJSONArray("pipPackages")?.let { arr ->
                    for (i in 0 until arr.length()) add("pip " + arr.optString(i))
                }
                receipt.optJSONArray("npmPackages")?.let { arr ->
                    for (i in 0 until arr.length()) add("npm " + arr.optString(i))
                }
            }
            if (installed.isNotEmpty()) {
                append("\nInstalled for this run: ").append(installed.joinToString(", "))
                append(" (network was on for installs only; packages do not persist to the next run).")
            } else if (receipt.optString("network") == "install_enabled") {
                append("\nNetwork was enabled for package installs in this run.")
            }
            val stdout = receipt.optString("stdout", "").trim()
            if (stdout.isNotBlank()) append("\n").append(stdout.take(2_000))
            val stderr = receipt.optString("stderr", "").trim()
            if (stderr.isNotBlank()) append("\nError output: ").append(stderr.take(500))
            val error = receipt.optString("error", "").trim()
            if (error.isNotBlank() && !ok) append("\n").append(error)
            if (!ok && exitCode == 0) {
                append("\nThe sandbox returned an incomplete receipt (cleanup not confirmed). No success is assumed.")
            }
        }
        action.put("detail", detail)
        return ok
    }

    /**
     * Camera photo: ek time par sirf ek capture, aur executor PhotoCaptureActivity
     * ke final result ka wait karta hai — receipt tabhi "done" hoti hai jab file
     * save ho chuki ho. Background se sirf tab chalta hai jab "Display over other
     apps" granted ho; warna seedha honest failure.
     */
    private suspend fun takePhoto(action: JSONObject): Boolean {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            action.put(
                "detail",
                "Camera permission is not granted. Open Marcus Settings → Device access → Camera, allow it, then ask again. No photo was taken."
            )
            MarcusLogStore.append("take_photo blocked: camera permission missing")
            return false
        }
        if (!Settings.canDrawOverlays(context) && !MainActivity.isUiVisible) {
            action.put(
                "detail",
                "Marcus is in the background and \"Display over other apps\" is off, so Android would block its camera screen. No photo was taken. Grant overlay access in Settings → Device access, or open Marcus first."
            )
            MarcusLogStore.append("take_photo blocked: background capture without overlay access")
            return false
        }
        val camera = if (action.optString("camera", "front") == "back") "back" else "front"
        val capture = PhotoCapture.start(context, camera)
        if (capture == null) {
            action.put("detail", "Another photo capture is already running; this request was not started.")
            return false
        }
        val result = withTimeoutOrNull(15_000L) { capture.await() }
        if (result == null) {
            PhotoCapture.abandon(capture)
            action.put("detail", "The camera screen did not open within 15 seconds. No photo is confirmed.")
            MarcusLogStore.append("take_photo not confirmed: capture screen did not respond")
            return false
        }
        action.put("detail", result.detail)
        if (!result.ok) MarcusLogStore.append("take_photo failed: ${result.detail}")
        return result.ok
    }

    internal fun openApp(appName: String): Boolean {
        val pm = context.packageManager
        val knownPkg = when (appName.lowercase()) {
            "whatsapp" -> "com.whatsapp"
            "whatsapp business" -> "com.whatsapp.w4b"
            "spotify" -> "com.spotify.music"
            "youtube" -> "com.google.android.youtube"
            "maps", "google maps" -> "com.google.android.apps.maps"
            "gmail" -> "com.google.android.gm"
            "chrome" -> "com.android.chrome"
            "instagram" -> "com.instagram.android"
            "telegram" -> "org.telegram.messenger"
            "settings" -> "com.android.settings"
            "clock" -> "com.google.android.deskclock"
            "notion" -> "notion.id"
            else -> null
        }

        val launchIntent = (knownPkg?.let { pm.getLaunchIntentForPackage(it) })
            ?: run {
                val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val resolved = pm.queryIntentActivities(mainIntent, 0)
                val match = resolved.firstOrNull {
                    it.loadLabel(pm).toString().contains(appName, ignoreCase = true)
                }
                match?.activityInfo?.packageName?.let { pm.getLaunchIntentForPackage(it) }
            }

        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            MarcusLogStore.append("Open intent accepted for $appName; visible launch was not independently verified")
            return true
        }
        MarcusLogStore.append("App not found: $appName")
        return false
    }

    private fun setFlashlight(enabled: Boolean): Boolean {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = cm.cameraIdList.firstOrNull { id ->
            val chars = cm.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull() ?: return false

        cm.setTorchMode(cameraId, enabled)
        MarcusLogStore.append("Torch mode request accepted for ${if (enabled) "ON" else "OFF"}; light output was not independently verified")
        return true
    }

    private fun setVolume(percent: Int, mode: String): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (mode.lowercase()) {
            "mute" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                if (am.isVolumeFixed.not()) {
                    try { am.ringerMode = AudioManager.RINGER_MODE_SILENT } catch (_: Exception) {}
                }
                MarcusLogStore.append("Mute request accepted; the resulting audio state was not independently verified")
                return true
            }
            "vibrate" -> {
                try { am.ringerMode = AudioManager.RINGER_MODE_VIBRATE } catch (_: Exception) {}
                MarcusLogStore.append("Vibrate request accepted; the resulting ringer state was not independently verified")
                return true
            }
            "unmute", "normal" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                try { am.ringerMode = AudioManager.RINGER_MODE_NORMAL } catch (_: Exception) {}
                MarcusLogStore.append("Unmute request accepted; the resulting audio state was not independently verified")
                return true
            }
            else -> {
                val maxMusic = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val targetMusic = ((percent.coerceIn(0, 100) / 100.0) * maxMusic).toInt().coerceIn(0, maxMusic)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, targetMusic, 0)
                MarcusLogStore.append("Media volume write requested for $percent%; the resulting stream level was not independently verified")
                return true
            }
        }
    }

    private fun dispatchMediaKey(command: String): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val keyCode = when (command.lowercase()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        MarcusLogStore.append("Media key dispatched: $command; target-app playback state was not independently verified")
        return true
    }

    private suspend fun ringPhone(message: String): Boolean {
        showNotification("MARCUS Find Phone", message)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxAlarm = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        am.setStreamVolume(AudioManager.STREAM_ALARM, maxAlarm, 0)

        @Suppress("DEPRECATION")
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createOneShot(2500, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator?.vibrate(2500)
        }

        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtone = RingtoneManager.getRingtone(context, uri)
        ringtone?.play()
        MarcusLogStore.append("Ring request ran for 4 seconds; audible output was not independently verified")
        delay(4000)
        ringtone?.stop()
        return true
    }

    private fun setDnd(enabled: Boolean): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) return false
        nm.setInterruptionFilter(
            if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY
            else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        MarcusLogStore.append("DND change request accepted for $enabled; the resulting filter was not independently verified")
        return true
    }

    private fun setBrightness(percent: Int, action: JSONObject): Boolean {
        if (!Settings.System.canWrite(context)) return false
        val value = ((percent.coerceIn(5, 100) / 100.0) * 255).toInt().coerceIn(10, 255)
        val modeWritten = Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )
        val brightnessWritten = Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS,
            value
        )
        if (!modeWritten || !brightnessWritten) {
            action.put("detail", "Android did not confirm both brightness writes (mode=$modeWritten, value=$brightnessWritten). Inspect the current setting; a partial change is possible.")
            MarcusLogStore.append("Brightness write was not fully confirmed: mode=$modeWritten value=$brightnessWritten")
            return false
        }
        MarcusLogStore.append("Both brightness write calls returned success; the visible level was not independently verified")
        return true
    }

    private fun setAlarm(time: String, label: String): Boolean {
        val parts = time.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: 6
        val min = parts.getOrNull(1)?.toIntOrNull() ?: 30
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, min)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        MarcusLogStore.append("Alarm intent accepted for $time; the clock app's final state was not independently verified")
        return true
    }

    private fun setTimer(seconds: Int, label: String): Boolean {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceAtLeast(1))
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        MarcusLogStore.append("Timer intent accepted for ${seconds}s; the clock app's final state was not independently verified")
        return true
    }

    internal fun openUrl(url: String): Boolean {
        if (url.isBlank()) return false
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in setOf("http", "https", "google.navigation")) {
            MarcusLogStore.append("Rejected non-web URI scheme")
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        MarcusLogStore.append("View intent accepted for $url; the target page or app was not independently verified")
        return true
    }

    private suspend fun copyClipboard(text: String): Boolean {
        if (text.isBlank()) return false
        withContext(Dispatchers.Main) {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Marcus", text))
        }
        MarcusLogStore.append("Clipboard write call completed; the pasted result was not independently verified")
        return true
    }

    private fun sendSms(recipient: String, message: String): Boolean {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            MarcusLogStore.append("Missing SEND_SMS permission")
            return false
        }
        val smsManager = context.getSystemService(SmsManager::class.java)
        smsManager.sendTextMessage(recipient, null, message, null, null)
        MarcusLogStore.append("SMS send request submitted to Android for $recipient; carrier delivery was not confirmed")
        return true
    }

    private fun makeCall(recipient: String): Boolean {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CALL_PHONE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            MarcusLogStore.append("Missing CALL_PHONE permission")
            return false
        }
        val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$recipient")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        MarcusLogStore.append("Call intent accepted for $recipient; call connection was not confirmed")
        return true
    }

    private fun showNotification(title: String, message: String): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(ALERT_CHANNEL, "Marcus Alerts", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val notif = com.jarvis.agent.notification.MarcusNotifications.richBuilder(
            context, ALERT_CHANNEL,
            header = "Marcus",
            title = title.ifBlank { "Marcus" },
            body = message,
            contentIntent = com.jarvis.agent.notification.MarcusNotifications.openAppIntent(context)
        ).setAutoCancel(true).build()
        nm.notify(System.currentTimeMillis().toInt(), notif)
        return true
    }
}
