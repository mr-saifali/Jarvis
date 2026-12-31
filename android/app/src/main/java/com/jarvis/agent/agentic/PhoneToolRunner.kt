package com.jarvis.agent.agentic

import android.content.Context
import com.jarvis.agent.browser.BrowserDomController
import com.jarvis.agent.browser.BrowserHandoff
import com.jarvis.agent.browser.BrowserInspectStore
import com.jarvis.agent.browser.BrowserResearch
import com.jarvis.agent.browser.BrowserSessionStore
import com.jarvis.agent.browser.BrowserTaskLogic
import com.jarvis.agent.browser.BrowserTaskRunner
import com.jarvis.agent.browser.BrowserWorkflowLogic
import com.jarvis.agent.browser.BrowserWorkflowRunner
import com.jarvis.agent.browser.MultiScreenBridge
import com.jarvis.agent.browser.MultiWindowLogic
import com.jarvis.agent.browser.MultiWindowStore
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.service.DeviceActionExecutor
import com.jarvis.agent.service.MarcusAccessibilityService
import com.jarvis.agent.service.MarcusNotificationService
import com.jarvis.agent.service.island.ContactResolver
import com.jarvis.agent.service.island.NotificationContextEngine
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs the Harness's phone tools on this phone. Anything that contacts a
 * person, sends, or submits asks for Allow on a notification first. Results
 * are short honest text: "sent request to Android" is never "delivered".
 */
class PhoneToolRunner(context: Context) {
    private val app = context.applicationContext
    private val exec by lazy { DeviceActionExecutor(app) }
    private val contacts by lazy { ContactResolver(app) }
    private val api by lazy { MarcusApiClient(MarcusConfig(app)) }

    private val sensitiveTap = Regex("""\b(send|bhej|pay|payment|upi|buy|order|place order|checkout|book|confirm|submit|post|publish|delete|remove|transfer|subscribe|install|purchase|donate|apply|call)\b""", RegexOption.IGNORE_CASE)

    private fun acc() = MarcusAccessibilityService.instance

    private fun needAcc() = "Accessibility off hai — Settings → Connections → Device access → Accessibility on karo."

    private suspend fun allow(title: String, detail: String) = AgentApprovals.ask(app, title, detail)

    /** Callers ask Allow first for anything that contacts a person, so this is pre-approved. */
    private suspend fun action(json: JSONObject): Boolean {
        json.put("approved", true)
        val (_, results) = exec.executeActions(JSONArray().put(json), speakResult = false, silent = true)
        return results.optJSONObject(0)?.optString("status") == "done"
    }

    private fun resolveNumber(who: String): Pair<String?, String> {
        if (Regex("""^[+\d][\d\s-]{6,}$""").matches(who.trim())) return who.replace(" ", "") to who
        return when (val r = contacts.resolve(who)) {
            is ContactResolver.Resolution.Found -> r.contact.number to r.contact.displayName
            is ContactResolver.Resolution.Multiple -> null to "Multiple contacts: ${r.contacts.take(5).joinToString { it.displayName }}"
            ContactResolver.Resolution.PermissionMissing -> null to "Contacts permission missing"
            ContactResolver.Resolution.NotFound -> null to "No contact named $who"
        }
    }

    suspend fun run(name: String, a: JSONObject): String = runCatching { runInner(name, a) }
        .getOrElse { "Error: ${it.message?.take(160)}" }

