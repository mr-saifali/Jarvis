package com.jarvis.agent.agentic

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale

/**
 * Kharcha tracker. Off by default. Reads bank / UPI payment notifications on
 * the phone and keeps only amount, merchant and time in private storage —
 * never the full text, account numbers, balances or OTPs. Nothing is uploaded.
 */
object ExpenseTracker {
    private const val PREFS = "marcus_expenses"
    private val amountRx = Regex("""(?:rs\.?|inr|₹)\s?([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val debitRx = Regex("""\b(debited|spent|paid|sent|withdrawn|purchase|dr\.?|payment\s+of|paid\s+to|transferred)\b""", RegexOption.IGNORE_CASE)
    private val creditRx = Regex("""\b(credited|received|refund(?:ed)?|cr\.?)\b""", RegexOption.IGNORE_CASE)
    private val skipRx = Regex("""\b(otp|one[\s-]?time|verification|code\s+is|will\s+be\s+debited|due|requested|request\s+from|failed|declined|reversed|bill\s+generated|minimum\s+amount)\b""", RegexOption.IGNORE_CASE)
    private val merchantRx = Regex("""\b(?:to|at|towards|for|paid\s+to)\s+([A-Za-z][A-Za-z0-9 &._'-]{1,32}?)(?=\s+(?:on|via|using|ref|upi|txn|from|a/c|ac|for|is|was|\d)|[.,;]|$)""", RegexOption.IGNORE_CASE)
    private val merchantSkip = setOf("your", "you", "a/c", "account", "ac", "card", "mobile", "the", "rs", "inr")

    data class Entry(val ts: Long, val amount: Double, val merchant: String, val credit: Boolean)

    fun enabled(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", false)
    fun setEnabled(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
    private fun file(c: Context) = File(c.filesDir, "expenses.jsonl")

    fun parse(text: String): Entry? {
        if (skipRx.containsMatchIn(text)) return null
        val amt = amountRx.find(text)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: return null
        if (amt <= 0 || amt > 10_00_000) return null
        val isDebit = debitRx.containsMatchIn(text)
        val isCredit = creditRx.containsMatchIn(text) && !isDebit
        if (!isDebit && !isCredit) return null
        val merchant = merchantRx.findAll(text).map { it.groupValues[1].trim() }
            .firstOrNull { m -> m.lowercase().split(" ").first() !in merchantSkip && !m.any { it.isDigit() && m.count(Char::isDigit) > 4 } }
            ?.replace(Regex("""\s+"""), " ")?.take(28) ?: "Unknown"
        return Entry(System.currentTimeMillis(), amt, merchant, isCredit)
    }

    /** The same payment usually arrives twice (bank app + SMS); skip repeats within 3 minutes. */
    @Synchronized
    fun record(c: Context, title: String, text: String) {
        if (!enabled(c)) return
        val e = parse("$title. $text") ?: return
        val recent = all(c).lastOrNull { e.ts - it.ts < 180_000 && it.amount == e.amount && it.credit == e.credit }
        if (recent != null) return
        file(c).appendText(JSONObject().put("ts", e.ts).put("a", e.amount).put("m", e.merchant).put("c", e.credit).toString() + "\n")
    }

    fun all(c: Context): List<Entry> = runCatching {
        file(c).takeIf { it.exists() }?.readLines()?.mapNotNull { line ->
            runCatching { JSONObject(line).let { Entry(it.getLong("ts"), it.getDouble("a"), it.optString("m"), it.optBoolean("c")) } }.getOrNull()
        }.orEmpty()
    }.getOrDefault(emptyList())

    fun clear(c: Context) { file(c).delete() }
    fun count(c: Context) = all(c).size

    private fun since(period: String): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        when (period) {
            "week" -> set(Calendar.DAY_OF_WEEK, firstDayOfWeek)
            "month" -> set(Calendar.DAY_OF_MONTH, 1)
            "yesterday" -> add(Calendar.DAY_OF_YEAR, -1)
        }
    }.timeInMillis

    private fun rupees(v: Double) = "₹" + String.format(Locale.ENGLISH, "%,.0f", v)

    fun summary(c: Context, question: String): String {
        val q = question.lowercase()
        val period = when {
            Regex("""kal\b|yesterday""").containsMatchIn(q) -> "yesterday"
            Regex("""hafte|week|saptah""").containsMatchIn(q) -> "week"
            Regex("""mahin|month""").containsMatchIn(q) -> "month"
            else -> "today"
        }
        val label = mapOf("today" to "Aaj", "yesterday" to "Kal", "week" to "Is hafte", "month" to "Is mahine")[period]!!
        val start = since(period)
        val end = if (period == "yesterday") since("today") else Long.MAX_VALUE
        val list = all(c).filter { it.ts in start until end }
        val spent = list.filter { !it.credit }
        if (spent.isEmpty()) return "$label koi payment notification nahi mila. (Tracker sirf on karne ke baad ke payments ginta hai.)"
        val total = spent.sumOf { it.amount }
        val top = spent.groupBy { it.merchant }.mapValues { e -> e.value.sumOf { it.amount } }
            .entries.sortedByDescending { it.value }.take(3)
            .joinToString(", ") { "${it.key} ${rupees(it.value)}" }
        val got = list.filter { it.credit }.sumOf { it.amount }
        val biggest = spent.maxBy { it.amount }
        return buildString {
            append("$label ka kharcha ${rupees(total)} (${spent.size} payments). ")
            append("Sabse zyada: $top. ")
            append("Sabse bada ek payment ${rupees(biggest.amount)} — ${biggest.merchant}.")
            if (got > 0) append(" Aaya: ${rupees(got)}.")
        }
    }
}
