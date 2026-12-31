package com.jarvis.agent.agentic

/**
 * Saif-specific craft rubric: "how it works" + "how it looks, feels and affects
 * people" + "evidence vs assumption". Reviews only — never edits or claims a
 * gap is closed without a real receipt.
 */
object CraftReview {
    data class Finding(val lens: String, val note: String)

    fun review(text: String): List<Finding> {
        val clean = text.trim()
        if (clean.isBlank()) return listOf(Finding("input", "Kuch likho ya code/design note do, tab check karunga."))
        val lower = clean.lowercase()
        val out = mutableListOf<Finding>()
        if (Regex("""\b(?:done|complete|finished|ho gaya|ready)\b""").containsMatchIn(lower) &&
            !Regex("""\b(?:test|verified|receipt|deployed|checked|proof)\b""").containsMatchIn(lower)) {
            out.add(Finding("works / evidence", "'Done' likha hai par verify ka proof nahi dikha. Kaunsa real test ya receipt batata hai ki kaam chala?"))
        }
        if (!Regex("""\b(?:ui|ux|design|layout|color|font|feel|user|customer|restaurant|screen|responsive)\b""").containsMatchIn(lower)) {
            out.add(Finding("looks & feels", "User ko ye kaise dikhega/mehsoos hoga? Ek concrete visual ya interaction detail likho."))
        }
        if (!Regex("""\b(?:user|customer|impact|problem|benefit|pain|outcome|restaurant)\b""").containsMatchIn(lower)) {
            out.add(Finding("user impact", "Isse asli user (jaise Diemenu ka restaurant staff/customer) ka kaunsa problem actually solve hota hai?"))
        }
        if (!Regex("""\b(?:data|metric|evidence|observed|interview|test|measured|source)\b""").containsMatchIn(lower)) {
            out.add(Finding("evidence vs assumption", "Ye fact hai ya andaza? Jo verify kiya hai aur jo guess hai, alag likho."))
        }
        if (out.isEmpty()) out.add(Finding("craft pass", "Teeno lens (works, looks/feels, user impact) aur evidence present hain. Agla chhota real step kya hai?"))
        return out
    }

    fun format(text: String): String =
        "Sir, craft review (main sirf check karta hoon, khud nahi badalta):\n" +
            review(text).joinToString("\n") { "• ${it.lens}: ${it.note}" }
}