    private suspend fun runInner(name: String, a: JSONObject): String {
        if (name.startsWith("browser_")) BrowserDomController.bind(app)
        val tab = a.optString("task_id", "")
        return when (name) {
        "phone_action" -> phoneAction(a.optString("action"), a.optString("value"), a.optString("when"))
        "open_app" -> if (exec.openApp(a.optString("app"))) "Opened ${a.optString("app")}." else "Could not open ${a.optString("app")} (not installed?)."
        "open_url" -> if (exec.openUrl(a.optString("url"))) "Opened ${a.optString("url")}." else "Could not open URL."
        "read_screen" -> acc()?.let { delay(400); it.screenSnapshot().ifBlank { "Screen is empty or unreadable." } } ?: needAcc()
        "tap" -> {
            val s = acc() ?: return needAcc()
            val i = a.optInt("index", -1)
            val line = s.snapshotLine(i)
            if (sensitiveTap.containsMatchIn("${a.optString("label")} $line") &&
                !allow("Marcus tap kare?", "\"${a.optString("label").ifBlank { line }}\" pe tap — ye kuch bhej/confirm kar sakta hai.")) "User did not allow this tap."
            else if (s.tapIndex(i)) "Tapped #$i ($line). Call read_screen to verify." else "Tap #$i failed."
        }
        "type_text" -> {
            val s = acc() ?: return needAcc()
            val i = a.optInt("index", -1)
            if (s.isPasswordAt(i)) "Refused: that is a password field."
            else if (s.typeAtIndex(i, a.optString("text"))) "Typed into #$i." else "Typing into #$i failed."
        }
        "scroll" -> acc()?.let { if (it.scroll(a.optString("direction") != "up")) "Scrolled." else "Could not scroll." } ?: needAcc()
        "navigate" -> acc()?.let {
            val ok = when (a.optString("action")) {
                "back" -> it.goBack(); "home" -> it.goHome(); "recents" -> it.openRecents()
                "notifications" -> it.openNotificationsShade(); else -> false
            }
            if (ok) "Done." else "Navigation failed."
        } ?: needAcc()
        "wait" -> { delay(a.optInt("seconds", 2).coerceIn(1, 8) * 1000L); "Waited." }
        "browser_navigate" -> BrowserDomController.navigate(app, a.optString("url"), a.optBoolean("show", false), tab)
        "browser_read_dom" -> BrowserDomController.readDom(app, a.optString("query", ""), tab)
        "browser_click" -> BrowserDomController.click(app, a.optInt("index", -1), a.optString("selector", ""), a.optString("text", ""), a.optString("label", ""), tab)
        "browser_fill" -> BrowserDomController.fill(app, a.optInt("index", -1), a.optString("selector", ""), a.optString("text", ""), tab)
        "browser_press" -> BrowserDomController.press(app, a.optString("key", "Enter"), tab)
        "browser_select" -> BrowserDomController.select(app, a.optInt("index", -1), a.optString("selector", ""), a.optString("value", ""), tab)
        "browser_check" -> BrowserDomController.check(app, a.optInt("index", -1), a.optString("selector", ""), a.optBoolean("checked", true), tab)
        "browser_hover" -> BrowserDomController.hover(app, a.optInt("index", -1), a.optString("selector", ""), tab)
        "browser_scroll" -> BrowserDomController.scroll(
            app, a.optString("direction", "down"), a.optInt("amount", 700),
            a.optInt("to_index", -1), a.optBoolean("to_bottom", false), tab
        )
        "browser_wait" -> BrowserDomController.waitFor(app, a.optInt("ms", 3000), a.optString("until_text", ""), tab)
        "browser_page_text" -> BrowserDomController.pageText(app, a.optInt("max_chars", 8000), tab)
        "browser_find" -> BrowserDomController.find(app, a.optString("text", ""), tab)
        "browser_extract" -> BrowserDomController.extract(app, a.optString("kind", "links"), tab)
        "browser_back" -> BrowserDomController.historyNav(app, "back", tab)
        "browser_forward" -> BrowserDomController.historyNav(app, "forward", tab)
        "browser_reload" -> BrowserDomController.historyNav(app, "reload", tab)
        "browser_tabs" -> BrowserDomController.tabs(app, a.optString("action", "list"), a.optString("tab_id", ""), a.optString("url", ""))
        "browser_show" -> BrowserDomController.show(app, tab)
        "browser_hide" -> BrowserDomController.hide(app, tab)
        "browser_tasks" -> browserTasks(a)
        "browser_checkpoint" -> browserCheckpoint(a)
        "browser_research" -> browserResearch(a)
        "browser_visual" -> BrowserDomController.visualReport(app, tab)
        "browser_handoff" -> browserHandoff(a, tab)
        "browser_inspect" -> BrowserInspectStore.lastSnapshot(app)
            ?.let { "${it.first}:\n${it.second.take(8000)}" }
            ?: "Koi inspect snapshot nahi hai — browser me Inspect kholkar 'Marcus ko bhej' dabao."
        "code_search" -> {
            val q = a.optString("query").trim()
            if (q.isBlank()) "Search query required."
            else if (!allow("Marcus code padhe?", "Brain par repo me \"${q.take(160)}\" search karun?")) "User did not allow code read."
            else runCatching {
                val r = api.codeSearch(q, a.optString("path", ""))
                if (!r.optBoolean("ok", false)) "Code search unavailable: ${r.optString("error", "unknown").take(200)}"
                else r.toString().take(6000)
            }.getOrElse { "Code search failed: ${it.message?.take(160)}" }
        }
        "dev_sandbox" -> {
            val cmd = a.optString("command").trim()
            if (cmd.isBlank()) "Command required."
            else if (!allow("Sandbox command chale?", cmd.take(240))) "User did not allow sandbox command."
            else runCatching {
                val r = api.runSandboxTerminal(cmd, a.optInt("timeout_ms", 20_000).coerceIn(1_000, 30_000))
                if (!r.optBoolean("ok", false)) "Sandbox unavailable: ${r.optString("error", "unknown").take(200)}"
                else r.toString().take(8000)
            }.getOrElse { "Sandbox failed: ${it.message?.take(160)}" }
        }
        "call_contact" -> {
            val (num, label) = resolveNumber(a.optString("who"))
            if (num == null) label
            else if (!allow("Call karun?", "$label ($num)")) "User did not allow the call."
            else when (val o = contacts.call(ContactResolver.ResolvedContact(label, num))) {
                ContactResolver.CallOutcome.DirectCallStarted -> "Calling $label (call started; not confirmed connected)."
                ContactResolver.CallOutcome.DialerOpened -> "Dialer opened for $label; user must press call."
                is ContactResolver.CallOutcome.Failed -> "Call failed: ${o.reason}"
            }
        }
        "send_sms" -> {
            val (num, label) = resolveNumber(a.optString("who"))
            val text = a.optString("text")
            if (num == null) label
            else if (!allow("SMS bhejun?", "$label: $text")) "User did not allow the SMS."
            else if (action(JSONObject().put("type", "send_sms").put("recipient", num).put("message", text))) "SMS handed to Android for $label (carrier delivery not confirmed)."
            else "SMS failed (permission?)."
        }
        "send_whatsapp" -> {
            val who = a.optString("who"); val text = a.optString("text")
            val s = acc()
            if (s == null) needAcc()
            else if (!allow("WhatsApp bhejun?", "$who: $text")) "User did not allow the message."
            else { exec.openApp("whatsapp"); delay(1500); if (s.sendWhatsAppMessage(who, text)) "WhatsApp message to $who sent from the chat screen (verify with read_screen if needed)." else "Could not send WhatsApp to $who." }
        }
        "schedule_message" -> {
            val channel = if (a.optString("channel").lowercase().startsWith("w")) "WhatsApp" else "SMS"
            val phrase = "${a.optString("when")} ${a.optString("who")} ko $channel karo ${a.optString("text")}"
            val plan = ScheduledMessages.parse(phrase) ?: return "Could not understand the time \"${a.optString("when")}\"."
            val num = if (plan.channel == "sms") resolveNumber(plan.who).first ?: return resolveNumber(plan.who).second else null
            if (!allow("Message schedule karun?", ScheduledMessages.describe(plan))) "User did not allow."
            else { ScheduledMessages.schedule(app, plan, num); "Scheduled: ${ScheduledMessages.describe(plan)}" }
        }
        "read_notifications" -> NotificationContextEngine.recent(a.optInt("limit", 8)).takeIf { it.isNotEmpty() }
            ?.joinToString("\n") { "- ${it.spokenSummary()}${if (it.hasReplyAction) " [can reply]" else ""}" }
            ?: if (MarcusNotificationService.isReady()) "No recent notifications." else "Notification access is off."
        "reply_notification" -> {
            val text = a.optString("text")
            if (!allow("Reply bhejun?", "${a.optString("app")} → ${a.optString("sender")}: $text")) "User did not allow."
            else if (MarcusNotificationService.sendQuickReply(a.optString("app"), a.optString("sender"), text)) "Reply handed to ${a.optString("app")} (delivery not confirmed)."
            else "No reply button found for that chat."
        }
        "get_location" -> {
            if (!LocationSkill.hasPermission(app)) "Location permission missing."
            else LocationSkill.current(app)?.let { "Near ${LocationSkill.describe(app, it)} (±${it.accuracy.toInt()}m). ${LocationSkill.mapsLink(it)}" } ?: "Location unavailable right now."
        }
        "find_nearby" -> if (LocationSkill.openNearby(app, a.optString("what"))) "Maps opened for nearby ${a.optString("what")}." else "Maps did not open."
        "gmail_read" -> {
            if (!GmailSkill.isConfigured(app)) "Gmail not connected (Settings → Connections → Gmail)."
            else GmailSkill.fetch(app, a.optBoolean("unread_only", true), a.optString("query"), a.optInt("limit", 6).coerceIn(1, 10))
                .takeIf { it.isNotEmpty() }?.joinToString("\n") { "- ${it.date} | ${it.from} | ${it.subject} | ${it.snippet.take(200)}" } ?: "No matching emails."
        }
        "gmail_send" -> {
            val to = a.optString("to"); val sub = a.optString("subject"); val body = a.optString("body")
            if (!GmailSkill.isConfigured(app)) "Gmail not connected."
            else if (!allow("Email bhejun?", "To: $to\nSubject: $sub\n\n${body.take(600)}")) "User did not allow."
            else { GmailSkill.send(app, to, sub, body); "Email sent to $to." }
        }
        "screen_recall" -> if (ScreenRecall.enabled(app)) ScreenRecall.search(app, a.optString("query")).ifBlank { "Nothing found in Screen Recall." } else "Screen Recall is off."
        "screen_time" -> if (UsageCoach.hasAccess(app)) UsageCoach.report(app, a.optString("period") == "week") else "Usage access is off."
        "expenses" -> if (ExpenseTracker.enabled(app)) ExpenseTracker.summary(app, a.optString("period", "today").let { mapOf("yesterday" to "kal", "week" to "week", "month" to "month")[it] ?: "aaj" }) else "Kharcha tracker is off."
        "phone_health" -> PhoneHealth.report(app)
        "auto_reply" -> if (a.optBoolean("on")) {
            AutoReplyMode.start(app, a.optString("mode", "busy").ifBlank { "busy" }, a.optInt("minutes", 0).takeIf { it > 0 })
            "Auto-reply on (${a.optString("mode", "busy")})."
        } else {
            val missed = AutoReplyMode.stop(app)
            "Auto-reply off. Messages while away: ${missed.joinToString().ifBlank { "none" }}"
        }
        "github_status" -> GithubAgent.status(app)
        "github_push" -> {
            val files = a.optJSONArray("files") ?: org.json.JSONArray()
            GithubAgent.push(app, a.optString("branch"), a.optString("message"), files, a.optString("base", ""))
        }
        "github_pr" -> GithubAgent.openPr(app, a.optString("branch"), a.optString("title"), a.optString("body", ""), a.optString("base", ""))
        "github_merge" -> {
            val number = a.optInt("number", 0)
            if (number <= 0) "Positive PR number required."
            else GithubAgent.merge(app, number, a.optString("sha", ""))
        }
        "deck_list" -> CloudDeckLogic.summary(CloudDeckStore.cache(app), System.currentTimeMillis()) +
            "\nAllow-listed cloud endpoints: " + CloudDeckLogic.allowlist.joinToString(", ")
        "deck_add" -> {
            val title = a.optString("title")
            val card = CloudDeckLogic.validate(CloudDeckLogic.Card(
                CloudDeckLogic.slug(title), title, a.optString("endpoint"), a.optInt("refresh_sec", 600)
            ))
            if (card == null) "Sirf allow-listed Brain endpoints cloud card ban sakte hain: " + CloudDeckLogic.allowlist.take(5).joinToString(", ")
            else CloudDeckStore.add(app, card)
        }
        "deck_refresh" -> CloudDeckSync.refresh(app, a.optString("id", ""))
        "browser_workflow" -> browserWorkflow(a)
        "browser_windows" -> browserWindows(a)
        else -> "Unknown phone tool $name"
        }
    }

