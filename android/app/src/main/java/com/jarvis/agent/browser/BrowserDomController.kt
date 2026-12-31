package com.jarvis.agent.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.jarvis.agent.agentic.AgentApprovals
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.service.FloatingChatHeadService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Marcus's full human-like browser computer-use engine, running in the
 * BACKGROUND by default.
 *
 * Hidden WebView tabs live on Jarvis's existing overlay window (1×1, alpha 0,
 * non-focusable, non-clickable) — the phone screen and the user's current app
 * stay free. Cookies are shared with the visible Jarvis personal browser, so
 * one login works in both. Actions use the same cues a human uses (element
 * index, visible text, role, CSS selector), wait for real page state, and
 * never claim success until verified with browser_page_text / browser_read_dom.
 *
 * Hard safety: HTTPS-only, no password / OTP / PIN typing, no file uploads,
 * no dialogs or permissions from hidden views, and heads-up Allow for anything
 * that sends, pays, submits or deletes. CAPTCHA / login walls need the user in
 * the visible browser ('browser dikhao').
 */
object BrowserDomController {
    private const val HOME_URL = "https://www.google.com"
    private const val MAX_TABS = 6
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    @Volatile private var appContext: Context? = null
    @Volatile private var visible: WebView? = null
    @Volatile private var arenaView: WebView? = null
    @Volatile private var preferVisible = false
    private data class TabDom(val elements: JSONArray = JSONArray(), val url: String = "", val view: WebView? = null)
    private val domByTab = java.util.Collections.synchronizedMap(mutableMapOf<String, TabDom>())
    private fun domOf(tab: String): TabDom = domByTab.getOrPut(tab) { TabDom() }
    private fun setDom(tab: String, dom: TabDom) { domByTab[tab] = dom }
    private fun clearDom(tab: String) { domByTab.remove(tab) }
    private val hiddenTabs = LinkedHashMap<String, WebView>()
    @Volatile private var activeTab = "bg-1"
    private var tabCounter = 1
    private val handler = Handler(Looper.getMainLooper())
    private val sensitive = Regex(
        """\b(send|bhej|pay|payment|upi|buy|order|checkout|book|confirm|submit|post|publish|delete|remove|transfer|subscribe|purchase|donate|apply|call)\b""",
        RegexOption.IGNORE_CASE
    )
    private val secretWord = Regex("""\b(password|passcode|otp|pin|cvv|card number)\b""", RegexOption.IGNORE_CASE)

    fun bind(context: Context) { appContext = context.applicationContext }
    fun attach(view: WebView) { visible = view }
    fun attachBackground(view: WebView) { arenaView = view }

    fun detach(view: WebView) {
        if (visible === view) visible = null
        if (arenaView === view) arenaView = null
        for ((tab, dom) in domByTab) {
            if (dom.view === view) domByTab.remove(tab)
        }
    }

    /** Called by FloatingChatHeadService.onDestroy before the overlay window goes away. */
    fun detachAll() {
        synchronized(hiddenTabs) {
            for (view in hiddenTabs.values) destroyView(view)
            hiddenTabs.clear()
        }
        activeTab = "bg-1"
        tabCounter = 1
        preferVisible = false
        visible = null
        arenaView = null
        domByTab.clear()
    }

    fun hasPage(): Boolean = page() != null

    fun hasTab(tab: String): Boolean = synchronized(hiddenTabs) { hiddenTabs.containsKey(tab) }

    fun tabCount(): Int = synchronized(hiddenTabs) { hiddenTabs.size }

    fun activeTabId(): String = activeTab

    fun activateTab(tab: String): Boolean {
        if (!hasTab(tab)) return false
        activeTab = tab
        preferVisible = false
        return true
    }

    fun currentUrl(tabId: String? = null): String {
        val tab = tabId ?: activeTab
        val v = if (tabId.isNullOrBlank() && preferVisible && visible != null) visible
        else synchronized(hiddenTabs) { hiddenTabs[tab] }
        return runCatching { v?.url.orEmpty() }.getOrDefault("")
    }

    private fun page(tab: String = activeTab, useVisible: Boolean = preferVisible): WebView? {
        if (useVisible && visible != null) return visible
        return synchronized(hiddenTabs) { hiddenTabs[tab] } ?: visible ?: arenaView
    }

