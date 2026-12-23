package com.jarvis.agent.service.island

/**
 * One place that knows how "Hey Marcus" can arrive as text.
 *
 * The platform recogniser is not consistent: on an English model it returns
 * "Hey Marcus" or "Hey Markus", while on a Hindi model (the Hinglish default
 * on this phone) the very same words come back in Devanagari as "हे मार्कस".
 * The old English-only regex could never match that, so the wake word looked
 * dead: the listener kept restarting (beeping) and nothing ever opened.
 *
 * Everything that needs the wake word — partial results, final results, the
 * chat path and phrase stripping — must go through this object so the spellings
 * can never drift apart again.
 */
object WakePhrase {

    /** Words that mean "Marcus" once the recogniser is done mangling it. */
    private val tokens = setOf(
        "marcus", "markus", "marcos", "markas", "markes", "marcuss", "markous",
        "marques", "marquez", "markis", "marcas", "mercus", "maarkus", "marcous",
        // The same name in Devanagari, as Hindi recognition returns it.
        "मार्कस", "मार्कुस", "मार्कोस", "मार्किस", "मारकस", "मर्कस", "मार्क्स"
    )

    /** Filler people put in front of the name. */
    private val leadTokens = setOf(
        "hey", "hay", "hai", "hi", "hii", "hello", "ok", "okay", "o", "aey", "are", "arre",
        "हे", "हाय", "हैलो", "ओ", "अरे", "अर्रे"
    )

    /** Words that turn the name into the object of a sentence ("मार्कस को"). */
    private val objectMarkers = setOf(
        "ko", "ka", "ki", "ke", "se", "ne", "को", "का", "की", "के", "से", "ने"
    )

    private val wordRegex = Regex("[\\p{L}\\p{M}]+")

    private data class Word(val text: String, val start: Int, val endExclusive: Int)

    private fun words(text: String): List<Word> =
        wordRegex.findAll(text)
            .map { Word(it.value.lowercase(), it.range.first, it.range.last + 1) }
            .toList()

    /**
     * Start/end of the phrase in [text], or null when the name is used as a
     * normal word ("मार्कस को call karo") instead of a wake-up.
     */
    private fun hit(text: String): IntRange? {
        val words = words(text)
        for ((index, word) in words.withIndex()) {
            if (word.text !in tokens) continue
            // Only the beginning of the sentence counts: everything before the
            // name has to be filler ("hey", "ओ", "ok"). That keeps a command
            // that merely mentions Marcus from opening the nudge.
            val leading = words.take(index).all { it.text in leadTokens }
            if (!leading) continue
            // "मार्कस को call karo" is a command about Marcus, not an address to him.
            val next = words.getOrNull(index + 1)?.text
            if (next != null && next in objectMarkers) continue
            val start = words.getOrNull(index - 1)?.start ?: word.start
            return start until word.endExclusive
        }
        return null
    }

    /** True when [text] holds a wake phrase at the start of the sentence. */
    fun contains(text: String): Boolean = hit(text) != null

    /** "suno" / "सुनो" is part of the greeting, not part of the command. */
    private val sunoRegex = Regex("^(?i:suno|सुनो)\\b\\s*[,;:—-]?\\s*")

    /** Everything after the phrase, trimmed; blank when nothing follows. */
    fun after(text: String): String {
        val range = hit(text) ?: return text.trim()
        val rest = text.substring(range.last + 1).trim().trimStart(',', ';', ':', '-', '—', '।', '.', ' ')
        return rest.replaceFirst(sunoRegex, "").trim()
    }

    /** [text] with the phrase removed; unchanged when there is no phrase. */
    fun stripLeading(text: String): String {
        if (hit(text) == null) return text
        return after(text)
    }

    /** "Hey Marcus" and nothing else — the nudge case, no command attached. */
    fun isPhraseOnly(text: String): Boolean = contains(text) && after(text).isBlank()
}
