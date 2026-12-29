package com.jarvis.agent.agentic

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Screen Recall — a private, on-phone memory of what was on screen.
 * Off by default. Stores short text snippets (no images) for 7 days in the
 * app's private storage. Never records password fields, banking/payment/
 * password-manager apps, the keyboard or Marcus itself. Nothing is uploaded
 * until the user asks a question, and then only the few matching snippets.
 */
object ScreenRecall {
    private const val PREFS = "marcus_recall"
    private const val KEEP_DAYS = 7
    private val io = Executors.newSingleThreadExecutor()
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFmt = SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH)
    private val lastCapture = HashMap<String, Long>()
    private var lastHash = 0

    private val BLOCKED = listOf(
        "bank", "pay", "wallet", "upi", "paisa", "paytm", "phonepe", "bhim", "credit", "loan", "finance",
        "zerodha", "groww", "upstox", "kite", "trading", "crypto", "binance", "coinbase",
        "bitwarden", "1password", "lastpass", "keepass", "dashlane", "authenticator", "authy",
        "inputmethod", "keyboard", "systemui", "launcher", "packageinstaller", "permissioncontroller"
    )

    fun enabled(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", false)
    fun setEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()

    private fun dir(context: Context) = File(context.filesDir, "recall").apply { mkdirs() }

    fun isBlocked(pkg: String, ownPkg: String): Boolean {
        val p = pkg.lowercase()
        return p == ownPkg || BLOCKED.any { p.contains(it) }
    }

    /** Called from the accessibility service; throttled to one capture per app every 8 seconds. */
    fun maybeCapture(context: Context, pkg: String, root: AccessibilityNodeInfo?) {
        if (root == null || pkg.isBlank() || !enabled(context) || isBlocked(pkg, context.packageName)) return
        val now = System.currentTimeMillis()
        if (now - (lastCapture[pkg] ?: 0L) < 8_000) return
        lastCapture[pkg] = now
        val parts = mutableListOf<String>()
        var hasPassword = false
        fun visit(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 30 || parts.size > 120) return
            if (n.isPassword) { hasPassword = true; return }
            if (n.isVisibleToUser) {
                val t = n.text?.toString()?.trim().orEmpty().ifEmpty { n.contentDescription?.toString()?.trim().orEmpty() }
                if (t.length in 2..300) parts.add(t)
            }
            for (i in 0 until n.childCount) visit(n.getChild(i), depth + 1)
        }
        visit(root, 0)
        if (hasPassword || parts.isEmpty()) return
        val text = parts.distinct().joinToString(" | ").take(1500)
        if (Regex("""\b\d{4,8}\b.*\b(otp|code|pin)\b|\b(otp|pin)\b.*\b\d{4,8}\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) return
        val hash = (pkg + text).hashCode()
        if (hash == lastHash) return
        lastHash = hash
        val label = runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))
        val line = JSONObject().put("t", now).put("app", label).put("text", text).toString()
        io.execute {
            runCatching {
                File(dir(context), "${dayFmt.format(Date(now))}.jsonl").appendText(line + "\n")
                purge(context)
            }
        }
    }

    private fun purge(context: Context) {
        val cutoff = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
        dir(context).listFiles()?.forEach { f ->
            val day = runCatching { dayFmt.parse(f.nameWithoutExtension)?.time }.getOrNull() ?: return@forEach
            if (day < cutoff - 86_400_000L) f.delete()
        }
    }

    fun clear(context: Context) {
        dir(context).listFiles()?.forEach { it.delete() }
    }

    fun count(context: Context): Int = dir(context).listFiles()?.sumOf { f -> runCatching { f.readLines().size }.getOrDefault(0) } ?: 0

    private val STOP = setOf(
        "kya", "kaun", "kaunsa", "kaunsi", "tha", "thi", "the", "maine", "mene", "main", "mai", "dekha", "dekhi", "dekhe",
        "yaad", "hai", "ko", "ki", "ka", "ke", "me", "mein", "par", "pe", "se", "aur", "wo", "woh", "jo", "kal", "aaj",
        "what", "did", "i", "see", "saw", "was", "the", "a", "an", "on", "in", "of", "to", "my", "recall", "remember", "find",
        "kab", "kaha", "kahan", "batao", "btao", "tha?", "us", "uss", "wala", "wali"
    )

    /** Top matching snippets for the question, newest first among equal scores. */
    fun search(context: Context, question: String, limit: Int = 14): String {
        val words = question.lowercase().split(Regex("[^\\p{L}\\d]+")).filter { it.length > 1 && it !in STOP }
        val since = when {
            Regex("\\baaj\\b|\\btoday\\b", RegexOption.IGNORE_CASE).containsMatchIn(question) -> startOfDay(0)
            Regex("\\bkal\\b|\\byesterday\\b", RegexOption.IGNORE_CASE).containsMatchIn(question) -> startOfDay(1)
            else -> 0L
        }
        val until = if (Regex("\\bkal\\b|\\byesterday\\b", RegexOption.IGNORE_CASE).containsMatchIn(question)) startOfDay(0) else Long.MAX_VALUE
        val hits = mutableListOf<Triple<Int, Long, String>>()
        dir(context).listFiles()?.sortedDescending()?.forEach { f ->
            f.forEachLine { raw ->
                val o = runCatching { JSONObject(raw) }.getOrNull() ?: return@forEachLine
                val t = o.optLong("t")
                if (t < since || t >= until) return@forEachLine
                val app = o.optString("app")
                val text = o.optString("text")
                val hay = "$app $text".lowercase()
                val score = if (words.isEmpty()) 1 else words.count { hay.contains(it) }
                if (score > 0) hits.add(Triple(score, t, "${timeFmt.format(Date(t))} · $app · ${text.take(500)}"))
            }
        }
        return hits.sortedWith(compareByDescending<Triple<Int, Long, String>> { it.first }.thenByDescending { it.second })
            .take(limit).joinToString("\n") { it.third }
    }

    private fun startOfDay(daysAgo: Int): Long {
        val c = java.util.Calendar.getInstance()
        c.add(java.util.Calendar.DAY_OF_YEAR, -daysAgo)
        c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0)
        c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
}
