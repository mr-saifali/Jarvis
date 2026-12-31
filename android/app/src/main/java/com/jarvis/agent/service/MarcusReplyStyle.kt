package com.jarvis.agent.service

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bilkul human Hinglish replies — koi "Queued", "receipt", "Agent", "status"
 * ya doosra robotic word nahi. Har mood ke 15 alag lines ghoom kar aate hain.
 */
object MarcusReplyStyle {
    private val START_LINES = listOf(
        "Bss abhi krta hu sir…",
        "Haan sir, abhi dekh leta hu.",
        "Challenge accepted sir, abhi kar deta hu.",
        "Thoda sa await karo sir, chal raha hai.",
        "Ji boss, abhi firi bhej diya.",
        "Kar raha hu sir, tension mat lo.",
        "Haan ji, abhi haath laga diya.",
        "Bilkul sir, abhi ho jayega.",
        "Chal gaya kaam sir, bas phone ka thoda intazaar.",
        "Ji sir, tune kar diya — abhi chal raha hai.",
        "Haan boss, sab ek saath bhej diya.",
        "Abhi krta hu sir, bas ek second.",
        "Ok sir, main sambhal leta hu.",
        "Ji haan, abhi chal pada hai.",
        "Relax sir, ye main abhi kar dunga."
    )
    private val DONE_LINES = listOf(
        "Done boss.",
        "Ho gaya sir.",
        "Done, boss — sab theek.",
        "Ho gaya ji, kaam ho gaya.",
        "Boss, done! Ek baar dekh lena.",
        "Done sir, chal gaya.",
        "Ho gaya boss, maine sambhal liya.",
        "Perfect sir, done.",
        "Done boss, sab set.",
        "Ji sir, kaam ho gaya.",
        "Done! Chal raha hai na, dekh lena.",
        "Bilkul sir, kaam ho gaya.",
        "Done boss, next batao.",
        "Ho gaya ji boss, ready hoon.",
        "Sab done sir, aur kuch?"
    )
    private val FAIL_LINES = listOf(
        "Arre sir, ye nahi chal paya.",
        "Boss, thoda ruk gaya kaam.",
        "Maaf karo sir, is baar nahi ho paya.",
        "Ji sir, phone ne mana kar diya.",
        "Boss, ek baar dobara bolo na.",
        "Nahi ho paya ji, main dobara try karunga.",
        "Thoda issue aa gaya sir.",
        "Sir, ye abhi nahi chal paya."
    )
    private val APPROVAL_LINES = listOf(
        "Samajh gaya sir, pehle tumhara Approve chahiye.",
        "Ji boss, ye thoda sensitive hai — approve kar do tab chalega.",
        "Haan sir, main ruk gaya hoon. Approve karte hi kar dunga.",
        "Boss, ek baar approve kar do, phir main abhi kar dunga."
    )

    private val counters = mapOf(
        "start" to AtomicInteger(),
        "done" to AtomicInteger(),
        "fail" to AtomicInteger(),
        "approval" to AtomicInteger()
    )

    @JvmStatic fun next(mood: String): String {
        val pool = when (mood) {
            "done" -> DONE_LINES
            "fail" -> FAIL_LINES
            "approval" -> APPROVAL_LINES
            else -> START_LINES
        }
        val index = counters.getValue(mood).getAndIncrement().floorMod(pool.size)
        return pool[index]
    }

    private fun Int.floorMod(size: Int): Int = ((this % size) + size) % size

    /** Phone par bhejne wale kaam ka chhota, insaan jaisa naam. */
    @JvmStatic fun friendlyActionLabel(action: JSONObject): String {
        val level = action.optInt("level", -1)
        return when (action.optString("type", "")) {
            "set_volume" -> when (action.optString("mode", "")) {
                "mute" -> "awaz band"
                "unmute" -> "awaz chalu"
                "vibrate" -> "sirf vibrate"
                else -> if (level >= 0) "volume $level%" else "volume set"
            }
            "media_control" -> when (action.optString("command", "")) {
                "play", "resume" -> "gaana play"
                "pause", "stop" -> "gaana rok"
                "next" -> "agla gaana"
                "previous" -> "pichla gaana"
                else -> "gaana control"
            }
            "set_flashlight" -> if (!action.optBoolean("enabled", true)) "torch off" else "torch on"
            "set_brightness" -> "brightness ${if (level >= 0) level else action.optInt("level", 65)}%"
            "set_dnd" -> if (!action.optBoolean("enabled", true)) "DND off" else "DND on"
            "open_app" -> "${action.optString("app", "app").ifBlank { "app" }} kholo"
            "open_settings" -> "${action.optString("panel", "settings").ifBlank { "settings" }} kholo"
            "set_alarm" -> listOf("alarm", action.optString("time", "").trim()).filter { it.isNotBlank() }.joinToString(" ")
            "set_timer" -> listOf("timer", action.optString("seconds", action.optString("duration", "")).trim()).filter { it.isNotBlank() }.joinToString(" ")
            "play_youtube" -> action.optString("query", "").takeIf { it.isNotBlank() }?.let { "YouTube par \"$it\"" } ?: "YouTube chalu"
            "send_message" -> "${action.optString("recipient", "").ifBlank { "message" }} ko message"
            "send_sms" -> "${action.optString("recipient", "").ifBlank { "SMS" }} ko SMS"
            "make_call" -> "${action.optString("recipient", "").ifBlank { "call" }} ko call"
            else -> action.optString("label", action.optString("type", "kaam")).lowercase()
        }
    }

    @JvmStatic fun friendlyActionList(actions: JSONArray): String =
        (0 until actions.length()).mapNotNull { index ->
            val action = actions.optJSONObject(index) ?: return@mapNotNull null
            friendlyActionLabel(action).takeIf { it.isNotBlank() }
        }.distinct().joinToString(", ")

    @JvmStatic fun startMessage(actions: JSONArray = JSONArray()): String {
        val labels = friendlyActionList(actions)
        return if (labels.isBlank()) next("start")
        else "${next("start")} $labels bhej diya. Phone se OK aate hi batata hoon."
    }

    @JvmStatic fun doneMessage(actions: JSONArray = JSONArray()): String {
        val labels = friendlyActionList(actions)
        val line = next("done")
        return if (labels.isBlank()) line else "$line $labels ho gaya."
    }

    @JvmStatic fun failMessage(actions: JSONArray = JSONArray()): String {
        val labels = friendlyActionList(actions)
        val line = next("fail")
        return if (labels.isBlank()) line else "$line $labels nahi chal paya."
    }

    @JvmStatic fun approvalMessage(): String = next("approval")
}
