package com.jarvis.agent.service

import android.content.Context
import com.jarvis.agent.browser.BrowserDomController
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlinx.coroutines.delay

/**
 * Background URL watchlist — Marcus chupke se HTTPS pages dekhta hai aur sirf
 * tab batata hai jab text / price / competitor info badle. Sab kuch phone par:
 * local SHA-256 ya local text compare, koi third-party upload nahi, screen free.
 */
object BackgroundWatchlist {
    private const val PREFS = "marcus_background_watchlist"
    private const val KEY_ITEMS = "urls"
    private const val KEY_LAST_CHECK = "last_check"
    private const val MAX_ITEMS = 20
    private const val CHECK_INTERVAL_MS = 10 * 60_000L

    private val CURRENCY_RX = Regex("""(?:₹|\$|€|£|INR\s*|USD\s*)\s*[\d,]+(?:\.\d{1,2})?""", RegexOption.IGNORE_CASE)
    private val DISCOUNT_RX = Regex("""\b\d{1,3}(?:\.\d+)?\s*%\s*off\b""", RegexOption.IGNORE_CASE)
    private val NUM_RX = Regex("""[\d,]+(?:\.\d+)?""")

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun read(c: Context): JSONArray = runCatching { JSONArray(prefs(c).getString(KEY_ITEMS, "[]")) }
        .getOrDefault(JSONArray())
    private fun write(c: Context, items: JSONArray) {
        prefs(c).edit().putString(KEY_ITEMS, items.toString()).apply()
    }

    fun isHttpsUrl(raw: String): Boolean = runCatching {
        val url = java.net.URL(raw.trim())
        url.protocol.equals("https", ignoreCase = true) && url.host.isNotBlank()
    }.getOrDefault(false)

    /** Page ke visible text se sabse kam currency price (ya discount) nikalta hai. */
    fun extractPrice(text: String): String? {
        val prices = CURRENCY_RX.findAll(text).map { it.value.trim() }.toList()
        return prices.minByOrNull { priceNumber(it) } ?: DISCOUNT_RX.find(text)?.value?.trim()
    }

    /** Competitor watch ke liye query wali pehli line, warna pehli matlabi line. */
    fun extractCompetitorLine(text: String, query: String = ""): String? {
        val lines = text.lines().map { it.trim() }.filter { it.length >= 12 }
        if (query.isNotBlank()) {
            lines.firstOrNull { it.contains(query, ignoreCase = true) }?.let { return it.take(180) }
        }
        return lines.firstOrNull()?.take(180)
    }

    @JvmOverloads
    fun add(c: Context, rawUrl: String, mode: String = "change", query: String = ""): String {
        val url = rawUrl.trim().trim('"', '\'', '<', '>')
        if (!isHttpsUrl(url)) return "Sir, sirf https:// wala link watchlist me aa sakta hai."
        val items = read(c)
        for (i in 0 until items.length()) {
            if (items.optJSONObject(i)?.optString("url") == url) {
                return "Sir, ye link pehle se watchlist me hai. 'unwatch $url' se hata sakte ho."
            }
        }
        if (items.length() >= MAX_ITEMS) return "Sir, watchlist full hai ($MAX_ITEMS links). Pehle ek hata do."
        val safeMode = if (mode in setOf("price", "deal", "competitor")) mode else "change"
        items.put(
            JSONObject()
                .put("url", url)
                .put("mode", safeMode)
                .put("query", query.take(80))
                .put("label", runCatching { java.net.URL(url).host }.getOrDefault(url))
                .put("hash", "")
                .put("lastValue", "")
        )
        write(c, items)
        val what = when (safeMode) {
            "price", "deal" -> "price/deal"
            "competitor" -> "competitor page"
            else -> "badlaav"
        }
        return "${MarcusReplyStyle.next("done")} $url par $what ki nazar rakhunga. Kuch badla to khud bata dunga."
    }

    fun remove(c: Context, rawUrl: String): String {
        val url = rawUrl.trim()
        val items = read(c)
        for (i in items.length() - 1 downTo 0) {
            if (items.optJSONObject(i)?.optString("url").orEmpty().contains(url, ignoreCase = true)) {
                items.remove(i)
                write(c, items)
                return "Sir, ye link watchlist se hata diya."
            }
        }
        return "Sir, ye link watchlist me nahi mila."
    }

    fun list(c: Context): String {
        val items = read(c)
        if (items.length() == 0) return "Sir, abhi koi link watchlist me nahi. 'watch https://...' ya 'price watch https://...' bolo."
        return "Sir, main in ${items.length()} links par nazar rakh raha hoon:\n" +
            (0 until items.length()).joinToString("\n") { i ->
                val it = items.optJSONObject(i) ?: return@joinToString ""
                val extra = it.optString("lastValue").takeIf { v -> v.isNotBlank() }?.let { v -> " · last: ${v.take(80)}" }.orEmpty()
                "• [${it.optString("mode", "change")}] ${it.optString("url")}$extra"
            }
    }

    /** Called from BackgroundHeartbeat; throttled to once per 10 minutes. */
    suspend fun check(c: Context): List<String> {
        val now = System.currentTimeMillis()
        val p = prefs(c)
        if (now - p.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL_MS) return emptyList()
        p.edit().putLong(KEY_LAST_CHECK, now).apply()
        val items = read(c)
        if (items.length() == 0) return emptyList()
        BrowserDomController.bind(c)
        val changes = mutableListOf<String>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val url = item.optString("url")
            if (!isHttpsUrl(url)) continue
            val text = runCatching {
                BrowserDomController.navigate(c, url, show = false)
                delay(300)
                BrowserDomController.pageText(c, 4000)
            }.getOrNull() ?: continue
            if (text.isBlank() || text.startsWith("Error", ignoreCase = true) || text.startsWith("Refused", ignoreCase = true)) continue
            val mode = item.optString("mode", "change")
            val label = item.optString("label")
            val old = item.optString("lastValue")
            val value = when (mode) {
                "price", "deal" -> extractPrice(text) ?: sha256(text).take(16)
                "competitor" -> extractCompetitorLine(text, item.optString("query")) ?: sha256(text).take(16)
                else -> sha256(text)
            }
            item.put("lastValue", value.take(180))
            item.put("hash", sha256(text))
            if (old.isNotBlank() && old != value) {
                val msg = when (mode) {
                    "price", "deal" -> if (priceNumber(value) < priceNumber(old)) {
                        "Sir, $label par price $old se $value ho gaya — deal mil rahi hai!"
                    } else "Sir, $label ka price badal gaya: $old → $value"
                    "competitor" -> "Sir, $label par naya text dikha: $value"
                    else -> "Sir, $label par kuch badla hai — abhi dekh lena: $url"
                }
                changes.add(msg)
                AutopilotLog.record(c, "watchlist", msg, false)
            }
        }
        write(c, items)
        return changes
    }

    /** Sirf price compare ke liye number (₹/$/% hata kar). */
    internal fun priceNumber(value: String): Double =
        NUM_RX.find(value)?.value?.replace(",", "")?.toDoubleOrNull() ?: Double.MAX_VALUE

    internal fun sha256(text: String): String = runCatching {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        bytes.joinToString("") { "%02x".format(it) }
    }.getOrDefault(text.length.toString())
}
