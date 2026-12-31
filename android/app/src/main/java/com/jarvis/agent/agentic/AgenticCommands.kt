package com.jarvis.agent.agentic

import android.content.Context
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.service.MarcusAccessibilityService

/**
 * New capabilities routed before the Brain chat:
 *  - Location: "main kahan hoon", "location share link", "nearby petrol pump"
 *  - Gmail: "unread mails padho", "Rahul ke mail", "mail bhejo …"
 *  - Screen agent: "screen pe … karo", "agent: …", "phone pe khud … karo"
 *  - Web agent: "web pe … karo", "website pe …", "online … book/fill/search karke"
 * Returns null when the input is not one of these.
 */
class AgenticCommands(context: Context) {
    private val app = context.applicationContext
    private val api by lazy { MarcusApiClient(MarcusConfig(app)) }

    data class Reply(val text: String, val ok: Boolean = true)

    private val whereAmI = Regex("""\b(main|mai|me|hum)\s+(kaha|kahan|kidhar)\s+(hoon|hu|hun|hai|hain)\b|\bwhere\s+am\s+i\b|\bmy\s+(current\s+)?location\b|\b(meri|mera)\s+location\b|\bcurrent\s+location\b""", RegexOption.IGNORE_CASE)
    private val shareLoc = Regex("""\b(location|loc)\b.*\b(link|share|bhejo|copy)\b|\b(share|send)\s+(my\s+)?location\b""", RegexOption.IGNORE_CASE)
    private val nearby = Regex("""^(?:find\s+|show\s+)?(?:nearby|near\s+me|paas\s+(?:me|mein)|aas\s*paas)\s+(.+)$|^(.+?)\s+(?:nearby|near\s+me|paas\s+(?:me|mein|wala|wali)|aas\s*paas)(?:\s+(?:dikhao|batao|btao|kaha\s+hai|kahan\s+hai|show|find))?$""", RegexOption.IGNORE_CASE)

    private val mailRead = Regex("""\b(unread|new|naye|latest|aaj\s+ke|recent)?\s*(e-?mails?|mails?|gmail|inbox)\b.*\b(padho|padh|read|check|dikhao|batao|btao|summari[sz]e|kya\s+hai|aaye)\b|\b(check|read)\s+(my\s+)?(e-?mails?|mails?|gmail|inbox)\b""", RegexOption.IGNORE_CASE)
    private val mailFrom = Regex("""\b(?:from|se|ke|ka|ki)\s+([\p{L}\d .@_-]{2,40}?)\s+(?:ke\s+|ka\s+|ki\s+)?(?:e-?mails?|mails?)\b|(?:e-?mails?|mails?)\s+from\s+([\p{L}\d .@_-]{2,40})""", RegexOption.IGNORE_CASE)
    private val mailSend = Regex("""\b(mail|e-?mail|gmail)\b.*\b(bhejo|bhej\s+do|send|likho|write)\b|\b(send|write)\s+(an?\s+)?(e-?mail|mail)\b""", RegexOption.IGNORE_CASE)

    private val screenAgent = Regex("""^(?:agent[:,]?\s+|screen\s+(?:pe|par|agent)[:,]?\s+|phone\s+(?:pe|par)\s+khud\s+|khud\s+se\s+|automatically\s+|do\s+it\s+for\s+me[:,]?\s+)(.+)$""", RegexOption.IGNORE_CASE)
    private val webAgent = Regex("""^(?:web\s+(?:pe|par|agent|task)[:,]?\s+|website\s+(?:pe|par)\s+|online\s+(?:jaake|ja\s+ke|jakar)\s+|browser\s+(?:me|mein)\s+(?:khud\s+)?)(.+)$""", RegexOption.IGNORE_CASE)
    private val siteIn = Regex("""\b((?:https?://)?(?:[a-z0-9-]+\.)+(?:com|in|org|net|co\.in|io|app|dev|ai|gov\.in)(?:/\S*)?)""", RegexOption.IGNORE_CASE)

    private val recallAsk = Regex("""^(?:recall|yaad\s+(?:karo|kar|dilao)|remember)[:,]?\s+(.+)$|\b(maine|mene|i)\b.*\b(dekha|dekhi|dekhe|padha|padhi|saw|seen|read)\b.*\b(tha|thi|the|kya|kaunsa|kaunsi|kahan|kab)?""", RegexOption.IGNORE_CASE)
    private val explainScreen = Regex("""\b(ye|yeh|is|iss|this|meri|current)\s+(screen|page|chat|article|post)\b.*\b(samjhao|samjha|explain|summary|summari[sz]e|kya\s+hai|kya\s+likha|matlab|translate|reply\s+suggest|jawab\s+kya\s+du)\b|^(?:screen|page)\s+(?:samjhao|explain|summary)""", RegexOption.IGNORE_CASE)
    private val readScreen = Regex("""\b(ye|yeh|is|iss|this)?\s*(screen|page|message|article)\b.*\b(padh\s*(?:ke|kar)?\s*sunao|read\s+(?:it\s+)?(?:out|aloud)|bol\s*ke\s*sunao|padho)\b""", RegexOption.IGNORE_CASE)
    private val usageAsk = Regex("""\b(screen\s*time|phone\s+(?:kitna|kitni\s+der)|kitna\s+(?:phone|time)|sabse\s+zyada\s+(?:kaunsa|kaun\s+sa)\s+app|app\s+usage|usage\s+report|kitni\s+der\s+(?:chalaya|use\s+kiya)|kitna\s+chalaya)\b""", RegexOption.IGNORE_CASE)

