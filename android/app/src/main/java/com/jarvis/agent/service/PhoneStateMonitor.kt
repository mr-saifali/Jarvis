package com.jarvis.agent.service

import android.Manifest
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import org.json.JSONObject

/** A single honest snapshot shared by the Compose HUD, local persona and Brain heartbeat. */
data class StarkPhoneState(
    val batteryPercent: Int = -1,
    val charging: Boolean = false,
    val batteryTemperatureC: Double? = null,
    val dnd: Boolean = false,
    val locked: Boolean = true,
    val brightnessPercent: Int = -1,
    val volumePercent: Int = -1,
    val network: String = "Offline",
    val activeApp: String = "",
    val deviceModel: String = "",
    val androidVersion: String = "",
    val sdkInt: Int = 0,
    val uptimeMinutes: Long = 0L,
    val availableMemoryMb: Long = -1L,
    val totalMemoryMb: Long = -1L,
    val accessibility: Boolean = false,
    val notificationAccess: Boolean = false,
    val notifications: Boolean = false,
    val dndAccess: Boolean = false,
    val brightnessAccess: Boolean = false,
    val microphone: Boolean = false,
    val camera: Boolean = false,
    val flashlightHardware: Boolean = false,
    val sms: Boolean = false,
    val phone: Boolean = false,
    val overlay: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val tts: Boolean = false,
    val clockApp: Boolean = false,
    val mapsApp: Boolean = false
)

object PhoneStateMonitor {
    /** 15s heartbeat + 60s TTL = one camera/package scan every ~60s instead of every 15s. */
    private const val CACHED_TTL_MS = 60_000L
    private val cacheLock = Any()
    @Volatile private var cachedAt = 0L
    @Volatile private var cachedState: StarkPhoneState? = null

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Cached snapshot for every background heartbeat path (foreground bridge,
     * periodic worker): telemetry and capabilities share one hardware/package
     * scan, and concurrent callers never double-scan. Snapshot age stays within
     * 60s. Interactive UI and command paths still call [collect] for fresh state.
     */
    fun collectCached(context: Context): StarkPhoneState {
        cachedState?.let { if (System.currentTimeMillis() - cachedAt < CACHED_TTL_MS) return it }
        return synchronized(cacheLock) {
            cachedState?.let {
                if (System.currentTimeMillis() - cachedAt < CACHED_TTL_MS) return@synchronized it
            }
            collect(context).also {
                cachedState = it
                cachedAt = System.currentTimeMillis()
            }
        }
    }