    private suspend fun browserTasks(a: JSONObject): String {
        val action = a.optString("action", "list").lowercase()
        val id = a.optString("task_id", "")
        return when (action) {
            "list", "status" -> BrowserTaskRunner.status(app)
            "results", "result" -> BrowserTaskRunner.results(app, id)
            "pause" -> BrowserTaskRunner.pause(app, id)
            "cancel", "stop" -> BrowserTaskRunner.cancel(app, id)
            "resume" -> BrowserTaskRunner.resume(app, id)
            "new", "add", "queue" -> {
                val goal = a.optString("goal").ifBlank { a.optString("label") }
                val urls = mutableListOf<String>()
                val ua = a.optJSONArray("urls") ?: org.json.JSONArray()
                for (i in 0 until ua.length()) ua.optString(i).takeIf { it.startsWith("https://") }?.let { urls.add(it) }
                val spec = BrowserTaskLogic.parseSpec(
                    (listOf(goal) + urls.map { "@$it" }).joinToString(" "),
                    a.optString("kind", "")
                ) ?: return "Give a goal or URLs to start a browser task."
                val t = BrowserTaskRunner.enqueue(app, spec)
                "Queued browser task ${t.id} [${t.kind}] in dedicated tab ${t.tabId}: ${t.label}. 'browser tasks' se status dekho."
            }
            else -> "Unknown browser_tasks action '$action'. Use list, new, status, results, pause, resume or cancel."
        }
    }