    private val autoOn = Regex("""\b(driving|drive|busy|meeting|sleep|sone|gym|auto[\s-]?reply)\s*(mode)?\s*(on|chalu|start|shuru|laga\s*do|kar\s*do|enable)\b|\b(main|mai)\s+(drive\s+kar\s+raha|so\s+raha|meeting\s+me|gym\s+me|busy)\b.*\b(reply|jawab)\b""", RegexOption.IGNORE_CASE)
    private val autoOff = Regex("""\b(driving|drive|busy|meeting|sleep|gym|auto[\s-]?reply)\s*(mode)?\s*(off|band|stop|hatao|disable)\b|\bwapas\s+aa\s+gaya\b""", RegexOption.IGNORE_CASE)
    private val forMinutes = Regex("""(\d+)\s*(min(?:ute)?s?|ghante?|ghanta|hours?|hrs?)""", RegexOption.IGNORE_CASE)
    private val expenseAsk = Regex("""\b(kharch[ae]?|kharcha|expense|expenses|spend|spent|spending|paise\s+(?:kahan|kaha|kitne)\s+(?:gaye|udaye|lage))\b""", RegexOption.IGNORE_CASE)
    private val healthAsk = Regex("""\b(phone|mobile|device)\s+(?:ki\s+)?(health|halat|haalat|checkup|check\s*up|garam|heat)\b|\b(battery|storage|ram)\s+(kitni|kitna|status|health|check|batao|btao)\b|\bphone\s+slow\b""", RegexOption.IGNORE_CASE)
    private val schedList = Regex("""\b(scheduled|schedule)\s+(messages?|msgs?)\s*(dikhao|batao|list|kya|kaun)?\b""", RegexOption.IGNORE_CASE)
    private val schedCancel = Regex("""\b(scheduled|schedule)\s+(messages?|msgs?)?\s*(cancel|hatao|band|delete)\b""", RegexOption.IGNORE_CASE)

    suspend fun handle(prompt: String, language: String): Reply? {
        val p = prompt.trim().trimEnd('?', '.', '!')
        if (autoOff.containsMatchIn(p) && AutoReplyMode.isActive(app)) return autoReplyOff()
        if (autoOn.containsMatchIn(p)) return autoReplyOn(p)
        if (schedCancel.containsMatchIn(p)) return Reply("${ScheduledMessages.cancelAll(app)} scheduled message cancel kar diye.")
        if (schedList.containsMatchIn(p)) return Reply(ScheduledMessages.pendingSummary(app))
        if (ScheduledMessages.looksLikeSchedule(p)) scheduleMessage(p)?.let { return it }
        if (healthAsk.containsMatchIn(p)) return Reply(PhoneHealth.report(app))
        if (expenseAsk.containsMatchIn(p)) {
            return if (!ExpenseTracker.enabled(app)) Reply("Kharcha tracker off hai. Settings → Connections → Kharcha tracker on karo (Notification access chahiye). Uske baad ke payments ginunga.", false)
            else Reply(ExpenseTracker.summary(app, p))
        }
        if (usageAsk.containsMatchIn(p)) return usage(p)
        if (readScreen.containsMatchIn(p)) return readAloud()
        if (explainScreen.containsMatchIn(p)) return explain(p)
        if (recallAsk.containsMatchIn(p) && ScreenRecall.enabled(app)) return recall(p)
        webAgent.find(p)?.let { return startUi(it.groupValues[1], "web", language) }
        screenAgent.find(p)?.let { return startUi(it.groupValues[1], "screen", language) }
        if (mailSend.containsMatchIn(p)) return sendMail(p)
        if (mailRead.containsMatchIn(p)) return readMail(p)
        if (shareLoc.containsMatchIn(p)) return location(share = true)
        if (whereAmI.containsMatchIn(p)) return location(share = false)
        nearby.find(p)?.let { m ->
            val what = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim()
            if (what.length in 2..40) {
                return if (LocationSkill.openNearby(app, what)) Reply("Maps me paas ke $what dikha raha hoon.")
                else Reply("Maps app nahi khula.", false)
            }
        }
        return null
    }

