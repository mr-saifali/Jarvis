package com.jarvis.agent.service

import android.content.Context

/** Chat commands for Marcus ka background autopilot aur HTTPS watchlist. */
object BackgroundCommands {
    private val watchRx = Regex("""^(?:watch|watchlist add|background watch)\s+(https?://\S+)$""", RegexOption.IGNORE_CASE)
    private val unwatchRx = Regex("""^(?:unwatch|watchlist (?:remove|hatao|hatana))\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val listRx = Regex("""^(?:watchlist|watch\s+list|background list|kaun se links dekh rahe ho)$""", RegexOption.IGNORE_CASE)
    private val statusRx = Regex("""^(?:background status|autopilot status|background kaise chal raha hai)$""", RegexOption.IGNORE_CASE)
    private val toggleRx = Regex("""^(?:background|autopilot)\s+(on|off|chalu|band|start|stop|shuru)\s*(?:karo|kare|kar do)?$""", RegexOption.IGNORE_CASE)

    fun handle(context: Context, prompt: String): String? {
        val p = prompt.trim()
        watchRx.matchEntire(p)?.let { return BackgroundWatchlist.add(context, it.groupValues[1]) }
        unwatchRx.matchEntire(p)?.let { return BackgroundWatchlist.remove(context, it.groupValues[1]) }
        if (listRx.matches(p)) return BackgroundWatchlist.list(context)
        toggleRx.matchEntire(p)?.let { m ->
            val on = m.groupValues[1].lowercase() in setOf("on", "chalu", "start", "shuru")
            BackgroundAutopilot.setEnabled(context, on)
            return if (on) {
                "Ji sir, background autopilot chalu kar diya. Ab main khud kaam karta rahunga — notifications, due follow-ups, daily plan aur watchlist sambhal lunga."
            } else {
                "Theek hai sir, background autopilot band kar diya. Jab bolo tab wapas chalu kar dunga."
            }
        }
        if (statusRx.matches(p)) {
            val on = BackgroundAutopilot.enabled(context)
            val links = runCatching { org.json.JSONArray(context.getSharedPreferences("marcus_background_watchlist", Context.MODE_PRIVATE).getString("urls", "[]")) }
                .getOrDefault(org.json.JSONArray()).length()
            return if (on) {
                "Sir, background autopilot chal raha hai: notifications se auto-save, due follow-up yaad, subah 9 baje plan, shaam 7 baje review aur $links HTTPS links par nazar. Quiet hours 22:00–07:00 me chup rehta hoon."
            } else "Sir, background autopilot band hai. 'background on' bolo to wapas shuru kar dunga."
        }
        return null
    }
}
