package com.jarvis.agent.agentic

import android.content.Context
import android.telephony.SmsManager
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.service.DeviceActionExecutor
import com.jarvis.agent.service.MarcusAccessibilityService
import com.jarvis.agent.service.island.ContactResolver
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * "Raat 12 baje Rahul ko WhatsApp karo happy birthday" — you approve once
 * when scheduling; at the time Marcus sends it. SMS works even when locked;
 * WhatsApp needs the phone unlocked and Accessibility on (otherwise you get
 * a notification to send it yourself).
 */
object ScheduledMessages {
    private const val PREFS = "marcus_scheduled"
    private const val TAG = "marcus_scheduled_msg"
    private val fmt = SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH)

    data class Plan(val atMillis: Long, val who: String, val channel: String, val text: String)

    private val timeWord = """in\s+(\d+)\s*(min(?:ute)?s?|hours?|hrs?)\b|(\d+)\s*(min(?:ute)?s?|minat|ghante?|ghanta|hours?|hrs?)\s*(?:baad|me|mein|later)?|(?:(?:aaj|kal|parso|tomorrow|today)\s+)?(?:(?:subah|savere|dopahar|dophar|shaam|sham|raat|morning|afternoon|evening|night)\s+)?(\d{1,2})(?:[:.](\d{2}))?\s*(?:baje|bje|o'?clock|am|pm)\b"""
    private val triggerRx = Regex("""\b(baje|bje|baad|later|o'?clock|am|pm|schedule)\b""", RegexOption.IGNORE_CASE)
    private val channelRx = Regex("""\b(whatsapp|whats\s*app|wa|sms|message|msg|text)\b""", RegexOption.IGNORE_CASE)
    private val sendRx = Regex("""\b(bhejo|bhejna|bhej\s+dena|bhej\s+do|send|karo|kar\s+dena|wish\s+karna|wish\s+karo)\b""", RegexOption.IGNORE_CASE)

    fun looksLikeSchedule(p: String) =
        triggerRx.containsMatchIn(p) && channelRx.containsMatchIn(p) && Regex("""\bko\b|\bto\b""", RegexOption.IGNORE_CASE).containsMatchIn(p) && sendRx.containsMatchIn(p)

    fun parse(input: String, now: Calendar = Calendar.getInstance()): Plan? {
        val p = input.replace(Regex("""^(?:schedule|yaad\s+se)[:,]?\s+""", RegexOption.IGNORE_CASE), "").trim()
        val m = Regex(timeWord, RegexOption.IGNORE_CASE).find(p) ?: return null
        val t = m.value.lowercase()
        val cal = now.clone() as Calendar
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        val relN = m.groupValues[1].ifBlank { m.groupValues[3] }
        val relU = m.groupValues[2].ifBlank { m.groupValues[4] }
        if (relN.isNotBlank()) {
            val n = relN.toInt()
            if (relU.startsWith("min")) cal.add(Calendar.MINUTE, n) else cal.add(Calendar.HOUR_OF_DAY, n)
        } else {
            var h = m.groupValues[5].toIntOrNull() ?: return null
            val min = m.groupValues[6].toIntOrNull() ?: 0
            if (h > 23 || min > 59) return null
            val pm = Regex("""\b(pm|shaam|sham|raat|evening|night|dopahar|dophar|afternoon)\b""").containsMatchIn(t)
            val am = Regex("""\b(am|subah|savere|morning)\b""").containsMatchIn(t)
            if (pm && h in 1..11 && !(Regex("""raat|night""").containsMatchIn(t) && h == 12)) h += 12
            if (Regex("""raat|night""").containsMatchIn(t) && h == 12) h = 0
            if (am && h == 12) h = 0
            val dayShift = when {
                Regex("""\b(parso)\b""").containsMatchIn(t) -> 2
                Regex("""\b(kal|tomorrow)\b""").containsMatchIn(t) -> 1
                else -> 0
            }
            cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, min)
            cal.add(Calendar.DAY_OF_YEAR, dayShift)
            if (dayShift == 0 && cal.timeInMillis <= now.timeInMillis) {
                // "12 baje" with no am/pm: next time it comes round.
                if (!pm && !am && h < 12 && cal.timeInMillis + 12 * 3_600_000L > now.timeInMillis) cal.add(Calendar.HOUR_OF_DAY, 12)
                else cal.add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        val rest = (p.removeRange(m.range)).trim().replace(Regex("""\s+"""), " ")
        val channel = if (Regex("""whats\s*app|\bwa\b""", RegexOption.IGNORE_CASE).containsMatchIn(rest)) "whatsapp" else "sms"
        val who = Regex("""^(?:.*?\b(?:me|mein|pe|par)\s+)?([\p{L}][\p{L} .'-]{0,30}?)\s+(?:ko|to)\b""", RegexOption.IGNORE_CASE).find(rest)?.groupValues?.get(1)?.trim() ?: return null
        val after = rest.substring(rest.indexOf(who) + who.length).replaceFirst(Regex("""^\s*(?:ko|to)\s*""", RegexOption.IGNORE_CASE), "")
        val text = after
            .replace(Regex("""^(?:(?:whats\s*app|wa|sms|message|msg|text)\s*)?(?:(?:pe|par|me|mein)\s+)?(?:(?:message|msg)\s+)?(?:bhejo|bhejna|bhej\s+dena|bhej\s+do|send\s+karo|send|karo|kar\s+dena)?\s*(?:ki|that|:|-)?\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*(?:(?:ye|yeh)\s+)?(?:(?:message|msg)\s+)?(?:bhej\s+dena|bhej\s+do|bhejna|bhejo|send\s+kar\s+dena|send\s+karna|wish\s+karna|wish\s+karo)\s*$""", RegexOption.IGNORE_CASE), "")
            .trim().trim('"', '\'', '“', '”')
        if (who.isBlank() || text.length < 1) return null
        if (cal.timeInMillis - now.timeInMillis > 30L * 24 * 3_600_000) return null
        return Plan(cal.timeInMillis, who, channel, text)
    }

    fun describe(p: Plan) = "${fmt.format(Date(p.atMillis))} · ${p.who} ko ${if (p.channel == "whatsapp") "WhatsApp" else "SMS"}: \"${p.text}\""

    fun schedule(c: Context, plan: Plan, number: String?): String {
        val id = UUID.randomUUID().toString()
        val delayMs = (plan.atMillis - System.currentTimeMillis()).coerceAtLeast(0)
        val req = OneTimeWorkRequestBuilder<ScheduledMessageWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(TAG)
            .setInputData(workDataOf("id" to id, "who" to plan.who, "number" to (number ?: ""), "channel" to plan.channel, "text" to plan.text))
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork("sched:$id", androidx.work.ExistingWorkPolicy.REPLACE, req)
        val arr = list(c)
        arr.put(JSONObject().put("id", id).put("at", plan.atMillis).put("who", plan.who).put("ch", plan.channel).put("text", plan.text))
        save(c, arr)
        return id
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun save(c: Context, a: JSONArray) = prefs(c).edit().putString("list", a.toString()).apply()
    fun list(c: Context): JSONArray {
        val a = runCatching { JSONArray(prefs(c).getString("list", "[]")) }.getOrDefault(JSONArray())
        val out = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.getLong("at") > System.currentTimeMillis() - 60_000) out.put(it) }
        return out
    }
    fun remove(c: Context, id: String) {
        val a = list(c); val out = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.getString("id") != id) out.put(it) }
        save(c, out)
    }
    fun pendingSummary(c: Context): String {
        val a = list(c)
        if (a.length() == 0) return "Koi scheduled message nahi hai."
        return (0 until a.length()).joinToString("\n") { i ->
            a.getJSONObject(i).let { "• ${fmt.format(Date(it.getLong("at")))} → ${it.getString("who")} (${it.getString("ch")}): ${it.getString("text")}" }
        }
    }
    fun cancelAll(c: Context): Int {
        val n = list(c).length()
        WorkManager.getInstance(c).cancelAllWorkByTag(TAG)
        save(c, JSONArray())
        return n
    }
}

class ScheduledMessageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        val id = inputData.getString("id").orEmpty()
        val who = inputData.getString("who").orEmpty()
        val number = inputData.getString("number").orEmpty()
        val channel = inputData.getString("channel").orEmpty()
        val text = inputData.getString("text").orEmpty()
        ScheduledMessages.remove(c, id)
        val ok = runCatching {
            if (channel == "sms") {
                val num = number.ifBlank {
                    (ContactResolver(c).resolve(who) as? ContactResolver.Resolution.Found)?.contact?.number.orEmpty()
                }
                if (num.isBlank()) false else {
                    val sms = c.getSystemService(SmsManager::class.java)
                    sms.sendMultipartTextMessage(num, null, sms.divideMessage(text), null, null)
                    true
                }
            } else {
                val acc = MarcusAccessibilityService.instance
                if (acc == null) false else {
                    DeviceActionExecutor(c).openApp("whatsapp")
                    delay(1500)
                    acc.sendWhatsAppMessage(who, text)
                }
            }
        }.getOrDefault(false)
        MarcusLogStore.append("Scheduled $channel to $who: ${if (ok) "send request handed to Android" else "failed"}")
        AgentApprovals.result(
            c,
            if (ok) "Scheduled message bheja" else "Scheduled message nahi gaya",
            if (ok) "$who ko $channel: \"$text\" (delivery app/carrier confirm karega)"
            else "$who ko \"$text\" nahi bhej paya${if (channel == "whatsapp") " — phone lock tha ya Accessibility off. Ab khud bhej do." else " — number nahi mila ya SMS permission off."}"
        )
        return Result.success()
    }
}
