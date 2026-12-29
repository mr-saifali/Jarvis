package com.jarvis.agent.agentic

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.util.Calendar

/** Today's / this week's screen time per app, read on the phone. */
object UsageCoach {
    fun hasAccess(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** "App: N min" lines, biggest first, plus the total. */
    fun report(context: Context, week: Boolean): String {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val start = Calendar.getInstance().apply {
            if (week) add(Calendar.DAY_OF_YEAR, -6)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis
        val stats = usm.queryAndAggregateUsageStats(start, System.currentTimeMillis())
        val pm = context.packageManager
        val rows = stats.values
            .filter { it.totalTimeInForeground > 60_000 && it.packageName != context.packageName }
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
            .sortedByDescending { it.totalTimeInForeground }
        if (rows.isEmpty()) return ""
        val total = rows.sumOf { it.totalTimeInForeground } / 60_000
        val lines = rows.take(10).joinToString("\n") {
            val name = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it.packageName, 0)).toString() }.getOrDefault(it.packageName)
            "$name: ${it.totalTimeInForeground / 60_000} min"
        }
        return "${if (week) "Last 7 days" else "Today"} total: ${total / 60}h ${total % 60}m\n$lines"
    }
}
