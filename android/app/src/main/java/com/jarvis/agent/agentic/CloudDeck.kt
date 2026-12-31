package com.jarvis.agent.agentic

import android.content.Context
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cloud Deck: extra screen elements whose data/logic lives on the Brain cloud.
 * The phone only keeps card metadata and small encrypted JSON snapshots
 * (bounded, offline-friendly, 0 Brain tokens to render), so Saif can add many
 * cloud-backed elements without growing the APK or phone compute load.
 */
object CloudDeckLogic {
    data class Card(
        val id: String,
        val title: String,
        val endpoint: String,
        val refreshSec: Int = 600,
        val source: String = "cloud"
    )

    data class Cached(val card: Card, val payload: String, val at: Long, val stale: Boolean = false)

    val allowlist = setOf(
        "/api/founder/board", "/api/github/prs", "/api/github/status", "/api/sandbox/status",
        "/api/briefing", "/api/models/status", "/api/spending/status",
        "/api/capabilities/expansion", "/api/abilities", "/api/roi/digest", "/api/arena/usage"
    )
    const val MAX_CARDS = 12
    const val MAX_PAYLOAD = 4_000

    fun slug(title: String): String =
        title.lowercase().replace(Regex("""[^a-z0-9]+"""), "-").trim('-').take(32).ifBlank { "card" }

    fun validate(card: Card): Card? {
        val id = card.id.trim().lowercase()
        val title = card.title.trim().take(60)
        val endpoint = card.endpoint.trim()
        if (!Regex("""^[a-z0-9][a-z0-9_-]{0,40}$""").matches(id)) return null
        if (title.isBlank() || endpoint !in allowlist) return null
        return card.copy(id = id, title = title, endpoint = endpoint, refreshSec = card.refreshSec.coerceIn(0, 86_400))
    }

    fun parseAdd(input: String): Card? {
        val parts = input.trim().split(Regex("""\s+"""))
        if (parts.size < 2) return null
        val endpoint = parts.last()
        val title = parts.dropLast(1).joinToString(" ").trim()
        val card = Card(slug(title), title, endpoint)
        return validate(card)
    }

    fun mergeCatalog(server: List<Card>, local: List<Card>): List<Card> {
        val seen = HashSet<String>()
        return (server + local).mapNotNull { validate(it) }.filter { seen.add(it.id) }.take(MAX_CARDS)
    }

    fun isStale(cached: Cached, now: Long): Boolean =
        cached.card.refreshSec > 0 && now - cached.at > cached.card.refreshSec * 1000L

    fun summary(rows: List<Cached>, now: Long): String {
        if (rows.isEmpty()) return "Abhi koi cloud screen element nahi hai. 'deck add <title> /api/founder/board' se jodo."
        return "Cloud screen elements (${rows.size}, phone par sirf chhota cached JSON):\n" + rows.take(MAX_CARDS).joinToString("\n") { r ->
            val mark = if (isStale(r, now)) "purana cache" else "fresh"
            "- ${r.card.id} [${r.card.title}] ${r.card.endpoint} · $mark · ${r.payload.length} chars"
        }
    }

    fun clip(payload: String): String = payload.take(MAX_PAYLOAD)
}