    fun collect(context: Context): StarkPhoneState {
        val appContext = context.applicationContext
        val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val propertyCapacity = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val battery = when {
            level >= 0 && scale > 0 -> (level * 100.0 / scale).toInt().coerceIn(0, 100)
            propertyCapacity >= 0 && propertyCapacity <= 100 -> propertyCapacity
            else -> -1
        }
        val batteryStatus = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = batteryStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
            batteryStatus == BatteryManager.BATTERY_STATUS_FULL
        val rawTemperature = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val temperature = if (rawTemperature == Int.MIN_VALUE) null else rawTemperature / 10.0

        val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val keyguard = appContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val currentVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val volume = if (maxVolume > 0 && currentVolume >= 0) {
            (currentVolume * 100.0 / maxVolume).toInt().coerceIn(0, 100)
        } else -1
        val brightness = try {
            val raw = Settings.System.getInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            (raw * 100.0 / 255.0).toInt().coerceIn(0, 100)
        } catch (_: Exception) { -1 }

        val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val networkCaps = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        val network = when {
            networkCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
            networkCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Mobile data"
            networkCaps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
            connectivity.activeNetwork != null -> "Connected"
            else -> "Offline"
        }

        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memory)
        val power = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        val packageManager = appContext.packageManager
        val cameraPermission = granted(appContext, Manifest.permission.CAMERA)
        val flashHardware = try {
            val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            cameraManager.cameraIdList.any { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: Exception) { false }
        val clockHandler = try {
            packageManager.queryIntentActivities(Intent(AlarmClock.ACTION_SET_ALARM), 0).isNotEmpty() ||
                packageManager.queryIntentActivities(Intent(AlarmClock.ACTION_SET_TIMER), 0).isNotEmpty()
        } catch (_: Exception) { false }
        val mapsHandler = try {
            packageManager.getLaunchIntentForPackage("com.google.android.apps.maps") != null ||
                packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=test")), 0).isNotEmpty()
        } catch (_: Exception) { false }
        val ttsHandler = try {
            packageManager.queryIntentActivities(Intent(TextToSpeech.Engine.ACTION_CHECK_TTS_DATA), 0).isNotEmpty()
        } catch (_: Exception) { false }

        return StarkPhoneState(
            batteryPercent = battery,
            charging = charging,
            batteryTemperatureC = temperature,
            dnd = notificationManager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL,
            locked = keyguard.isKeyguardLocked,
            brightnessPercent = brightness,
            volumePercent = volume,
            network = network,
            activeApp = MarcusAccessibilityService.lastForegroundPackage.substringAfterLast('.'),
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = Build.VERSION.RELEASE ?: "",
            sdkInt = Build.VERSION.SDK_INT,
            uptimeMinutes = SystemClock.elapsedRealtime() / 60_000L,
            availableMemoryMb = memory.availMem / (1024L * 1024L),
            totalMemoryMb = memory.totalMem / (1024L * 1024L),
            accessibility = MarcusAccessibilityService.isReady(),
            notificationAccess = MarcusNotificationService.isReady(),
            notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                granted(appContext, Manifest.permission.POST_NOTIFICATIONS),
            dndAccess = notificationManager.isNotificationPolicyAccessGranted,
            brightnessAccess = Settings.System.canWrite(appContext),
            microphone = granted(appContext, Manifest.permission.RECORD_AUDIO),
            camera = cameraPermission,
            flashlightHardware = flashHardware,
            sms = granted(appContext, Manifest.permission.SEND_SMS),
            phone = granted(appContext, Manifest.permission.CALL_PHONE),
            overlay = Settings.canDrawOverlays(appContext),
            batteryUnrestricted = power.isIgnoringBatteryOptimizations(appContext.packageName),
            tts = ttsHandler,
            clockApp = clockHandler,
            mapsApp = mapsHandler
        )
    }

    fun telemetryJson(state: StarkPhoneState): JSONObject = JSONObject().apply {
        if (state.batteryPercent >= 0) put("battery", state.batteryPercent)
        put("charging", state.charging)
        state.batteryTemperatureC?.let { put("temperatureC", it) }
        put("dnd", state.dnd)
        put("locked", state.locked)
        if (state.brightnessPercent >= 0) put("brightness", state.brightnessPercent)
        if (state.volumePercent >= 0) put("volume", state.volumePercent)
        put("wifi", state.network)
        if (state.activeApp.isNotBlank()) put("activeApp", state.activeApp)
        put("uptimeMinutes", state.uptimeMinutes)
        if (state.availableMemoryMb >= 0) put("availableMemoryMb", state.availableMemoryMb)
        if (state.totalMemoryMb >= 0) put("totalMemoryMb", state.totalMemoryMb)
        put("deviceModel", state.deviceModel)
        put("androidVersion", state.androidVersion)
    }

    fun capabilitiesJson(state: StarkPhoneState): JSONObject = JSONObject().apply {
        put("accessibility", state.accessibility)
        // Legacy keys retained for existing Brain rules.
        put("notifications", state.notificationAccess)
        put("dnd", state.dndAccess)
        put("brightness", state.brightnessAccess)
        put("notification_access", state.notificationAccess)
        put("notification_permission", state.notifications)
        put("dnd_access", state.dndAccess)
        put("write_settings", state.brightnessAccess)
        put("microphone", state.microphone)
        put("camera", state.camera)
        put("flashlight", state.camera && state.flashlightHardware)
        put("flashlight_hardware", state.flashlightHardware)
        put("sms", state.sms)
        put("phone", state.phone)
        put("overlay", state.overlay)
        put("battery_unrestricted", state.batteryUnrestricted)
        put("tts", state.tts)
        put("clock_app", state.clockApp)
        put("maps_app", state.mapsApp)
        put("android_28", state.sdkInt >= 28)
        put("android_29", state.sdkInt >= 29)
    }
}
