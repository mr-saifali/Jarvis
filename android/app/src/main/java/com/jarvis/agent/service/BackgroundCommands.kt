package com.jarvis.agent.service

import android.content.Context

/** Chat/voice commands for Marcus ka Background Autopilot aur uske modules. */
object BackgroundCommands {
    private val watchRx = Regex("""^(?:watch|watchlist add|background watch)\s+(https?://\S+)$""", RegexOption.IGNORE_CASE)
    private val smartWatchRx = Regex(
        """^(?:price|deal|competitor)\s+watch\s+(https?://\S+)(?:\s+(.+))?$""",
        RegexOption.IGNORE_CASE
    )
    private val unwatchRx = Regex("""^(?:unwatch|watchlist (?:remove|hatao|hatana))\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val listRx = Regex("""^(?:watchlist|watch\s+list|background list|kaun se links dekh rahe ho)$""", RegexOption.IGNORE_CASE)
    private val readLaterRx = Regex("""^read\s+later\s+(https?://\S+)$""", RegexOption.IGNORE_CASE)
    private val readLaterRemoveRx = Regex("""^read\s+later\s+(?:hatao|remove|hatana)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val readLaterListRx = Regex("""^read\s+later(?:\s+list|\s+dekho)?$""", RegexOption.IGNORE_CASE)
    private val readLaterReadRx = Regex("""^read\s+later\s+padho$""", RegexOption.IGNORE_CASE)
    private val flowRx = Regex("""^background\s+flow\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val flowStatusRx = Regex("""^background\s+flow\s+status$""", RegexOption.IGNORE_CASE)
    private val logRx = Regex("""^(?:autopilot log|background log|aaj background me kya hua|background me kya hua)$""", RegexOption.IGNORE_CASE)
    private val modulesRx = Regex("""^(?:autopilot modules|background modules)$""", RegexOption.IGNORE_CASE)
    private val moduleToggleRx = Regex(
        """^(?:autopilot|background)\s+(notifications|due|digest|watchlist|goal|readlater|flow)\s+(on|off|chalu|band)\s*(?:karo|kare|kar do)?$""",
        RegexOption.IGNORE_CASE
    )
    private val dryRunRx = Regex("""^(?:autopilot\s+)?dry\s*run\s+(on|off|chalu|band)\s*(?:karo|kare|kar do)?$""", RegexOption.IGNORE_CASE)
    private val autoReplyAllowRx = Regex("""^autoreply\s+allow\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val autoReplyBlockRx = Regex("""^autoreply\s+block\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val autoReplyUnblockRx = Regex("""^autoreply\s+unblock\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val autoReplyRulesRx = Regex("""^(?:autoreply\s+rules|autoreply\s+list|auto\s*reply\s+kaise\s+chalta\s+hai)$""", RegexOption.IGNORE_CASE)
    private val autoReplyStartRx = Regex("""^autoreply\s+(?:on|chalu|start)(?:\s+(\d+)\s*(?:min|minute|minutes|minat)?)?$""", RegexOption.IGNORE_CASE)
    private val autoReplyStopRx = Regex("""^autoreply\s+(?:off|band|stop)$""", RegexOption.IGNORE_CASE)
    private val statusRx = Regex("""^(?:background status|autopilot status|background kaise chal raha hai)$""", RegexOption.IGNORE_CASE)
    private val toggleRx = Regex("""^(?:background|autopilot)\s+(on|off|chalu|band|start|stop|shuru)\s*(?:karo|kare|kar do)?$""", RegexOption.IGNORE_CASE)
    private val savePlaceRx = Regex(
        """^(?:save\s+place|yahan|yahin|here)\s+([A-Za-z][A-Za-z0-9 .'-]{1,38}?)(?:\s+(?:save\s+karo|save|location\s+save\s+karo|abhi))?$""",
        RegexOption.IGNORE_CASE
    )
    private val savePlaceCoordsRx = Regex(
        """^(?:save\s+place)\s+([A-Za-z][A-Za-z0-9 .'-]{1,38}?)\s+(-?\d{1,2}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)$""",
        RegexOption.IGNORE_CASE
    )
    private val placesRx = Regex("""^(?:saved\s+places?|mere\s+places?|places\s+dekho|meri\s+locations?)$""", RegexOption.IGNORE_CASE)
    private val memoryRx = Regex("""^(?:personal\s+memory|memory\s+stats|tum\s+mujhe\s+kitna\s+jaanti\s+ho|meri\s+memory)$""", RegexOption.IGNORE_CASE)

    suspend fun handle(context: Context, prompt: String): String? {
        val p = prompt.trim()
        // Local facts: 0 network calls, 0 Brain tokens.
        com.jarvis.agent.agentic.LocalFacts.answer(p)?.let { return it }
        watchRx.matchEntire(p)?.let { return BackgroundWatchlist.add(context, it.groupValues[1]) }
        smartWatchRx.matchEntire(p)?.let { m ->
            val mode = m.groupValues[1].lowercase()
            return BackgroundWatchlist.add(context, m.groupValues[2], mode, m.groupValues[3].orEmpty())
        }
        unwatchRx.matchEntire(p)?.let { return BackgroundWatchlist.remove(context, it.groupValues[1]) }
        if (listRx.matches(p)) return BackgroundWatchlist.list(context)

        readLaterRx.matchEntire(p)?.let { return ReadLaterQueue.add(context, it.groupValues[1]) }
        readLaterRemoveRx.matchEntire(p)?.let { return ReadLaterQueue.remove(context, it.groupValues[1]) }
        if (readLaterListRx.matches(p)) return ReadLaterQueue.list(context)
        if (readLaterReadRx.matches(p)) return ReadLaterQueue.read(context)

        if (flowStatusRx.matches(p)) return BackgroundFlows.lastStatus(context)
        flowRx.matchEntire(p)?.let { return BackgroundFlows.queue(context, it.groupValues[1]) }

        if (logRx.matches(p)) return AutopilotLog.summary(context)
        if (modulesRx.matches(p)) return AutopilotLog.modulesStatus(context)
        moduleToggleRx.matchEntire(p)?.let { m ->
            val module = m.groupValues[1].lowercase()
            val on = m.groupValues[2].lowercase() in setOf("on", "chalu")
            AutopilotLog.setModuleEnabled(context, module, on)
            return "Sir, background ka '$module' module ${if (on) "chalu" else "band"} kar diya."
        }
        dryRunRx.matchEntire(p)?.let { m ->
            val on = m.groupValues[1].lowercase() in setOf("on", "chalu")
            AutopilotLog.setDryRun(context, on)
            return if (on) {
                "Sir, dry-run chalu hai. Ab Marcus background me sirf dekhega aur log likhega, koi chat/notification/page change nahi karega."
            } else "Sir, dry-run band kar diya. Ab background kaam wapas asli me chalega."
        }
        toggleRx.matchEntire(p)?.let { m ->
            val on = m.groupValues[1].lowercase() in setOf("on", "chalu", "start", "shuru")
            BackgroundAutopilot.setEnabled(context, on)
            return if (on) {
                "Ji sir, background autopilot chalu kar diya. Ab main khud kaam karta rahunga — notifications, due follow-ups, daily plan, price/watchlist, read-later aur flows."
            } else {
                "Theek hai sir, background autopilot band kar diya. Jab bolo tab wapas chalu kar dunga."
            }
        }
        autoReplyAllowRx.matchEntire(p)?.let { m ->
            com.jarvis.agent.agentic.AutoReplyMode.allow(context, m.groupValues[1])
            return "Sir, '${m.groupValues[1].trim()}' ko auto-reply allow list me add kar diya."
        }
        autoReplyBlockRx.matchEntire(p)?.let { m ->
            com.jarvis.agent.agentic.AutoReplyMode.block(context, m.groupValues[1])
            return "Sir, '${m.groupValues[1].trim()}' ko block kar diya — isse kabhi auto-reply nahi jayega."
        }
        autoReplyUnblockRx.matchEntire(p)?.let { m ->
            com.jarvis.agent.agentic.AutoReplyMode.unblock(context, m.groupValues[1])
            return "Sir, '${m.groupValues[1].trim()}' block list se hata diya."
        }
        if (autoReplyRulesRx.matches(p)) return com.jarvis.agent.agentic.AutoReplyMode.rulesText(context)
        autoReplyStartRx.matchEntire(p)?.let { m ->
            val mins = m.groupValues[1].toIntOrNull()?.coerceIn(1, 480)
            com.jarvis.agent.agentic.AutoReplyMode.start(context, "busy", mins)
            return "Sir, WhatsApp/message auto-reply flow chalu kar diya${mins?.let { " ($it min)" } ?: ""}. Har 1:1 personal message padh kar alag human Hinglish jawab; maa/papa ko live saved place name, dost ko schedule check karke. Ads, sponsors, brands, groups aur OTP/bank/payment ko kabhi reply nahi. Sab sirf phone par."
        }
        autoReplyStopRx.matchEntire(p)?.let {
            com.jarvis.agent.agentic.AutoReplyMode.stop(context)
            return "Sir, auto-reply flow band kar diya."
        }
        savePlaceCoordsRx.matchEntire(p)?.let { m ->
            return com.jarvis.agent.agentic.OnDeviceMemory.savePlace(
                context, m.groupValues[1], m.groupValues[2].toDouble(), m.groupValues[3].toDouble()
            )
        }
        savePlaceRx.matchEntire(p)?.let { m ->
            if (!com.jarvis.agent.agentic.LocationSkill.hasPermission(context)) {
                return "Sir, live place save karne ke liye location permission chahiye: Settings → Connections → Device access → Location. " +
                    "Ya bolo \"save place ${m.groupValues[1].trim()} 25.5941,85.1376\"."
            }
            val loc = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                com.jarvis.agent.agentic.LocationSkill.current(context)
            }
            return if (loc == null) {
                "Sir, abhi GPS/location fix nahi mil paya. Thodi der me dobara bolo ya coordinates ke saath save karo."
            } else com.jarvis.agent.agentic.OnDeviceMemory.savePlace(
                context, m.groupValues[1].trim(), loc.latitude, loc.longitude
            )
        }
        if (placesRx.matches(p)) return com.jarvis.agent.agentic.OnDeviceMemory.placesText(context)
        if (memoryRx.matches(p)) return com.jarvis.agent.agentic.OnDeviceMemory.summary(context)
        com.jarvis.agent.agentic.OnDeviceMemory.observeFounderCommand(context, p)?.let { return it }
        if (statusRx.matches(p)) {
            val on = BackgroundAutopilot.enabled(context)
            val links = runCatching {
                org.json.JSONArray(context.getSharedPreferences("marcus_background_watchlist", Context.MODE_PRIVATE).getString("urls", "[]"))
            }.getOrDefault(org.json.JSONArray()).length()
            return if (on) {
                "Sir, background autopilot chal raha hai: $links HTTPS links par nazar, notifications auto-save, due yaad, subah plan, shaam review, read-later aur background flows. " +
                    AutopilotLog.modulesStatus(context) + " Quiet hours 22:00–07:00 me chup rehta hoon."
            } else "Sir, background autopilot band hai. 'background on' bolo to wapas shuru kar dunga."
        }
        com.jarvis.agent.agentic.GithubLogic.statusRx.matchEntire(p)?.let { return com.jarvis.agent.agentic.GithubAgent.status(context) }
        com.jarvis.agent.agentic.GithubLogic.prsRx.matchEntire(p)?.let { return com.jarvis.agent.agentic.GithubAgent.prs(context) }
        com.jarvis.agent.agentic.GithubLogic.mergeRx.matchEntire(p)?.let { m ->
            return com.jarvis.agent.agentic.GithubAgent.merge(context, m.groupValues[1].toInt())
        }
        com.jarvis.agent.agentic.GithubLogic.featureRx.matchEntire(p)?.let { m ->
            return com.jarvis.agent.agentic.GithubAgent.feature(context, m.groupValues[1])
        }
        if (Regex("""^(?:cloud\s+)?(?:deck|cloud\s+cards?|cloud\s+elements?)(?:\s+(?:list|dekho))?$""", RegexOption.IGNORE_CASE).matches(p)) {
            val cached = com.jarvis.agent.agentic.CloudDeckStore.cache(context)
            return if (cached.isEmpty()) com.jarvis.agent.agentic.CloudDeckSync.refresh(context)
            else com.jarvis.agent.agentic.CloudDeckLogic.summary(cached, System.currentTimeMillis())
        }
        Regex("""^(?:cloud\s+)?(?:deck|cloud\s+card)\s+(?:add|jodo|jod\s+do)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(p)?.let { m ->
            val card = com.jarvis.agent.agentic.CloudDeckLogic.parseAdd(m.groupValues[1])
                ?: return "Format: 'deck add <title> /api/founder/board' (sirf allow-listed endpoints)."
            val msg = com.jarvis.agent.agentic.CloudDeckStore.add(context, card)
            return "$msg ${com.jarvis.agent.agentic.CloudDeckSync.refresh(context, card.id)}"
        }
        Regex("""^(?:cloud\s+)?(?:deck|cloud\s+card)\s+(?:remove|hatao)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(p)?.let { m ->
            return com.jarvis.agent.agentic.CloudDeckStore.remove(context, m.groupValues[1])
        }
        Regex("""^(?:cloud\s+)?(?:deck|cloud\s+card)\s+refresh(?:\s+(.+))?$""", RegexOption.IGNORE_CASE).matchEntire(p)?.let { m ->
            return com.jarvis.agent.agentic.CloudDeckSync.refresh(context, m.groupValues[1].orEmpty())
        }
        com.jarvis.agent.browser.MultiWindowLogic.parseVoice(p)?.let { cmd ->
            com.jarvis.agent.browser.MultiScreenBridge.dispatch(context, cmd)
            val receipt = when (cmd) {
                is com.jarvis.agent.browser.MultiWindowLogic.Command.AddApp ->
                    "${cmd.app} app tile jod raha hoon. Android dusre app ki live screen is window ke andar embed nahi kar deta — tile se 'Kholun' ya '${cmd.app} kholo' se asli app khulegi."
                is com.jarvis.agent.browser.MultiWindowLogic.Command.AddWeb ->
                    "Naya browser screen khol raha hoon: ${cmd.url.take(80)}. Expand/Shrink/Grid tap se control karo, ya bolo 'multi screen'."
                is com.jarvis.agent.browser.MultiWindowLogic.Command.OpenGrid ->
                    "Multi-screen workspace khul raha hai — 6 tak live browser screens ek saath, expand/shrink/switch aapke control me."
                else -> "Multi-screen command chal raha hai."
            }
            return receipt
        }
        com.jarvis.agent.browser.BrowserCommands.handle(context, p)?.let { return it }
        com.jarvis.agent.agentic.ExecutionEngine.handle(context, p)?.let { return it }
        com.jarvis.agent.agentic.LearningEngine.handle(context, p)?.let { return it }
        com.jarvis.agent.agentic.DecisionJournal.handle(context, p)?.let { return it }
        com.jarvis.agent.agentic.ProjectRooms.handle(context, p)?.let { return it }
        return null
    }
}
