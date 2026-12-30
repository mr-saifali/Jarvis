package com.jarvis.agent.agentic

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock

/** One-shot phone check-up: battery, temperature, storage, memory, uptime, with tips. */
object PhoneHealth {
    fun report(c: Context): String {
        val b = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: -1
        val tempC = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val status = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val health = when (b?.getIntExtra(BatteryManager.EXTRA_HEALTH, 0)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "achhi"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "kharab"
            BatteryManager.BATTERY_HEALTH_COLD -> "bahut thandi"
            else -> "theek"
        }
        val cycles = if (android.os.Build.VERSION.SDK_INT >= 34) b?.getIntExtra("android.os.extra.CYCLE_COUNT", -1) ?: -1 else -1

        val st = StatFs(Environment.getDataDirectory().path)
        val freeGb = st.availableBytes / 1e9
        val totalGb = st.totalBytes / 1e9
        val am = c.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val ramFree = mi.availMem / 1e9
        val ramTotal = mi.totalMem / 1e9
        val upHours = SystemClock.elapsedRealtime() / 3_600_000

        val tips = mutableListOf<String>()
        if (tempC >= 40) tips += "phone garam hai (${"%.0f".format(tempC)}°C) — charger hata ke heavy apps band karo"
        if (level in 0..19 && !charging) tips += "battery kam hai, charge laga lo"
        if (charging && level >= 90) tips += "90% ke upar ho gaya, battery lambi chalane ke liye charger nikal sakte ho"
        if (freeGb < 5) tips += "storage kam bacha hai — WhatsApp media aur purane videos saaf karo"
        if (mi.lowMemory || ramFree / ramTotal < 0.12) tips += "RAM bhari hai, background apps band karo"
        if (upHours >= 72) tips += "${upHours / 24} din se restart nahi hua, ek baar restart kar do"

        return buildString {
            append("Battery $level%${if (charging) " (charging)" else ""}, health $health, ${"%.1f".format(tempC)}°C")
            if (cycles > 0) append(", $cycles charge cycles")
            append(". Storage ${"%.1f".format(freeGb)} GB khaali / ${"%.0f".format(totalGb)} GB. ")
            append("RAM ${"%.1f".format(ramFree)} of ${"%.1f".format(ramTotal)} GB free. ")
            append(if (tips.isEmpty()) "Sab badhiya chal raha hai ✅" else "Tips: " + tips.joinToString("; ") + ".")
        }
    }
}
