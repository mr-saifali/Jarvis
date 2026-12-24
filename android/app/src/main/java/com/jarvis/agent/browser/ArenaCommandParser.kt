package com.jarvis.agent.browser

/** Pure Hinglish parser for Jarvis → Arena AI commands (unit-testable on JVM). */
object ArenaCommandParser {

    private val arenaWord = Regex("(?i)\\barena(?:\\s+ai)?\\b")
    private val statusWord = Regex(
        "(?i)\\b(status|kaise|kaisa|kya\\s+hua|kya\\s+hogaya|jawab|reply|result|chal\\s+raha|" +
            " chal\\s+rhi|complete|check\\s+karo|btao|batado|bata\\s+do|abhi)\\b"
    )
    private val promptMarkers = listOf(
        Regex("(?i)^\\s*(?:hey\\s+)?(?:jarvis|marcus)?\\s*arena(?:\\s+ai)?\\s+ko\\s+(?:ye\\s+|yahi\\s+)?(?:prompt|command|comand|message|msg|text)\\s+(?:do|de|bhejo|bhej\\s+do|send)\\s*[:\\-–]?\\s*(.+)$"),
        Regex("(?i)^\\s*(?:hey\\s+)?(?:jarvis|marcus)?\\s*arena(?:\\s+ai)?\\s+ko\\s+(?:bolo|batao|bhejo|bhej\\s+do|send|poochho|puchho|ask)\\s*[:\\-–]?\\s*(.+)$"),
        Regex("(?i)^\\s*(?:hey\\s+)?(?:jarvis|marcus)?\\s*(?:ye\\s+|yahi\\s+)?(?:prompt|command|comand|message|msg)\\s+arena(?:\\s+ai)?\\s+ko\\s+(?:do|de|bhejo|bhej\\s+do|send)\\s*[:\\-–]?\\s*(.+)$"),
        Regex("(?i)^\\s*(?:hey\\s+)?(?:jarvis|marcus)?\\s*send\\s+(?:this\\s+)?(?:prompt\\s+)?to\\s+arena(?:\\s+ai)?\\s*[:\\-–]?\\s*(.+)$"),
        Regex("(?i)^\\s*(?:hey\\s+)?(?:jarvis|marcus)?\\s*arena(?:\\s+ai)?\\s+se\\s+(?:poochho|puchho|ask)\\s*[:\\-–]?\\s*(.+)$")
    )
    private val trailingWrapper = Regex("(?i)\\s*(?:arena(?:\\s+ai)?\\s+ko\\s+(?:bhej\\s+do|bhejo|do|de|send)?|bhej\\s+do)\\s*[.!?]*$")

    /** Returns the prompt to deliver to Arena, or null if this is not a submit command. */
    fun submitPrompt(input: String): String? {
        val text = input.trim()
        if (!arenaWord.containsMatchIn(text)) return null
        for (marker in promptMarkers) {
            val match = marker.matchEntire(text) ?: continue
            val prompt = match.groupValues.getOrNull(1).orEmpty().trim()
                .replace(trailingWrapper, "").trim()
            if (prompt.length >= 2) return prompt.take(4_000)
        }
        return null
    }

    /** True for "Arena ka status btao" / "abhi btao Arena kaisa kaam kar raha hai". */
    fun isStatusQuery(input: String): Boolean {
        val text = input.trim()
        if (!arenaWord.containsMatchIn(text)) return false
        if (submitPrompt(text) != null) return false
        return statusWord.containsMatchIn(text)
    }
}