    private fun browserCheckpoint(a: JSONObject): String {
        val action = a.optString("action", "list").lowercase()
        val id = a.optString("session_id", "").ifBlank { a.optString("task_id", "") }
        return when (action) {
            "list", "sessions" -> BrowserSessionStore.summary(app)
            "save", "checkpoint" -> {
                val s = BrowserSessionStore.find(app, id)
                    ?: return "Session '$id' nahi mila. Pehle browser task ya session shuru karo."
                BrowserSessionStore.update(
                    app, s.id,
                    status = a.optString("status", s.status),
                    lastUrl = BrowserDomController.currentUrl(s.tabId).ifBlank { null },
                    checkpoint = a.optString("checkpoint", s.checkpoint),
                    note = a.optString("note", s.note)
                )
                "Checkpoint saved for ${s.id}: ${a.optString("checkpoint", s.checkpoint).take(200)}"
            }
            "read", "resume" -> {
                val s = BrowserSessionStore.find(app, id) ?: return "Session '$id' nahi mila."
                "${s.id} [${s.status}] ${s.label}\nURL: ${s.lastUrl}\n" +
                    "Checkpoint: ${s.checkpoint.ifBlank { "(none)" }}\nNote: ${s.note.ifBlank { "(none)" }}"
            }
            "close" -> if (BrowserSessionStore.remove(app, id)) "Session $id band kar diya." else "Session '$id' nahi mila."
            else -> "Unknown browser_checkpoint action '$action'. Use list, save, read or close."
        }
    }

