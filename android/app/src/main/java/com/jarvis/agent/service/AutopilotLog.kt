package com.jarvis.agent.service

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Per-module toggles, dry-run mode aur "Aaj background me kya hua" log. */
object AutopilotLog {
    const val MODULES = "notifications,due,digest,watchlist,goal,readlater,flow"
    private const val PREFS = "marcus_autopilot_controls"
    private const val KEY_LOG = "events"
    private const val MAX_ENTRIES = 100
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.ENGLISH)

    fun modules(): List<String> = MODULES.split(",")

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun moduleEnabled(c: Context, module: String): Boolean =
        prefs(c).getBoolean("module:$module", true)

    fun setModuleEnabled(c: Context, module: String, enabled: Boolean) {
        if (module !in modules()) return
        prefs(c).edit().putBoolean("module:$module", enabled).apply()
    }

    var dryRun: Boolean = false
        private set

    fun setDryRun(c: Context, enabled: Boolean) {
        dryRun = enabled
        prefs(c).edit().putBoolean("dry_run", enabled).apply()
    }

    fun isDryRun(c: Context): Boolean {
        dryRun = prefs(c).getBoolean("dry_run", false)
        return dryRun
    }

    private fun read(c: Context): JSONArray =
        runCatching { JSONArray(prefs(c).getString(KEY_LOG, "[]")) }.getOrDefault(JSONArray())

    fun record(c: Context, module: String, message: String, dryRun: Boolean = AutopilotLog.dryRun) {
        val arr = read(c)
        arr.put(
            JSONObject()
                .put("at", System.currentTimeMillis())
                .put("module", module)
                .put("message", message.take(300))
                .put("dryRun", dryRun)
        )
        while (arr.length() > MAX_ENTRIES) arr.remove(0)
        prefs(c).edit().putString(KEY_LOG, arr.toString()).apply()
    }

    fun today(c: Context): JSONArray {
        val today = dayFmt.format(Date())
        val arr = read(c)
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (dayFmt.format(Date(item.optLong("at", 0L))) == today) out.put(item)
        }
        return out
    }

    fun summary(c: Context): String {
        val done = today(c)
        val real = (0 until done.length()).mapNotNull { done.optJSONObject(it) }
            .filter { !it.optBoolean("dryRun", false) }
        val dryCount = done.length() - real.size
        if (done.length() == 0) return "Sir, aaj background me abhi koi kaam nahi hua."
        val head = "Sir, aaj background me ${real.size} kaam hue" +
            (if (dryCount > 0) " aur $dryCount dry-run me dekhe" else "") + ":"
        val top = real.takeLast(5).map { item ->
            "• ${timeFmt.format(Date(item.optLong("at", 0L)))} [${item.optString("module")}] ${item.optString("message").take(140)}"
        }
        return (listOf(head) + top).joinToString("\n")
    }

    fun modulesStatus(c: Context): String =
        "Sir, background modules: " + modules().joinToString(", ") { m ->
            "$m ${if (moduleEnabled(c, m)) "on" else "off"}"
        } + " · dry-run ${if (isDryRun(c)) "on" else "off"}."
}