object CloudDeckStore {
    private const val PREFS = "marcus_cloud_deck"
    private const val KEY_CARDS = "cards"
    private const val KEY_CACHE = "cache"
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun cards(c: Context): List<CloudDeckLogic.Card> {
        val raw = OnDeviceVault.getString(c, KEY_CARDS) ?: prefs(c).getString(KEY_CARDS, "") ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<CloudDeckLogic.Card>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            CloudDeckLogic.validate(
                CloudDeckLogic.Card(
                    o.optString("id"), o.optString("title"), o.optString("endpoint"),
                    o.optInt("refreshSec", 600), o.optString("source").ifBlank { "cloud" }
                )
            )?.let { out.add(it) }
        }
        return out.take(CloudDeckLogic.MAX_CARDS)
    }

    private fun saveCards(c: Context, rows: List<CloudDeckLogic.Card>) {
        val arr = JSONArray()
        rows.take(CloudDeckLogic.MAX_CARDS).forEach {
            arr.put(JSONObject().put("id", it.id).put("title", it.title).put("endpoint", it.endpoint)
                .put("refreshSec", it.refreshSec).put("source", it.source))
        }
        val text = arr.toString()
        if (!OnDeviceVault.putString(c, KEY_CARDS, text)) prefs(c).edit().putString(KEY_CARDS, text).apply()
        else prefs(c).edit().remove(KEY_CARDS).apply()
    }

    fun add(c: Context, card: CloudDeckLogic.Card): String {
        val valid = CloudDeckLogic.validate(card) ?: return "Sirf allow-listed Brain endpoints cloud card ban sakte hain."
        val next = CloudDeckLogic.mergeCatalog(emptyList(), cards(c) + valid)
        if (next.none { it.id == valid.id }) return "Max ${CloudDeckLogic.MAX_CARDS} cards ho gaye ya endpoint allow-list me nahi hai."
        saveCards(c, next)
        return "Cloud screen element jod diya: '${valid.title}' (${valid.endpoint}). Phone par sirf chhota cached data aayega."
    }

    fun remove(c: Context, idOrTitle: String): String {
        val q = idOrTitle.trim().lowercase()
        val cur = cards(c)
        val target = cur.firstOrNull { it.id == q || it.title.lowercase().contains(q) }
            ?: return "Card '$idOrTitle' nahi mila."
        saveCards(c, cur.filter { it.id != target.id })
        return "Cloud screen element '${target.title}' hata diya."
    }

    fun cache(c: Context): List<CloudDeckLogic.Cached> {
        val raw = OnDeviceVault.getString(c, KEY_CACHE) ?: prefs(c).getString(KEY_CACHE, "") ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<CloudDeckLogic.Cached>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val card = CloudDeckLogic.validate(
                CloudDeckLogic.Card(o.optString("id"), o.optString("title"), o.optString("endpoint"), o.optInt("refreshSec", 600))
            ) ?: continue
            out.add(CloudDeckLogic.Cached(card, o.optString("payload").take(CloudDeckLogic.MAX_PAYLOAD), o.optLong("at"), false))
        }
        return out
    }

    fun put(c: Context, card: CloudDeckLogic.Card, payload: String, now: Long = System.currentTimeMillis()) {
        val next = (listOf(CloudDeckLogic.Cached(card, CloudDeckLogic.clip(payload), now, false)) + cache(c))
            .distinctBy { it.card.id }.take(CloudDeckLogic.MAX_CARDS)
        val arr = JSONArray()
        next.forEach { arr.put(JSONObject().put("id", it.card.id).put("title", it.card.title)
            .put("endpoint", it.card.endpoint).put("refreshSec", it.card.refreshSec)
            .put("payload", it.payload).put("at", it.at)) }
        val text = arr.toString()
        if (!OnDeviceVault.putString(c, KEY_CACHE, text)) prefs(c).edit().putString(KEY_CACHE, text).apply()
        else prefs(c).edit().remove(KEY_CACHE).apply()
    }
}

object CloudDeckSync {
    /** Pulls server catalog + bounded card payloads; all heavy work stays on the Brain. */
    suspend fun refresh(c: Context, id: String = ""): String {
        val app = c.applicationContext
        val api = MarcusApiClient(MarcusConfig(app))
        val catalog = runCatching { api.agentRunRequest("GET", "/api/deck") }.getOrNull()
            ?: return "Cloud deck catalog nahi mila — Brain connection check karo. Purana cached data phone par safe hai."
        val server = mutableListOf<CloudDeckLogic.Card>()
        val arr = catalog.optJSONArray("cards") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            CloudDeckLogic.validate(CloudDeckLogic.Card(
                o.optString("id"), o.optString("title"), o.optString("endpoint"), o.optInt("refreshSec", 600)
            ))?.let { server.add(it) }
        }
        val all = CloudDeckLogic.mergeCatalog(server, CloudDeckStore.cards(app))
        val targets = if (id.isBlank()) all else all.filter { it.id.equals(id, true) || it.title.contains(id, true) }
        if (targets.isEmpty()) return "Card '$id' nahi mila."
        var ok = 0
        var failed = 0
        for (card in targets.take(CloudDeckLogic.MAX_CARDS)) {
            val r = runCatching { api.agentRunRequest("GET", "/api/deck/data?id=${android.net.Uri.encode(card.id)}") }.getOrNull()
            if (r != null && r.optBoolean("ok", false)) {
                CloudDeckStore.put(app, card, r.optJSONObject("payload")?.toString() ?: "{}")
                ok++
            } else failed++
        }
        return "Cloud screen elements refresh: $ok fresh${if (failed > 0) ", $failed failed (purana cache dikhega)" else ""}. " +
            CloudDeckLogic.summary(CloudDeckStore.cache(app), System.currentTimeMillis())
    }
}
