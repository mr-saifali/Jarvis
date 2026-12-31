package com.jarvis.agent.browser

/**
 * Deterministic multi-site research → structured brief → short draft.
 * Runs entirely on-device (0 Brain tokens); the resulting brief can be read by
 * Saif or handed to the Harness only when he explicitly asks for deeper reasoning.
 */
object BrowserResearch {
    data class Page(val url: String, val title: String, val text: String, val headings: List<String> = emptyList())

    data class Brief(
        val goal: String,
        val sources: List<String>,
        val findings: List<String>,
        val openQuestions: List<String>,
        val draft: String,
        val at: Long
    )

    private val stopWords = setOf(
        "the", "and", "for", "with", "from", "that", "this", "what", "how", "best", "vs", "into",
        "ka", "ki", "ke", "ko", "me", "mein", "par", "hai", "hain", "kya", "aur", "mera", "mere",
        "karo", "batao", "dikhao", "about", "latest", "price", "prices"
    )

    fun keywords(goal: String): List<String> =
        Regex("""[\p{L}\d]+""").findAll(goal.lowercase())
            .map { it.value }
            .filter { it.length >= 3 && it !in stopWords }
            .toList()
            .distinct()
            .take(10)

    fun score(line: String, keywords: List<String>): Int {
        val lower = line.lowercase()
        return keywords.count { lower.contains(it) } + if (line.length in 40..180) 1 else 0
    }

    fun brief(goal: String, pages: List<Page>, now: Long = System.currentTimeMillis()): Brief {
        val cleanGoal = goal.trim().ifBlank { "Research" }
        val kw = keywords(cleanGoal)
        val seen = HashSet<String>()
        val findings = mutableListOf<String>()
        for (p in pages) {
            val host = runCatching { java.net.URI(p.url).host }.getOrDefault(p.url)
            val lines = (p.text.lines() + p.headings)
                .map { it.trim().replace(Regex("""\s+"""), " ") }
                .filter { it.length in 24..260 && seen.add(it.lowercase().take(140)) }
            val ranked = lines.map { it to score(it, kw) }.sortedByDescending { it.second }.take(3)
            ranked.forEach { (line, s) ->
                if (s > 0 || findings.size < 2) findings.add("[$host] ${line.take(220)}")
            }
        }
        val sources = pages.map { "${it.title.take(80)} — ${it.url}" }.distinct().take(8)
        val top = findings.take(9)
        val open = mutableListOf<String>()
        if (kw.isNotEmpty()) open.add("Cross-check latest figures for: ${kw.take(3).joinToString(", ")}")
        if (pages.size < 2) open.add("Sirf ${pages.size} source khula — comparison ke liye kam se kam 2 sites chahiye.")
        if (top.isEmpty()) open.add("Koi padhne layak text nahi mila; page login ya JS-rendered ho sakta hai.")
        return Brief(cleanGoal, sources, top, open, render(cleanGoal, sources, top, open), now)
    }

    fun render(goal: String, sources: List<String>, findings: List<String>, open: List<String>): String =
        buildString {
            append("Research brief: $goal\n")
            append("Sources (${sources.size}):\n")
            sources.forEach { append("- $it\n") }
            append("Findings (${findings.size}):\n")
            findings.forEach { append("- $it\n") }
            if (open.isNotEmpty()) {
                append("Open checks:\n")
                open.forEach { append("- $it\n") }
            }
            append("Draft: ${findings.take(3).joinToString(" ").take(600)}")
        }
}