    private fun startUi(goalRaw: String, mode: String, language: String): Reply {
        val goal = goalRaw.trim()
        if (goal.length < 3) return Reply("Kya karna hai, thoda detail me batao.", false)
        if (MarcusAccessibilityService.instance == null) {
            return Reply("Iske liye Accessibility on karna padega: Settings → Connections → Device access → Accessibility.", false)
        }
        val url = if (mode == "web") siteIn.find(goal)?.value?.let { if (it.startsWith("http")) it.replaceFirst("http://", "https://") else "https://$it" } else null
        UiTaskAgent.start(app, goal, mode, url ?: if (mode == "web") "https://www.google.com/search?q=${android.net.Uri.encode(goal)}" else null, language)
        MarcusLogStore.append("UI agent started ($mode): $goal")
        return Reply(
            if (mode == "web") "Web agent shuru. Browser me khud kaam karunga; bhejne/pay/submit se pehle notification pe poochunga."
            else "Screen agent shuru. Har step notification me dikhega; bhejne/pay/delete se pehle Allow maangunga."
        )
    }

    private suspend fun location(share: Boolean): Reply {
        if (!LocationSkill.hasPermission(app)) {
            return Reply("Location permission nahi hai. Settings → Connections → Device access → Location allow karo.", false)
        }
        val loc = LocationSkill.current(app) ?: return Reply("Location nahi mili. Phone ka Location/GPS on hai?", false)
        val place = LocationSkill.describe(app, loc)
        val link = LocationSkill.mapsLink(loc)
        if (share) {
            val cb = app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cb.setPrimaryClip(android.content.ClipData.newPlainText("Location", link))
            return Reply("Aap $place ke paas ho. Maps link copy kar diya: $link")
        }
        return Reply("Aap abhi $place ke paas ho (±${loc.accuracy.toInt()}m). $link")
    }

    private suspend fun readMail(p: String): Reply {
        if (!GmailSkill.isConfigured(app)) return Reply("Gmail connect nahi hai. Settings → Connections → Gmail me email aur App Password daalo.", false)
        val from = mailFrom.find(p)?.let { (it.groupValues[1].ifBlank { it.groupValues[2] }).trim() }.orEmpty()
            .takeUnless { it.lowercase() in setOf("mere", "my", "aaj", "new", "naye", "unread") }.orEmpty()
        val unread = from.isEmpty() && !Regex("latest|recent|last", RegexOption.IGNORE_CASE).containsMatchIn(p)
        val mails = runCatching { GmailSkill.fetch(app, unreadOnly = unread, query = from) }
            .getOrElse { return Reply("Gmail se connect nahi ho paya: ${it.message?.take(120)}. App Password sahi hai?", false) }
        if (mails.isEmpty()) return Reply(if (unread) "Koi unread mail nahi hai." else "Aisa koi mail nahi mila.")
        val summary = runCatching { api.summarizeMail(GmailSkill.toJson(mails), p).optString("summary") }.getOrNull()
        return Reply(summary?.takeIf { it.isNotBlank() }
            ?: mails.joinToString("\n") { "• ${it.from}: ${it.subject}" })
    }

    private suspend fun sendMail(p: String): Reply {
        if (!GmailSkill.isConfigured(app)) return Reply("Gmail connect nahi hai. Settings → Connections → Gmail me email aur App Password daalo.", false)
        val draft = runCatching { api.draftMail(p).optJSONObject("draft") }.getOrNull()
            ?: return Reply("Mail draft nahi ban paya, Brain se connect check karo.", false)
        val to = draft.optString("to").trim()
        val email = Regex("""[\w.+-]+@[\w-]+\.[\w.]+""").find(to)?.value
            ?: Regex("""[\w.+-]+@[\w-]+\.[\w.]+""").find(p)?.value
            ?: return Reply("\"$to\" ka email address bolo, jaise rahul@gmail.com, tab bhej dunga.", false)
        val subject = draft.optString("subject")
        val body = draft.optString("body")
        val ok = AgentApprovals.ask(app, "Send this email?", "To: $email\nSubject: $subject\n\n${body.take(600)}")
        if (!ok) return Reply("Mail nahi bheja.")
        return runCatching { GmailSkill.send(app, email, subject, body) }
            .fold({ Reply("Mail $email ko bhej diya: \"$subject\".") }, { Reply("Mail send fail: ${it.message?.take(120)}", false) })
    }

    private suspend fun explain(p: String): Reply {
        val svc = MarcusAccessibilityService.instance
            ?: return Reply("Screen padhne ke liye Accessibility on karo: Settings → Connections → Device access.", false)
        val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { svc.screenText() }
        if (text.isBlank()) return Reply("Is screen pe padhne layak text nahi mila.", false)
        val answer = runCatching { api.askWithContext(p, text, "screen").optString("answer") }.getOrNull()
        return if (answer.isNullOrBlank()) Reply("Brain se jawab nahi aaya, connection check karo.", false) else Reply(answer)
    }