    private suspend fun browserResearch(a: JSONObject): String {
        val goal = a.optString("goal").ifBlank { "Research" }
        val urls = mutableListOf<String>()
        val ua = a.optJSONArray("urls") ?: org.json.JSONArray()
        for (i in 0 until ua.length()) ua.optString(i).takeIf { it.startsWith("https://") }?.let { urls.add(it) }
        if (urls.isEmpty()) return "Padhne ke liye kam se kam ek https URL do."
        return BrowserTaskRunner.researchNow(app, goal, urls.take(4))
    }

    private suspend fun browserHandoff(a: JSONObject, tab: String): String {
        return when (a.optString("action", "scan").lowercase()) {
            "scan", "check" -> BrowserDomController.handoffScan(app, tab)
            "show", "dikhao" -> {
                val s = BrowserSessionStore.pendingHandoff(app)
                if (s != null) BrowserSessionStore.update(app, s.id, note = "Browser Saif ko dikha diya.")
                BrowserDomController.show(app, s?.tabId ?: tab)
            }
            "resume", "wapas" -> {
                val s = BrowserSessionStore.pendingHandoff(app)
                if (s == null) BrowserDomController.hide(app, tab) + " (koi pending handoff nahi)"
                else {
                    val tid = s.tabId.removePrefix("task-")
                    if (BrowserTaskRunner.tasks(app).any { it.id == tid }) BrowserTaskRunner.resume(app, tid)
                    else {
                        BrowserDomController.hide(app, s.tabId)
                        BrowserSessionStore.update(app, s.id, status = "running", note = "Saif ne visible browser finish kiya.")
                        "Session ${s.id} wapas background me chal raha hai (screen free)."
                    }
                }
            }
            else -> "Unknown browser_handoff action. Use scan, show or resume."
        }
    }

