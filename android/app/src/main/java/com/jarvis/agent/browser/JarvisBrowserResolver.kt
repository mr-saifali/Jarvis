package com.jarvis.agent.browser

import java.net.URLEncoder

/**
 * Pure, on-device resolver for the Jarvis personal browser.
 *
 * Turns spoken/typed Hinglish ("browser me YouTube pe cricket dikhao",
 * "Wikipedia pe Einstein dhundo", "example.com") into a safe HTTPS URL so the
 * browser works even when the phone is unpaired or the Brain is unreachable.
 */
object JarvisBrowserResolver {

    const val HOME_URL = "https://www.google.com"

    private val knownSites = listOf(
        "youtube" to "https://www.youtube.com",
        "gmail" to "https://mail.google.com",
        "google drive" to "https://drive.google.com",
        "google docs" to "https://docs.google.com",
        "google maps" to "https://maps.google.com",
        "google translate" to "https://translate.google.com",
        "google classroom" to "https://classroom.google.com",
        "google news" to "https://news.google.com",
        "wikipedia" to "https://en.wikipedia.org",
        "spotify" to "https://open.spotify.com",
        "github" to "https://github.com",
        "notion" to "https://www.notion.so",
        "whatsapp" to "https://web.whatsapp.com",
        "telegram" to "https://web.telegram.org",
        "instagram" to "https://www.instagram.com",
        "facebook" to "https://www.facebook.com",
        "x.com" to "https://x.com",
        "twitter" to "https://x.com",
        "reddit" to "https://www.reddit.com",
        "amazon" to "https://www.amazon.in",
        "flipkart" to "https://www.flipkart.com",
        "irctc" to "https://www.irctc.co.in",
        "khan academy" to "https://www.khanacademy.org",
        "ncert" to "https://ncert.nic.in",
        "chatgpt" to "https://chat.openai.com",
        "gemini" to "https://gemini.google.com",
        "claude" to "https://claude.ai",
        "perplexity" to "https://www.perplexity.ai",
        "arena" to "https://arena.ai",
        "arena ai" to "https://arena.ai"
    )

    private val siteSearchEngines = listOf(
        Regex("(?:youtube|\\byt\\b)", RegexOption.IGNORE_CASE) to "https://www.youtube.com/results?search_query=%s",
        Regex("wikipedia|\\bwiki\\b", RegexOption.IGNORE_CASE) to "https://en.wikipedia.org/wiki/Special:Search?search=%s",
        Regex("google|search|dhund|khoj", RegexOption.IGNORE_CASE) to "https://www.google.com/search?q=%s",
        Regex("maps|navigation|map", RegexOption.IGNORE_CASE) to "https://www.google.com/maps/search/?api=1&query=%s",
        Regex("news|khabar|samachar", RegexOption.IGNORE_CASE) to "https://news.google.com/search?q=%s",
        Regex("amazon", RegexOption.IGNORE_CASE) to "https://www.amazon.in/s?k=%s",
        Regex("flipkart", RegexOption.IGNORE_CASE) to "https://www.flipkart.com/search?q=%s"
    )

    private val chromeWords = Regex(
        "(?i)^\\s*(?:hey\\s+)?(?:jarvis|marcus)?\\s*(?:me|mein|pe|par|in|se|ko)?\\s*" +
            "(?:browser|web\\s*browser|internet|web)\\s*(?:me|mein|pe|par|in|ko|se)?\\s*"
    )
    private val browserIntent = Regex("(?i)\\b(?:browser|web\\s*browser|internet)\\b")
    private val openVerb = Regex("(?i)\\b(?:kholo|khol|open|launch|chalu|start|dikhao|dekho|show|search|dhundo|dhoondho|khojo)\\b")
    private val browserPrefix = Regex("(?i)^\\s*(?:hey\\s+)?(?:jarvis|marcus)?\\s*browser\\b")
    private val trailingVerb = Regex(
        "(?i)(?:^|\\s+)(?:kholo|khol|open|launch|chalu|karo|kar|do|dikhao|dekho|dhundo|dhoondho|search\\s*karo|search)\\s*[.!?]*$"
    )
    private val leadingVerb = Regex("(?i)^\\s*(?:please\\s+)?(?:open|kholo|khol|launch|go\\s+to|visit|browse\\s+to)\\s+")
    private val domainRegex = Regex(
        "(?i)^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+" +
            "(?::\\d{1,5})?(?:/[^\\s]*)?$"
    )
    private val schemeRegex = Regex("(?i)^([a-z][a-z0-9+.-]*):")
    private val siteChrome = Regex("(?i)^\\s*(?:hey\\s+)?(?:jarvis|marcus)?\\s*(?:browser\\s+)?(?:me|mein|pe|par|in|se|ko|to)?\\s*")