    private suspend fun readAloud(): Reply {
        val svc = MarcusAccessibilityService.instance
            ?: return Reply("Screen padhne ke liye Accessibility on karo: Settings → Connections → Device access.", false)
        val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { svc.screenText(2500) }
        return if (text.isBlank()) Reply("Is screen pe padhne layak text nahi mila.", false)
        else Reply(text.lines().filter { it.length > 2 }.joinToString(". "))
    }

    private suspend fun recall(p: String): Reply {
        val hits = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ScreenRecall.search(app, p) }
        if (hits.isBlank()) return Reply("Recall me iske baare me kuch nahi mila. (Recall sirf tab se yaad rakhta hai jab se on kiya hai, 7 din tak.)")
        val answer = runCatching { api.askWithContext(p, hits, "recall").optString("answer") }.getOrNull()
        return Reply(answer?.takeIf { it.isNotBlank() } ?: hits.lines().take(3).joinToString("\n"))
    }

    private suspend fun usage(p: String): Reply {
        if (!UsageCoach.hasAccess(app)) return Reply("Screen time dekhne ke liye Settings → Connections → Device access → Usage access on karo.", false)
        val week = Regex("""week|hafte|7\s*din""", RegexOption.IGNORE_CASE).containsMatchIn(p)
        val report = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { UsageCoach.report(app, week) }
        if (report.isBlank()) return Reply("Abhi tak koi usage record nahi hua.")
        val answer = runCatching { api.askWithContext(p, report, "usage").optString("answer") }.getOrNull()
        return Reply(answer?.takeIf { it.isNotBlank() } ?: report)
    }

    private fun autoReplyOn(p: String): Reply {
        if (!com.jarvis.agent.service.MarcusNotificationService.isReady()) {
            return Reply("Auto-reply ke liye Notification access chahiye: Settings → Connections → Device access.", false)
        }
        val l = p.lowercase()
        val mode = when {
            "driv" in l -> "driving"; "sleep" in l || "so raha" in l || "sone" in l -> "sleep"
            "meeting" in l -> "meeting"; "gym" in l -> "gym"; else -> "busy"
        }
        val mins = forMinutes.find(p)?.let { m -> m.groupValues[1].toInt() * (if (m.groupValues[2].lowercase().startsWith("min")) 1 else 60) }
            ?: if (mode == "sleep") 8 * 60 else null
        AutoReplyMode.start(app, mode, mins)
        return Reply("${mode.replaceFirstChar { it.uppercase() }} mode on${mins?.let { " ($it min)" } ?: ""}. Sirf asli 1:1 personal chats me har message padh kar usi hisaab se alag human Hinglish reply dunga; ads/sponsors/groups/OTP/payment par kabhi nahi. Band karne ke liye bolo \"$mode mode off\".")
    }

    private fun autoReplyOff(): Reply {
        val missed = AutoReplyMode.stop(app)
        return Reply(if (missed.isEmpty()) "Auto-reply band. Is beech kisi ka message nahi aaya."
            else "Auto-reply band. Is beech inka message aaya: ${missed.take(8).joinToString(", ")}.")
    }

    private suspend fun scheduleMessage(p: String): Reply? {
        val plan = ScheduledMessages.parse(p) ?: return null
        var number: String? = null
        if (plan.channel == "sms") {
            when (val r = com.jarvis.agent.service.island.ContactResolver(app).resolve(plan.who)) {
                is com.jarvis.agent.service.island.ContactResolver.Resolution.Found -> number = r.contact.number
                is com.jarvis.agent.service.island.ContactResolver.Resolution.Multiple -> return Reply("${plan.who} naam ke ${r.contacts.size} contacts hain (${r.contacts.take(3).joinToString { it.displayName }}). Pura naam bolo.", false)
                com.jarvis.agent.service.island.ContactResolver.Resolution.PermissionMissing -> return Reply("Contacts permission chahiye: Settings → Connections → Device access.", false)
                com.jarvis.agent.service.island.ContactResolver.Resolution.NotFound -> return Reply("${plan.who} contacts me nahi mila.", false)
            }
        }
        val ok = AgentApprovals.ask(app, "Message schedule karun?", ScheduledMessages.describe(plan))
        if (!ok) return Reply("Theek hai, schedule nahi kiya.", false)
        ScheduledMessages.schedule(app, plan, number)
        return Reply("Done ✅ ${ScheduledMessages.describe(plan)}. Time aane pe khud bhej dunga${if (plan.channel == "whatsapp") " (phone unlocked hona chahiye)" else ""}.")
    }
}
