package com.jarvis.agent.browser

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import com.jarvis.agent.agentic.AgentApprovals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real DOM computer-use for Jarvis's in-app WebView (and the hidden Arena
 * WebView). Numbered elements come from browser_read_dom; click/fill act on
 * that same index in the same page. HTTPS-only, password/OTP inputs refused,
 * and anything that sends/pays/submits/deletes asks for heads-up Allow.
 *
 * Results are honest hand-offs ("Clicked #N") — the caller must verify with
 * browser_page_text / browser_read_dom before claiming an action succeeded.
 */
object BrowserDomController {
    @Volatile private var visible: WebView? = null
    @Volatile private var background: WebView? = null
    @Volatile private var lastElements: JSONArray = JSONArray()
    @Volatile private var lastUrl: String = ""
    private val handler = Handler(Looper.getMainLooper())
    private val sensitive = Regex(
        """\b(send|bhej|pay|payment|upi|buy|order|checkout|book|confirm|submit|post|publish|delete|remove|transfer|subscribe|purchase|donate|apply|call)\b""",
        RegexOption.IGNORE_CASE
    )
    private val secretWord = Regex("""\b(password|passcode|otp|pin|cvv|card number)\b""", RegexOption.IGNORE_CASE)

    fun attach(view: WebView) { visible = view }
    fun attachBackground(view: WebView) { background = view }
    fun detach(view: WebView) {
        if (visible === view) visible = null
        if (background === view) background = null
        if (visible == null && background == null) { lastElements = JSONArray(); lastUrl = "" }
    }

    private fun page(): WebView? = visible ?: background
    fun hasPage(): Boolean = page() != null

    @SuppressLint("SetJavaScriptEnabled")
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

    private suspend fun readyView(): Pair<WebView, JSONObject>? {
        val v = page() ?: return null
        val url = withContext(Dispatchers.Main) { v.url.orEmpty() }
        if (!url.startsWith("https://")) {
            return v to JSONObject().put("ok", false).put("error", "Refused: only HTTPS pages are controllable.")
        }
        return v to JSONObject()
    }

    suspend fun navigate(url: String): String {
        val clean = url.trim()
        if (!clean.startsWith("https://")) return "Refused: only HTTPS URLs are allowed in Jarvis Browser."
        if (visible == null) {
            JarvisBrowserBridge.open(clean)
            repeat(12) {
                if (visible != null) return@repeat
                delay(300)
            }
        }
        val v = visible ?: return "Jarvis Browser did not open — try 'browser kholo' first."
        withContext(Dispatchers.Main) { v.loadUrl(clean) }
        delay(900)
        return "Opened $clean in Jarvis Browser. Call browser_page_text to verify."
    }

    suspend fun readDom(): String {
        val pair = readyView() ?: return "Browser open nahi hai — pehle 'browser kholo' ya 'browser me ...' bolo."
        if (pair.second.has("error")) return pair.second.optString("error")
        val r = evaluate(pair.first, JS_READ_DOM)
        if (!r.optBoolean("ok", false)) return "Could not read page elements: ${r.optString("error", "unknown")}"
        val url = r.optString("url", "")
        if (url != lastUrl) lastElements = JSONArray()
        lastUrl = url
        lastElements = r.optJSONArray("elements") ?: JSONArray()
        val lines = (0 until lastElements.length()).map { i ->
            val e = lastElements.optJSONObject(i) ?: return@map ""
            "#${e.optInt("i")} ${e.optString("tag")} ${e.optString("label")}${e.optString("href").takeIf { it.isNotBlank() }?.let { " [$it]" } ?: ""}"
        }.filter { it.isNotBlank() }
        return "URL: $url\nTitle: ${r.optString("title")}\nElements (${lines.size}):\n" +
            (lines.joinToString("\n").take(7000).ifBlank { "(no visible interactive elements)" })
    }

    private suspend fun labelAt(index: Int): String {
        if (index < 1 || index > lastElements.length()) return ""
        return lastElements.optJSONObject(index - 1)?.optString("label", "").orEmpty()
    }