    private suspend fun browserWorkflow(a: JSONObject): String {
        val action = a.optString("action", "status").lowercase()
        val id = a.optString("workflow_id", "")
        return when (action) {
            "start", "new" -> {
                val goal = a.optString("goal").ifBlank { "Multi-step browser task" }
                val steps = mutableListOf<BrowserWorkflowLogic.Step>()
                val sa = a.optJSONArray("steps") ?: org.json.JSONArray()
                for (i in 0 until sa.length()) {
                    val s = sa.optJSONObject(i) ?: continue
                    steps.add(BrowserWorkflowLogic.Step(
                        BrowserWorkflowLogic.normalizeAction(s.optString("action")),
                        s.optString("value"), s.optString("label")
                    ))
                }
                val urls = mutableListOf<String>()
                val ua = a.optJSONArray("urls") ?: org.json.JSONArray()
                for (i in 0 until ua.length()) ua.optString(i).takeIf { it.startsWith("https://") }?.let { urls.add(it) }
                val finalSteps = if (steps.isEmpty()) BrowserWorkflowLogic.fromGoal(goal, urls) else steps
                val wf = BrowserWorkflowRunner.start(app, goal, finalSteps)
                "Multi-step workflow ${wf.id} shuru (${wf.steps.size} steps, har step ke baad verify). 'browser_workflow action=status' se progress dekho."
            }
            "status" -> BrowserWorkflowRunner.status(app, id)
            "pause" -> BrowserWorkflowRunner.pause(app, id)
            "resume" -> BrowserWorkflowRunner.resume(app, id)
            "cancel" -> BrowserWorkflowRunner.cancel(app, id)
            "results" -> BrowserWorkflowRunner.find(app, id)?.let { BrowserWorkflowLogic.summary(it) } ?: "Workflow '$id' nahi mila."
            else -> "Unknown browser_workflow action '$action'. Use start, status, pause, resume, cancel or results."
        }
    }