    private fun destroyView(view: WebView) {
        runCatching {
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createHiddenWebView(context: Context, root: FrameLayout): WebView {
        val app = context.applicationContext
        return WebView(app).apply {
            alpha = 0f
            isFocusable = false
            isClickable = false
            layoutParams = FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.START)
            setBackgroundColor(Color.TRANSPARENT)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                allowFileAccess = false
                allowContentAccess = false
                setGeolocationEnabled(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) safeBrowsingEnabled = true
                userAgentString = USER_AGENT
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    return request.url.scheme != "https"
                }
                override fun onPageFinished(view: WebView, url: String) {
                    if (!url.startsWith("https://")) return
                    JarvisBrowserStore.recordHistory(app, view.title.orEmpty(), url, false)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                    result.cancel(); return true
                }
                override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                    result.cancel(); return true
                }
                override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String, result: android.webkit.JsPromptResult): Boolean {
                    result.cancel(); return true
                }
                override fun onPermissionRequest(request: android.webkit.PermissionRequest) = request.deny()
            }
            setDownloadListener { url, _, _, _, _ ->
                MarcusLogStore.append("Background browser download handed to Android: ${url.take(120)}")
                runCatching {
                    app.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(this, true) }
            root.addView(this, layoutParams)
        }
    }

    private suspend fun ensureBackground(context: Context, tab: String = activeTab): WebView? = withContext(Dispatchers.Main) {
        bind(context)
        val target = tab.ifBlank { activeTab }
        val existing = synchronized(hiddenTabs) { hiddenTabs[target] }
        if (existing != null) return@withContext existing
        val root = FloatingChatHeadService.overlayRoot()
            ?: return@withContext null
        val view = runCatching {
            synchronized(hiddenTabs) {
                if (hiddenTabs.size >= MAX_TABS) {
                    val oldest = hiddenTabs.keys.firstOrNull { it != "bg-1" } ?: hiddenTabs.keys.first()
                    hiddenTabs.remove(oldest)?.let { destroyView(it) }
                    clearDom(oldest)
                }
                createHiddenWebView(context, root).also { hiddenTabs[target] = it }
            }
        }.getOrNull() ?: return@withContext null
        view.loadUrl(HOME_URL)
        view
    }

    /** Dedicated tab for one background multi-task job; never disturbs other tasks' tabs. */
    suspend fun openTaskTab(context: Context, tab: String, url: String): String {
        val clean = url.trim()
        if (!clean.startsWith("https://")) return "Refused: only HTTPS URLs are allowed in Jarvis Browser."
        bind(context)
        val root = FloatingChatHeadService.overlayRoot()
            ?: return "Background browser unavailable — Marcus overlay is off."
        withContext(Dispatchers.Main) {
            synchronized(hiddenTabs) {
                val existing = hiddenTabs[tab]
                if (existing != null) {
                    existing.loadUrl(clean)
                } else {
                    if (hiddenTabs.size >= MAX_TABS) {
                        val oldest = hiddenTabs.keys.firstOrNull { it != "bg-1" } ?: hiddenTabs.keys.first()
                        hiddenTabs.remove(oldest)?.let { destroyView(it) }
                        clearDom(oldest)
                    }
                    createHiddenWebView(context, root).also { hiddenTabs[tab] = it }.loadUrl(clean)
                }
            }
        }
        clearDom(tab)
        return "Task tab $tab loading $clean."
    }

    private fun resolveTab(tabId: String?): String = tabId?.takeIf { it.isNotBlank() } ?: activeTab

    private suspend fun evaluate(view: WebView, script: String): JSONObject = withContext(Dispatchers.Main) {
        val deferred = CompletableDeferred<String>()
        handler.post {
            runCatching { view.evaluateJavascript(script) { deferred.complete(it ?: "{}") } }
                .onFailure { deferred.complete("{}") }
        }
        val raw = deferred.await()
        runCatching { JSONObject(raw.removePrefix("null").ifBlank { "{}" }) }
            .getOrDefault(JSONObject().put("ok", false).put("error", "Page did not return a readable result."))
    }

    /** Raw JS evaluation for the user-triggered in-app Inspect panel (never called by the AI). */
    suspend fun evaluateRaw(view: WebView, script: String): String = withContext(Dispatchers.Main) {
        val deferred = CompletableDeferred<String>()
        handler.post {
            runCatching { view.evaluateJavascript(script) { deferred.complete(it ?: "null") } }
                .onFailure { deferred.complete("null") }
        }
        val raw = deferred.await().trim()
        if (raw.isEmpty() || raw == "null") return@withContext ""
        runCatching {
            val parsed = org.json.JSONTokener(raw).nextValue()
            if (parsed is String) parsed else raw
        }.getOrDefault(raw)
    }

    private suspend fun readyView(context: Context, tab: String = activeTab, allowVisible: Boolean = true): Pair<WebView, JSONObject>? {
        val useVisible = allowVisible && tab == activeTab
        val chosen: WebView? = if (useVisible && preferVisible && visible != null) visible
            else (ensureBackground(context, tab) ?: page(tab, useVisible = useVisible))
        if (chosen == null) return null
        val v = chosen
        val url = withContext(Dispatchers.Main) { v.url.orEmpty() }
        if (!url.startsWith("https://")) {
            return v to JSONObject().put("ok", false).put("error", "Refused: only HTTPS pages are controllable.")
        }
        return v to JSONObject()
    }

    suspend fun navigate(context: Context, url: String, show: Boolean = false, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val clean = url.trim()
        if (!clean.startsWith("https://")) return "Refused: only HTTPS URLs are allowed in Jarvis Browser."
        if (show) {
            preferVisible = true
            JarvisBrowserBridge.open(clean)
            repeat(12) {
                if (visible != null) return@repeat
                delay(300)
            }
            val v = visible ?: return "Jarvis Browser did not open — try 'browser kholo' first."
            withContext(Dispatchers.Main) { v.loadUrl(clean) }
            return "Opening $clean in the visible Jarvis Browser. Verify with browser_page_text."
        }
        preferVisible = false
        val v = ensureBackground(context, tab)
            ?: return "Background browser start nahi ho paaya — Marcus overlay band hai. Pehle Marcus on karo ya 'browser kholo'."
        withContext(Dispatchers.Main) { v.loadUrl(clean) }
        clearDom(tab)
        return "Loading $clean in Marcus's background browser tab $tab (screen free). Call browser_wait or browser_page_text to verify."
    }

    suspend fun readDom(context: Context, query: String = "", tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val pair = readyView(context, tab, allowVisible = tabId.isBlank()) ?: return "Background browser ready nahi hai — Marcus on karo ya 'browser kholo'."
        if (pair.second.has("error")) return pair.second.optString("error")
        val r = evaluate(pair.first, JS_READ_DOM)
        if (!r.optBoolean("ok", false)) return "Could not read page elements: ${r.optString("error", "unknown")}"
        val url = r.optString("url", "")
        val elements = r.optJSONArray("elements") ?: JSONArray()
        setDom(tab, TabDom(elements, url, pair.first))
        val q = query.trim().lowercase()
        val lines = (0 until elements.length()).mapNotNull { i ->
            val e = elements.optJSONObject(i) ?: return@mapNotNull null
            val label = e.optString("label", "")
            if (q.isNotBlank() && !label.lowercase().contains(q) && !e.optString("tag", "").lowercase().contains(q)) return@mapNotNull null
            val extra = e.optString("href").takeIf { it.isNotBlank() }?.let { " [$it]" } ?: ""
            val opts = e.optJSONArray("options")?.let { arr ->
                if (arr.length() > 0) " options=" + (0 until arr.length()).joinToString("|") { i -> arr.optString(i) } else ""
            } ?: ""
            "#${e.optInt("i")} ${e.optString("tag")}${e.optString("type").takeIf { it.isNotBlank() }?.let { ":$it" } ?: ""} $label$extra$opts"
        }
        return "URL: $url\nTitle: ${r.optString("title")}\nElements (${lines.size}):\n" +
            (lines.joinToString("\n").take(9000).ifBlank { "(no matching visible interactive elements)" })
    }

    private suspend fun act(context: Context, payload: JSONObject, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val pair = readyView(context, tab, allowVisible = tabId.isBlank()) ?: return "Background browser ready nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        val dom = domOf(tab)
        val index = payload.optInt("index", -1)
        val labelFromIndex = if (index in 1..dom.elements.length())
            dom.elements.optJSONObject(index - 1)?.optString("label", "").orEmpty() else ""
        val label = listOf(payload.optString("label"), labelFromIndex).filter { it.isNotBlank() }.joinToString(" ").take(200)
        val action = payload.optString("action")
        if (payload.has("index") && dom.view !== pair.first) {
            return "Element list is from a different page — call browser_read_dom again before using an index."
        }
        val needsAllow = action == "click" || action == "fill" || (action == "press" && payload.optString("key").equals("Enter", true))
        if (needsAllow && sensitive.containsMatchIn("$label ${payload.optString("text")}") &&
            !AgentApprovals.ask(
                pair.first.context.applicationContext,
                "Marcus browser me kare?",
                "\"${label.ifBlank { action }}\" — ye kuch bhej/confirm/pay kar sakta hai."
            )
        ) return "User did not allow this browser action."

        val r = evaluate(pair.first, JS_ACT.replace("__PAYLOAD__", payload.toString()))
        if (!r.optBoolean("ok", false)) return r.optString("error", "Browser action failed.")
        val verb = when (action) {
            "click" -> "Clicked"; "fill" -> "Typed into"; "select" -> "Selected in"
            "check" -> "Set checkbox"; "hover" -> "Hovered"; "press" -> "Pressed"
            "scroll" -> "Scrolled"; else -> "Did"
        }
        val target = r.optString("label").ifBlank { label }.take(120)
        return "$verb ${r.optString("key").ifBlank { r.optString("value").ifBlank { target } }} " +
            "(${r.optString("action", action)}). Call browser_page_text to verify."
    }

    suspend fun click(context: Context, index: Int, selector: String, text: String, label: String, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val p = JSONObject().put("action", "click").put("label", label)
        if (index > 0) p.put("index", index)
        if (selector.isNotBlank()) p.put("selector", selector.take(300))
        if (text.isNotBlank()) p.put("text", text.take(200))
        if (index <= 0 && selector.isBlank() && text.isBlank()) return "Give index, selector or text to click."
        return act(context, p, tabId)
    }

    suspend fun fill(context: Context, index: Int, selector: String, text: String, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        if (secretWord.containsMatchIn(text)) return "Refused: password/OTP/PIN/card values are never typed."
        val p = JSONObject().put("action", "fill").put("text", text.take(4000))
        if (index > 0) p.put("index", index)
        if (selector.isNotBlank()) p.put("selector", selector.take(300))
        if (index <= 0 && selector.isBlank()) return "Give index or selector to fill."
        return act(context, p, tabId)
    }

    suspend fun press(context: Context, key: String, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val clean = key.trim().replaceFirstChar { it.uppercase() }
        if (clean !in setOf("Enter", "Tab", "Escape", "Backspace", "ArrowDown", "ArrowUp", "Space")) {
            return "Unsupported key '$key'. Use Enter, Tab, Escape, Backspace, ArrowDown, ArrowUp or Space."
        }
        return act(context, JSONObject().put("action", "press").put("key", if (clean == "Space") " " else clean), tabId)
    }

    suspend fun select(context: Context, index: Int, selector: String, value: String, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val p = JSONObject().put("action", "select").put("value", value.take(300))
        if (index > 0) p.put("index", index)
        if (selector.isNotBlank()) p.put("selector", selector.take(300))
        if (index <= 0 && selector.isBlank()) return "Give index or selector for the dropdown."
        return act(context, p, tabId)
    }

    suspend fun check(context: Context, index: Int, selector: String, checked: Boolean, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val p = JSONObject().put("action", "check").put("checked", checked)
        if (index > 0) p.put("index", index)
        if (selector.isNotBlank()) p.put("selector", selector.take(300))
        if (index <= 0 && selector.isBlank()) return "Give index or selector for the checkbox."
        return act(context, p, tabId)
    }

    suspend fun hover(context: Context, index: Int, selector: String, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val p = JSONObject().put("action", "hover")
        if (index > 0) p.put("index", index)
        if (selector.isNotBlank()) p.put("selector", selector.take(300))
        if (index <= 0 && selector.isBlank()) return "Give index or selector to hover."
        return act(context, p, tabId)
    }

    suspend fun scroll(context: Context, direction: String, amount: Int, toIndex: Int, toBottom: Boolean, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        if (toIndex > 0) return act(context, JSONObject().put("action", "scroll").put("index", toIndex), tabId)
        val pair = readyView(context, tab, allowVisible = tabId.isBlank()) ?: return "Background browser ready nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        val p = JSONObject().put("action", "scroll")
            .put("direction", direction.lowercase())
            .put("amount", amount.coerceIn(100, 3000))
            .put("toBottom", toBottom)
        val r = evaluate(pair.first, JS_ACT.replace("__PAYLOAD__", p.toString()))
        return if (r.optBoolean("ok", false)) "Scrolled. Call browser_page_text to verify."
        else r.optString("error", "Scroll failed.")
    }

    suspend fun waitFor(context: Context, ms: Int, untilText: String, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val pair = readyView(context, tab, allowVisible = tabId.isBlank()) ?: return "Background browser ready nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        val limit = ms.coerceIn(200, 15_000)
        val deadline = System.currentTimeMillis() + limit
        if (untilText.isBlank()) {
            while (System.currentTimeMillis() < deadline) {
                val r = evaluate(pair.first, JS_STATE)
                if (r.optString("readyState") == "complete") {
                    return "Page load complete: ${r.optString("url")} — ${r.optString("title")}. Call browser_page_text or browser_read_dom."
                }
                delay(300)
            }
            return "Timeout: page ${limit}ms me load complete nahi hui. Check browser_page_text for what actually loaded."
        }
        val p = JSONObject().put("text", untilText.take(200)).toString()
        while (System.currentTimeMillis() < deadline) {
            val r = evaluate(pair.first, JS_HAS_TEXT.replace("__PAYLOAD__", p))
            if (r.optBoolean("ok", false)) return "Found \"$untilText\" on ${r.optString("url")}: ${r.optString("snippet").take(240)}"
            delay(300)
        }
        return "Timeout: \"$untilText\" ${limit}ms me nahi mila. Page badal gaya ho sakta hai — browser_page_text se check karo."
    }

    suspend fun pageText(context: Context, maxChars: Int = 8000, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val pair = readyView(context, tab, allowVisible = tabId.isBlank()) ?: return "Background browser ready nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        val r = evaluate(pair.first, JS_PAGE_TEXT)
        if (!r.optBoolean("ok", false)) return "Could not read page text."
        return "URL: ${r.optString("url")}\nTitle: ${r.optString("title")}\nReady: ${r.optString("readyState")}\nText:\n" +
            r.optString("text").take(maxChars.coerceIn(500, 16_000))
    }

    suspend fun find(context: Context, text: String, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        if (text.isBlank()) return "Search text required."
        val pair = readyView(context, tab, allowVisible = tabId.isBlank()) ?: return "Background browser ready nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        val p = JSONObject().put("text", text.take(200)).toString()
        val r = evaluate(pair.first, JS_FIND.replace("__PAYLOAD__", p))
        val snippets = r.optJSONArray("snippets")?.let { (0 until it.length()).joinToString("\n") { i -> "- ${it.optString(i)}" } }.orEmpty()
        return "URL: ${r.optString("url")}\nMatches for \"$text\": ${r.optInt("count")}\n$snippets"
    }

    suspend fun extract(context: Context, kind: String, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val pair = readyView(context, tab, allowVisible = tabId.isBlank()) ?: return "Background browser ready nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        val p = JSONObject().put("kind", kind.lowercase()).toString()
        val r = evaluate(pair.first, JS_EXTRACT.replace("__PAYLOAD__", p))
        return r.optString("data").take(10_000).ifBlank { "Nothing extracted for kind '$kind'." }
    }

    suspend fun historyNav(context: Context, action: String, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val pair = readyView(context, tab, allowVisible = tabId.isBlank()) ?: return "Background browser ready nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        val ok = withContext(Dispatchers.Main) {
            when (action) {
                "back" -> pair.first.canGoBack().also { if (it) pair.first.goBack() }
                "forward" -> pair.first.canGoForward().also { if (it) pair.first.goForward() }
                "reload" -> { pair.first.reload(); true }
                else -> false
            }
        }
        if (!ok) return "Cannot go $action (no such history entry)."
        delay(500)
        return "${action.replaceFirstChar { it.uppercase() }} requested. Call browser_page_text to verify."
    }

    suspend fun tabs(context: Context, action: String, tabId: String, url: String): String {
        val app = context.applicationContext
        bind(app)
        when (action.lowercase()) {
            "list" -> {
                val snapshot = synchronized(hiddenTabs) {
                    hiddenTabs.map { (id, v) ->
                        val u = runCatching { v.url.orEmpty() }.getOrDefault("")
                        "- $id${if (id == activeTab && !preferVisible) " (active)" else ""}: $u"
                    }
                }
                return "Background browser tabs (${snapshot.size}):\n" + snapshot.joinToString("\n")
            }
            "new" -> {
                val root = FloatingChatHeadService.overlayRoot()
                    ?: return "Background browser tab nahi bana sakta — Marcus overlay band hai."
                val id = synchronized(hiddenTabs) {
                    if (hiddenTabs.size >= MAX_TABS) return "Max $MAX_TABS background tabs already open; close one first."
                    tabCounter++
                    "bg-$tabCounter"
                }
                activeTab = id
                preferVisible = false
                withContext(Dispatchers.Main) {
                    val view = runCatching { createHiddenWebView(app, root) }.getOrNull()
                        ?: return@withContext
                    synchronized(hiddenTabs) { hiddenTabs[id] = view }
                    val target = if (url.startsWith("https://")) url else HOME_URL
                    view.loadUrl(target)
                }
                clearDom(id)
                return "Opened background tab $id. Call browser_wait or browser_page_text to verify."
            }
            "switch" -> {
                val exists = synchronized(hiddenTabs) { hiddenTabs.containsKey(tabId) }
                if (!exists) return "Tab '$tabId' not found. Call browser_tabs with action=list."
                activateTab(tabId)
                return "Switched to background tab $tabId (DOM index preserved)."
            }
            "close" -> {
                val target = tabId.ifBlank { activeTab }
                synchronized(hiddenTabs) {
                    if (!hiddenTabs.containsKey(target)) return "Tab '$target' not found."
                    if (hiddenTabs.size == 1) return "Last tab cannot be closed; open a new tab first."
                    destroyView(hiddenTabs.remove(target)!!)
                }
                if (activeTab == target) activeTab = synchronized(hiddenTabs) { hiddenTabs.keys.last() }
                preferVisible = false
                clearDom(target)
                return "Closed background tab $target. Active tab: $activeTab."
            }
            else -> return "Unknown tabs action '$action'. Use list, new, switch or close."
        }
    }

    suspend fun show(context: Context, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val v = page(tab, useVisible = false) ?: return "Koi browser page open nahi hai."
        val url = withContext(Dispatchers.Main) { v.url.orEmpty() }
        if (!url.startsWith("https://")) return "Abhi koi HTTPS page open nahi hai."
        preferVisible = true
        JarvisBrowserBridge.open(url)
        return "Background browser tab $tab ka page screen par khul raha hai: $url. Ab aap dekh/continue kar sakte hain."
    }

    suspend fun hide(context: Context, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        preferVisible = false
        val v = ensureBackground(context, tab)
            ?: return "Background browser start nahi ho paaya."
        val url = withContext(Dispatchers.Main) { v.url.orEmpty() }
        return "Marcus wapas background browser tab $tab me hai (screen free): $url"
    }

    /** Visual/layout perception + on-device screenshot for one browser tab. */
    suspend fun visualReport(context: Context, tabId: String = ""): String {
        val tab = resolveTab(tabId.ifBlank { null })
        val pair = readyView(context, tab, allowVisible = tabId.isBlank()) ?: return "Background browser ready nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        val r = evaluate(pair.first, JS_VISUAL)
        if (!r.optBoolean("ok", false)) return "Visual report nahi ban paya: ${r.optString("error", "unknown")}"
        val shot = runCatching { captureScreenshot(context.applicationContext, pair.first, tab) }.getOrNull()
        return BrowserVision.render(BrowserVision.fromJson(r.toString())) +
            (shot?.let { "\nScreenshot saved on device: $it" } ?: "")
    }

    private suspend fun captureScreenshot(context: Context, view: WebView, tab: String): String? =
        withContext(Dispatchers.Main) {
            runCatching {
                val density = context.resources.displayMetrics.density
                val w = (360f * density).toInt().coerceAtLeast(240)
                val h = (740f * density).toInt().coerceAtLeast(400)
                val oldW = view.width
                val oldH = view.height
                view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, w, h)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
                try {
                    view.draw(Canvas(bmp))
                    val scale = (640f / w.toFloat()).coerceAtMost(1f)
                    val small = if (scale < 1f)
                        Bitmap.createScaledBitmap(bmp, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), true)
                    else bmp
                    try {
                        val out = java.io.ByteArrayOutputStream()
                        small.compress(Bitmap.CompressFormat.JPEG, 70, out)
                        val safe = tab.filter { it.isLetterOrDigit() || it == '-' }.take(40)
                        val file = java.io.File(context.filesDir, "marcus_browser_$safe.jpg")
                        java.io.FileOutputStream(file).use { it.write(out.toByteArray()) }
                        file.absolutePath
                    } finally {
                        if (small !== bmp) small.recycle()
                    }
                } finally {
                    bmp.recycle()
                    view.layout(0, 0, oldW.coerceAtLeast(1), oldH.coerceAtLeast(1))
                    view.requestLayout()
                }
            }.getOrNull()
        }

    /** Combined DOM + page-text scan for CAPTCHA, login, upload, payment or bot blocks. */
    suspend fun handoffScan(context: Context, tabId: String = ""): String {
        val dom = readDom(context, "", tabId)
        val text = pageText(context, 4000, tabId)
        val hit = BrowserHandoff.detect("$dom\n$text")
        return hit?.render() ?: "No login/CAPTCHA/upload/payment wall detected on this page."
    }

    private val JS_READ_DOM = """
        (function(){
          var sel = 'a[href],button,[role="button"],input,textarea,select,[contenteditable="true"],[role="textbox"],summary,label,[tabindex]';
          var nodes = Array.from(document.querySelectorAll(sel)).filter(function(el){
            var r = el.getBoundingClientRect(), st = getComputedStyle(el);
            return r.width > 4 && r.height > 4 && st.visibility !== 'hidden' && st.display !== 'none';
          }).slice(0, 100);
          window.__marcusNodes = nodes;
          var list = nodes.map(function(el, i){
            var t = (el.tagName||'').toLowerCase();
            var type = (el.getAttribute('type')||'').toLowerCase();
            var isPass = t === 'input' && (type === 'password' || (el.getAttribute('autocomplete')||'').toLowerCase().indexOf('password') >= 0);
            var isFile = t === 'input' && type === 'file';
            var raw = ((el.getAttribute('aria-label')||'') + ' ' + (el.innerText || el.value || el.getAttribute('placeholder') || '')).trim().replace(/\s+/g,' ').slice(0,120);
            var label = isPass ? '[password field — blocked]' : (isFile ? '[file upload — user required]' : raw);
            var opts = t === 'select' ? Array.from(el.options || []).slice(0,20).map(function(o){return o.value + ':' + o.text;}) : [];
            return { i:i+1, tag:t, type:type, label:label, href:(el.getAttribute('href')||'').slice(0,180), options:opts };
          });
          return JSON.stringify({ok:true, url:location.href, title:document.title, elements:list});
        })()
    """.trimIndent()

    private val JS_ACT = """
        (function(){
          var p = __PAYLOAD__;
          var nodes = window.__marcusNodes || [];
          function visible(el){
            if (!el) return false;
            var r = el.getBoundingClientRect(), st = getComputedStyle(el);
            return r.width > 2 && r.height > 2 && st.visibility !== 'hidden' && st.display !== 'none';
          }
          function findNode(){
            if (p.selector) {
              try { var s = document.querySelector(p.selector); if (visible(s)) return s; } catch(e) {}
              return null;
            }
            if (p.index && p.index > 0) return nodes[p.index - 1] || null;
            if (p.text) {
              var q = String(p.text).toLowerCase().trim();
              var all = Array.from(document.querySelectorAll('a[href],button,[role="button"],input,textarea,select,[contenteditable="true"],[role="textbox"],summary,label,[tabindex]')).filter(visible);
              var exact = all.find(function(el){ return ((el.getAttribute('aria-label')||'')+' '+(el.innerText||el.value||'')).trim().toLowerCase() === q; });
              if (exact) return exact;
              return all.find(function(el){ return ((el.getAttribute('aria-label')||'')+' '+(el.innerText||el.value||el.getAttribute('placeholder')||'')).trim().toLowerCase().indexOf(q) >= 0; }) || null;
            }
            return null;
          }
          var el = findNode();
          var act = p.action || '';
          var label = el ? ((el.getAttribute('aria-label')||'')+' '+(el.innerText||el.getAttribute('placeholder')||'')).trim().slice(0,140) : '';
          function blocked(el){
            if (!el) return '';
            var t = (el.tagName||'').toLowerCase(), type = (el.getAttribute('type')||'').toLowerCase();
            if (t === 'input' && type === 'password') return 'Refused: password field blocked.';
            if (t === 'input' && type === 'file') return 'File upload needs the user in the visible browser (browser dikhao).';
            return '';
          }
          if (act === 'scroll' && !el) {
            if (p.toBottom) window.scrollTo(0, document.body.scrollHeight);
            else window.scrollBy(0, (p.amount || 600) * (p.direction === 'up' ? -1 : 1));
            return JSON.stringify({ok:true, action:'scroll', y:window.scrollY});
          }
          if (act === 'press') {
            var target = document.activeElement || document.body;
            var key = p.key || 'Enter';
            var codes = {Enter:13, Tab:9, Escape:27, Backspace:8, ArrowDown:40, ArrowUp:38, ' ':32};
            var kc = codes[key] || 13;
            ['keydown','keypress','keyup'].forEach(function(ev){
              target.dispatchEvent(new KeyboardEvent(ev, {key:key, code:key, keyCode:kc, which:kc, bubbles:true, cancelable:true}));
            });
            if (key === 'Enter' && target.form && typeof target.form.requestSubmit === 'function') {
              try { target.form.requestSubmit(); } catch(e) {}
            }
            return JSON.stringify({ok:true, action:'press', key:key, label:label});
          }
          if (!el) return JSON.stringify({ok:false, error:'Element not found. Call browser_read_dom first or check selector/text.'});
          var b = blocked(el);
          if (b) return JSON.stringify({ok:false, error:b});
          if (act === 'click') { el.focus(); el.click(); return JSON.stringify({ok:true, action:'click', label:label}); }
          if (act === 'fill') {
            if (/(otp|password|passcode|cvv|pin|card number)/i.test(String(p.text||'') + ' ' + label))
              return JSON.stringify({ok:false, error:'Refused: looks like a password/OTP/PIN/card number.'});
            el.focus();
            if (el.isContentEditable) {
              document.execCommand('selectAll', false, null);
              document.execCommand('insertText', false, String(p.text||''));
            } else {
              var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
              var setter = Object.getOwnPropertyDescriptor(proto, 'value');
              if (setter) setter.set.call(el, String(p.text||'')); else el.value = String(p.text||'');
              el.dispatchEvent(new Event('input', {bubbles:true}));
              el.dispatchEvent(new Event('change', {bubbles:true}));
            }
            return JSON.stringify({ok:true, action:'fill', label:label});
          }
          if (act === 'select') {
            var val = String(p.value || '');
            var opt = Array.from(el.options || []).find(function(o){ return o.value === val || o.text.toLowerCase() === val.toLowerCase(); });
            if (!opt) return JSON.stringify({ok:false, error:'Option not found: ' + val});
            el.value = opt.value;
            el.dispatchEvent(new Event('input', {bubbles:true}));
            el.dispatchEvent(new Event('change', {bubbles:true}));
            return JSON.stringify({ok:true, action:'select', value:opt.value, label:label});
          }
          if (act === 'check') {
            var want = p.checked !== false;
            if (el.checked !== want) el.click();
            return JSON.stringify({ok:true, action:'check', checked:!!el.checked, label:label});
          }
          if (act === 'hover') {
            el.focus();
            ['mouseover','mouseenter','mousemove','focus'].forEach(function(ev){ el.dispatchEvent(new MouseEvent(ev, {bubbles:true})); });
            return JSON.stringify({ok:true, action:'hover', label:label});
          }
          if (act === 'scroll') {
            el.scrollIntoView({block:'center'});
            return JSON.stringify({ok:true, action:'scroll', label:label, y:window.scrollY});
          }
          return JSON.stringify({ok:false, error:'Unknown action: ' + act});
        })()
    """.trimIndent()

    private val JS_STATE = """
        (function(){ return JSON.stringify({ok:true, readyState:document.readyState, url:location.href, title:document.title}); })()
    """.trimIndent()

    private val JS_HAS_TEXT = """
        (function(){
          var p = __PAYLOAD__;
          var body = (document.querySelector('main') || document.body || document.documentElement);
          var text = (body.innerText || '').replace(/\s+/g,' ').trim();
          var i = text.toLowerCase().indexOf(String(p.text||'').toLowerCase());
          if (i < 0) return JSON.stringify({ok:false, url:location.href});
          return JSON.stringify({ok:true, url:location.href, snippet:text.slice(Math.max(0, i-80), i+180)});
        })()
    """.trimIndent()

    private val JS_PAGE_TEXT = """
        (function(){
          var root = document.querySelector('main') || document.body || document.documentElement;
          return JSON.stringify({ok:true, url:location.href, title:document.title,
            readyState:document.readyState, text:((root && root.innerText) || '').trim().slice(-16000)});
        })()
    """.trimIndent()

    private val JS_FIND = """
        (function(){
          var p = __PAYLOAD__;
          var q = String(p.text||'').toLowerCase();
          var text = ((document.querySelector('main') || document.body || document.documentElement).innerText || '').replace(/\s+/g,' ').trim();
          var snippets = [], idx = text.toLowerCase().indexOf(q), count = 0;
          while (idx >= 0 && count < 8) {
            snippets.push(text.slice(Math.max(0, idx-90), idx+q.length+140));
            count++;
            idx = text.toLowerCase().indexOf(q, idx + Math.max(1, q.length));
          }
          return JSON.stringify({ok:true, url:location.href, count:count, snippets:snippets});
        })()
    """.trimIndent()

    private val JS_EXTRACT = """
        (function(){
          var p = __PAYLOAD__, k = p.kind || 'links', out = [];
          if (k === 'links') {
            out = Array.from(document.querySelectorAll('a[href]')).slice(0,60)
              .map(function(a){ return (a.innerText||a.getAttribute('aria-label')||'').trim().slice(0,80) + ' -> ' + a.href; });
          } else if (k === 'headings') {
            out = Array.from(document.querySelectorAll('h1,h2,h3')).slice(0,50)
              .map(function(h){ return h.tagName + ': ' + (h.innerText||'').trim().slice(0,160); });
          } else if (k === 'forms') {
            out = Array.from(document.querySelectorAll('form')).slice(0,20).map(function(f, i){
              var fields = Array.from(f.querySelectorAll('input,textarea,select')).slice(0,25).map(function(el){
                return (el.tagName||'').toLowerCase() + ':' + (el.getAttribute('name')||el.getAttribute('id')||el.getAttribute('placeholder')||'') +
                  '[' + (el.getAttribute('type')||el.tagName||'') + ']';
              });
              return 'Form #' + (i+1) + ' action=' + (f.getAttribute('action')||'') + ' fields=' + fields.join(', ');
            });
          } else if (k === 'tables') {
            out = Array.from(document.querySelectorAll('table')).slice(0,10).map(function(t, i){
              var rows = Array.from(t.querySelectorAll('tr')).slice(0,12).map(function(r){
                return Array.from(r.querySelectorAll('th,td')).map(function(c){return (c.innerText||'').trim().slice(0,60);}).join(' | ');
              });
              return 'Table #' + (i+1) + ':\n' + rows.join('\n');
            });
          } else {
            out = [((document.querySelector('main') || document.body || document.documentElement).innerText || '').trim().slice(0,12000)];
          }
          return JSON.stringify({ok:true, data:out.join('\n').slice(0,16000)});
        })()
    """.trimIndent()

    private val JS_VISUAL = """
        (function(){
          var vw = window.innerWidth || 360, vh = window.innerHeight || 740;
          var nodes = Array.from(document.querySelectorAll('body *')).filter(function(el){
            var r = el.getBoundingClientRect(), st = getComputedStyle(el);
            return r.width > 4 && r.height > 4 && st.visibility !== 'hidden' && st.display !== 'none';
          });
          var visible = nodes.slice(0, 120).map(function(el){
            var r = el.getBoundingClientRect();
            var txt = (el.innerText || el.getAttribute('aria-label') || '').trim().replace(/\\s+/g,' ').slice(0,60);
            return { tag:el.tagName.toLowerCase(), text:txt, x:Math.round(r.left), y:Math.round(r.top),
              w:Math.round(r.width), h:Math.round(r.height),
              offscreen: r.bottom < 0 || r.top > vh || r.right < 0 || r.left > vw };
          });
          var imgs = Array.from(document.images || []).slice(0,40);
          var broken = imgs.filter(function(i){ return i.complete && i.naturalWidth === 0; }).length;
          var text = ((document.querySelector('main') || document.body || document.documentElement).innerText || '').trim();
          return JSON.stringify({ok:true, url:location.href, title:document.title, viewport:vw+'x'+vh,
            scrollY:Math.round(window.scrollY), pageHeight:Math.round(document.body.scrollHeight),
            visibleTextChars:text.length, visibleNodes:visible.length, images:imgs.length,
            brokenImages:broken, elements:visible, snippet:text.slice(0,600)});
        })()
    """.trimIndent()
}