    suspend fun click(index: Int, label: String): String {
        val pair = readyView() ?: return "Browser open nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        if (index < 1 || index > lastElements.length()) {
            return "Index #$index not found — call browser_read_dom first (${lastElements.length()} elements)."
        }
        val elLabel = labelAt(index)
        if (elLabel.contains("[password")) return "Refused: that is a password field."
        val text = "$label $elLabel".take(200)
        if (sensitive.containsMatchIn(text) &&
            !AgentApprovals.ask(
                pair.first.context.applicationContext,
                "Marcus click kare?",
                "\"${text.trim()}\" pe click — ye kuch bhej/confirm kar sakta hai."
            )
        ) return "User did not allow this click."
        val r = evaluate(pair.first, JS_CLICK.replace("__INDEX__", (index - 1).toString()))
        return if (r.optBoolean("ok", false)) "Clicked #$index ($text). Call browser_page_text to verify."
        else "Click #$index failed: ${r.optString("error", "element unavailable")}"
    }

    suspend fun fill(index: Int, text: String): String {
        val pair = readyView() ?: return "Browser open nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        if (index < 1 || index > lastElements.length()) {
            return "Index #$index not found — call browser_read_dom first (${lastElements.length()} elements)."
        }
        val elLabel = labelAt(index)
        if (elLabel.contains("[password") || secretWord.containsMatchIn(elLabel) || secretWord.containsMatchIn(text)) {
            return "Refused: password/OTP/PIN fields and secrets are never typed."
        }
        if (sensitive.containsMatchIn(elLabel) &&
            !AgentApprovals.ask(
                pair.first.context.applicationContext,
                "Marcus type kare?",
                "\"${elLabel.take(140)}\" me likhna — ye kuch bhej/submit kar sakta hai."
            )
        ) return "User did not allow this input."
        val payload = JSONObject().put("index", index - 1).put("text", text.take(4000)).toString()
        val r = evaluate(pair.first, JS_FILL.replace("__PAYLOAD__", payload))
        return if (r.optBoolean("ok", false)) "Typed into #$index. Call browser_page_text to verify."
        else "Typing into #$index failed: ${r.optString("error", "element unavailable")}"
    }

    suspend fun scroll(direction: String): String {
        val pair = readyView() ?: return "Browser open nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        evaluate(pair.first, JS_SCROLL.replace("__DELTA__", if (direction.equals("up", true)) "-700" else "700"))
        return "Scrolled $direction. Call browser_page_text to verify."
    }

    suspend fun pageText(): String {
        val pair = readyView() ?: return "Browser open nahi hai."
        if (pair.second.has("error")) return pair.second.optString("error")
        val r = evaluate(pair.first, JS_PAGE_TEXT)
        if (!r.optBoolean("ok", false)) return "Could not read page text."
        return "URL: ${r.optString("url")}\nTitle: ${r.optString("title")}\nText:\n${r.optString("text").take(8000)}"
    }

    private val JS_READ_DOM = """
        (function(){
          var sel = 'a[href],button,[role="button"],input,textarea,select,[contenteditable="true"],[role="textbox"]';
          var nodes = Array.from(document.querySelectorAll(sel)).filter(function(el){
            var r = el.getBoundingClientRect(), st = getComputedStyle(el);
            return r.width > 4 && r.height > 4 && st.visibility !== 'hidden' && st.display !== 'none';
          }).slice(0, 80);
          window.__marcusNodes = nodes;
          var list = nodes.map(function(el, i){
            var t = (el.tagName||'').toLowerCase();
            var isPass = t === 'input' && ((el.getAttribute('type')||'text').toLowerCase() === 'password' ||
              (el.getAttribute('autocomplete')||'').toLowerCase().indexOf('password') >= 0);
            var label = ((el.getAttribute('aria-label')||'') + ' ' + (el.innerText || el.value || el.getAttribute('placeholder') || '')).trim().replace(/\s+/g,' ').slice(0,120);
            return { i:i+1, tag:t, label: isPass ? '[password field — blocked]' : label, href:(el.getAttribute('href')||'').slice(0,180) };
          });
          return JSON.stringify({ok:true, url:location.href, title:document.title, elements:list});
        })()
    """.trimIndent()

    private val JS_CLICK = """
        (function(){
          var el = (window.__marcusNodes || [])[__INDEX__];
          if (!el) return JSON.stringify({ok:false, error:'Element list changed; call browser_read_dom again'});
          el.click();
          return JSON.stringify({ok:true});
        })()
    """.trimIndent()

    private val JS_FILL = """
        (function(){
          var payload = __PAYLOAD__;
          var el = (window.__marcusNodes || [])[payload.index];
          if (!el) return JSON.stringify({ok:false, error:'Element list changed; call browser_read_dom again'});
          if (el.tagName === 'INPUT' && (el.getAttribute('type')||'').toLowerCase() === 'password')
            return JSON.stringify({ok:false, error:'Password field blocked'});
          el.focus();
          if (el.isContentEditable) {
            document.execCommand('selectAll', false, null);
            document.execCommand('insertText', false, payload.text);
          } else {
            var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            var setter = Object.getOwnPropertyDescriptor(proto, 'value');
            if (setter) setter.set.call(el, payload.text); else el.value = payload.text;
            el.dispatchEvent(new Event('input', {bubbles:true}));
            el.dispatchEvent(new Event('change', {bubbles:true}));
          }
          return JSON.stringify({ok:true});
        })()
    """.trimIndent()

    private val JS_SCROLL = """
        (function(){ window.scrollBy(0, __DELTA__); return JSON.stringify({ok:true}); })()
    """.trimIndent()

    private val JS_PAGE_TEXT = """
        (function(){
          var root = document.querySelector('main') || document.body;
          return JSON.stringify({ok:true, url:location.href, title:document.title, text:((root && root.innerText) || '').trim().slice(-12000)});
        })()
    """.trimIndent()
}
