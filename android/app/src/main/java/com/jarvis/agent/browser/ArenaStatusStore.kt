package com.jarvis.agent.browser

import android.content.Context
import org.json.JSONObject

enum class ArenaState {
    IDLE,
    NEEDS_LOGIN,
    SENDING,
    WAITING,
    DONE,
    ERROR
}

data class ArenaStatus(
    val state: ArenaState = ArenaState.IDLE,
    val prompt: String = "",
    val reply: String = "",
    val url: String = "",
    val detail: String = "",
    val atMillis: Long = 0L
) {
    fun chatSummary(): String = when (state) {
        ArenaState.IDLE ->
            "Arena background browser abhi idle hai. Bolo: 'Arena ko ye prompt do: ...'."
        ArenaState.NEEDS_LOGIN ->
            "Arena login abhi ready nahi hai. Jarvis Browser kholke arena.ai par GitHub se ek baar login karo, phir prompt dobara bhejo."
        ArenaState.SENDING, ArenaState.WAITING ->
            "Arena par '${prompt.take(120)}' bhej diya gaya hai aur jawab aa raha hai. " +
                "Tum phone par apna kaam kar sakte ho; baad me 'Arena ka status btao' bolna."
        ArenaState.DONE ->
            if (reply.isBlank()) "Arena ne jawab bheja hai, par text read nahi ho saka. Jarvis Browser me dekh lo."
            else "Arena ka jawab: ${reply.take(900)}"
        ArenaState.ERROR ->
            "Arena background automation me dikkat aayi: ${detail.ifBlank { "page read nahi ho saka" }}. " +
                "Jarvis Browser kholke check kar lo."
    }
}

/** Persisted Arena background task status so chat can answer even after a process restart. */
object ArenaStatusStore {
    private const val PREFS = "jarvis_arena_bridge"
    private const val KEY = "status"

    fun save(context: Context, status: ArenaStatus) {
        val json = JSONObject().apply {
            put("state", status.state.name)
            put("prompt", status.prompt)
            put("reply", status.reply)
            put("url", status.url)
            put("detail", status.detail)
            put("at", status.atMillis)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, json.toString()).apply()
    }

    fun load(context: Context): ArenaStatus = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return ArenaStatus()
        val obj = JSONObject(raw)
        ArenaStatus(
            state = runCatching { ArenaState.valueOf(obj.optString("state", "IDLE")) }.getOrDefault(ArenaState.IDLE),
            prompt = obj.optString("prompt", ""),
            reply = obj.optString("reply", ""),
            url = obj.optString("url", ""),
            detail = obj.optString("detail", ""),
            atMillis = obj.optLong("at", 0L)
        )
    }.getOrDefault(ArenaStatus())
}