    /**
     * Detects a command meant for the in-app browser and returns the search/text
     * to load ("" means "just open the browser"). Non-browser prompts return null.
     */
    private val backgroundHint = Regex("""\b(background|chupke|bina screen|screen free|hidden)\b""", RegexOption.IGNORE_CASE)

    fun browserCommand(prompt: String): String? {
        val text = prompt.trim()
        if (!browserIntent.containsMatchIn(text)) return null
        if (!openVerb.containsMatchIn(text) && !browserPrefix.containsMatchIn(text)) return null
        val rest = chromeWords.replaceFirst(text, "").trim()
        return trailingVerb.replace(rest, "").trim()
    }

    /** Background browser tasks go to the agent loop instead of taking over the screen. */
    fun isBackgroundBrowserCommand(prompt: String): Boolean =
        browserCommand(prompt) != null && backgroundHint.containsMatchIn(prompt)

    /** Converts a URL, domain or Hinglish request into a safe HTTPS URL. */
    fun resolve(input: String): String {
        var text = input.trim().replace('\u00A0', ' ')
        if (text.isEmpty()) return HOME_URL
        text = leadingVerb.replace(text, "").trim()
        if (text.isEmpty()) return HOME_URL

        val scheme = schemeRegex.find(text)?.groupValues?.get(1)?.lowercase()
        if (scheme != null) {
            if (scheme == "https") return text
            // Upgrade plain http (cleartext is disabled in the app) and never
            // allow javascript:, file:, data:, intent: or other dangerous schemes.
            if (scheme == "http") return "https://" + text.substringAfter("://")
            return search(text)
        }

        if (domainRegex.matches(text)) return "https://$text"

        // Site-specific search: "YouTube pe cricket dikhao" / "Wikipedia pe Einstein".
        val onSite = Regex("(?i)^(.+?)\\s+(?:pe|par|on|in)\\s+(.+)$").matchEntire(text)
        if (onSite != null) {
            val site = onSite.groupValues[1].trim()
            val query = trailingVerb.replace(onSite.groupValues[2].trim(), "").trim()
            if (query.isNotEmpty()) {
                for ((pattern, template) in siteSearchEngines) {
                    if (pattern.containsMatchIn(site)) {
                        return template.format(encode(query))
                    }
                }
                val home = knownSite(site)
                if (home != null) return "$home/search?q=${encode(query)}"
            }
        }

        for ((pattern, template) in siteSearchEngines) {
            if (pattern.containsMatchIn(text)) {
                val query = pattern.replace(text, "")
                    .replace(trailingVerb, "")
                    .replace(siteChrome, "")
                    .trimStart(',', ':', '-', '—', ' ')
                    .replace(Regex("(?i)^(?:pe|par|on|me)\\s+"), "")
                    .trim()
                if (query.isNotEmpty()) return template.format(encode(query))
            }
        }

        val home = knownSite(text.replace(trailingVerb, "").trim())
        if (home != null) return home

        return search(text.replace(trailingVerb, "").replace(siteChrome, "").trim().ifEmpty { text })
    }

    /** True for an explicit URL/domain; natural-language queries can use Brain resolution. */
    fun isUrlLike(input: String): Boolean {
        val text = input.trim()
        if (text.isEmpty()) return true
        if (text.startsWith("https://") || text.startsWith("http://") || domainRegex.matches(text)) return true
        val rest = leadingVerb.replace(text, "").trim()
        return rest.startsWith("https://") || rest.startsWith("http://") || domainRegex.matches(rest)
    }

    /** Short host shown in the address bar. */
    fun displayHost(url: String): String = runCatching {
        val raw = url.substringAfter("://").substringBefore('/').substringBefore('?')
        raw.removePrefix("www.").ifBlank { url }
    }.getOrDefault(url)

    private fun knownSite(text: String): String? {
        val lower = siteChrome.replaceFirst(text.replace(trailingVerb, "").trim().lowercase(), "")
            .removePrefix("www.").trim()
        return knownSites.firstOrNull { (name, url) ->
            lower == name || lower == "$name.com" || lower.startsWith("$name.")
        }?.second
    }

    private fun search(query: String): String = "https://www.google.com/search?q=${encode(query)}"

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
}