    private fun browserWindows(a: JSONObject): String {
        val action = a.optString("action", "list").lowercase()
        val id = a.optString("pane_id", "")
        val command = when (action) {
            "list", "status" -> return MultiWindowLogic.summary(MultiWindowStore.load(app))
            "open", "add" -> MultiWindowLogic.Command.AddWeb(a.optString("url"), a.optString("title"))
            "add_app" -> MultiWindowLogic.Command.AddApp(a.optString("app"))
            "expand" -> MultiWindowLogic.Command.Expand(id)
            "shrink" -> MultiWindowLogic.Command.Shrink(id)
            "tile", "grid" -> MultiWindowLogic.Command.Tile()
            "close" -> MultiWindowLogic.Command.Close(id)
            "switch" -> MultiWindowLogic.Command.Switch(id)
            else -> return "Unknown browser_windows action '$action'. Use list, open, add_app, expand, shrink, tile, close or switch."
        }
        return MultiScreenBridge.dispatch(app, command)
    }

    private suspend fun phoneAction(action: String, value: String, `when`: String): String {
        val n = value.filter { it.isDigit() }.toIntOrNull()
        val json = when (action) {
            "flashlight_on" -> JSONObject().put("type", "set_flashlight").put("enabled", true)
            "flashlight_off" -> JSONObject().put("type", "set_flashlight").put("enabled", false)
            "volume_up" -> JSONObject().put("type", "set_volume").put("mode", "up")
            "volume_down" -> JSONObject().put("type", "set_volume").put("mode", "down")
            "volume_set" -> JSONObject().put("type", "set_volume").put("level", n ?: 50).put("mode", "level")
            "mute" -> JSONObject().put("type", "set_volume").put("level", 0).put("mode", "level")
            "dnd_on" -> JSONObject().put("type", "set_dnd").put("enabled", true)
            "dnd_off" -> JSONObject().put("type", "set_dnd").put("enabled", false)
            "brightness" -> JSONObject().put("type", "set_brightness").put("level", n ?: 50)
            "wifi_settings" -> JSONObject().put("type", "open_settings").put("panel", "wifi")
            "bluetooth_settings" -> JSONObject().put("type", "open_settings").put("panel", "bluetooth")
            "battery_settings" -> JSONObject().put("type", "open_settings").put("panel", "battery")
            "lock_screen" -> JSONObject().put("type", "lock_screen")
            "screenshot" -> JSONObject().put("type", "take_screenshot")
            "media_play_pause" -> JSONObject().put("type", "media_control").put("command", "play_pause")
            "media_next" -> JSONObject().put("type", "media_control").put("command", "next")
            "media_previous" -> JSONObject().put("type", "media_control").put("command", "previous")
            "set_alarm" -> JSONObject().put("type", "set_alarm").put("time", value.ifBlank { "06:30" })
            "set_timer" -> JSONObject().put("type", "set_timer").put("seconds", n ?: 60)
            "set_reminder" -> return reminder(value, `when`)
            else -> return "Unknown action $action"
        }
        return if (action(json)) "Done: $action${if (value.isNotBlank()) " ($value)" else ""}." else "Failed: $action (permission or not supported)."
    }

    /** Reminder at a natural time, reusing the scheduled-message time parser. */
    private fun reminder(text: String, whenText: String): String {
        val plan = ScheduledMessages.parse("$whenText me ko sms karo $text") ?: return "Could not understand the reminder time \"$whenText\"."
        val delayMs = (plan.atMillis - System.currentTimeMillis()).coerceAtLeast(0)
        val req = androidx.work.OneTimeWorkRequestBuilder<HarnessReminderWorker>()
            .setInitialDelay(delayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .setInputData(androidx.work.workDataOf("text" to text.ifBlank { "Reminder" }))
            .build()
        androidx.work.WorkManager.getInstance(app).enqueue(req)
        return "Reminder set for ${java.text.SimpleDateFormat("EEE d MMM, h:mm a", java.util.Locale.ENGLISH).format(java.util.Date(plan.atMillis))}: $text"
    }
}

class HarnessReminderWorker(context: Context, params: androidx.work.WorkerParameters) : androidx.work.Worker(context, params) {
    override fun doWork(): Result {
        com.jarvis.agent.worker.showReminder(applicationContext, inputData.getString("text") ?: "Reminder")
        return Result.success()
    }
}
