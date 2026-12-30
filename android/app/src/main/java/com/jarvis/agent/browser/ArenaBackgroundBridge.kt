package com.jarvis.agent.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.service.FloatingChatHeadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Background Arena AI bridge.
 *
 * Keeps ONE hidden WebView attached to Jarvis's existing overlay window
 * (TYPE_APPLICATION_OVERLAY, FLAG_NOT_FOCUSABLE), sharing the same WebView
 * cookie profile as the visible Jarvis personal browser. The user logs into
 * Arena once in the visible browser; after that Marcus can submit prompts and
 * report Arena's status from chat without taking over the phone screen.
 *
 * DOM selectors are intentionally adaptive (Arena's markup can change) and
 * every status is reported honestly — never "done" until a new reply is read.
 */
object ArenaBackgroundBridge {
    private const val ARENA_URL = "https://arena.ai"
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private const val PAGE_TIMEOUT_MS = 25_000L
    private const val REPLY_TIMEOUT_MS = 120_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var webView: WebView? = null
    @Volatile private var activeJob: Job? = null

    /** Attaches the hidden WebView to the overlay root; must be called on the main thread. */
    @SuppressLint("SetJavaScriptEnabled")
    fun ensureWebView(context: Context): WebView? {
        webView?.let { return it }
        val root = FloatingChatHeadService.overlayRoot() ?: return null
        val app = context.applicationContext
        val view = WebView(app).apply {
            // 1×1 transparent view: laid out and attached to a real window so JS
            // and network run, but never visible, focusable or touchable.
            alpha = 0f
            isFocusable = false
            isClickable = false
            layoutParams = FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.START)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                setSupportZoom(false)
                allowFileAccess = false
                allowContentAccess = false
                setGeolocationEnabled(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                userAgentString = USER_AGENT
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean {
                    // Allow HTTPS (arena.ai + GitHub OAuth redirects), block everything else.
                    return request.url.scheme != "https"
                }
            }
            webChromeClient = object : WebChromeClient() {
                // Never show a dialog from a hidden window.
                override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                    result.cancel(); return true
                }
                override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                    result.cancel(); return true
                }
                override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                    request.deny()
                }
            }
            setBackgroundColor(Color.TRANSPARENT)
        }
        runCatching {
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
            root.addView(view, view.layoutParams)
            webView = view
            BrowserDomController.attachBackground(view)
            view.loadUrl(ARENA_URL)
        }.onFailure {
            MarcusLogStore.append("Arena background WebView attach failed: ${it.message}")
            return null
        }
        return view
    }

    /** Called by FloatingChatHeadService.onDestroy before the overlay window is removed. */
    fun detach() {
        activeJob?.cancel()
        activeJob = null
        webView?.let { view ->
            BrowserDomController.detach(view)
            runCatching {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
            }
        }
        webView = null
    }

    /** Starts a background submission and returns immediately with the initial status. */
    fun enqueue(context: Context, prompt: String): ArenaStatus {
        val initial = ArenaStatus(
            state = ArenaState.SENDING,
            prompt = prompt,
            url = ARENA_URL,
            atMillis = System.currentTimeMillis()
        )
        ArenaStatusStore.save(context, initial)
        activeJob?.cancel()
        activeJob = scope.launch {
            submitInternal(context.applicationContext, prompt)
        }
        return initial
    }

    /** Reads saved status and refreshes it from the live page if a reply arrived. */
    suspend fun status(context: Context): ArenaStatus {
        val saved = ArenaStatusStore.load(context)
        val view = webView ?: return saved
        if (saved.state != ArenaState.WAITING && saved.state != ArenaState.SENDING) return saved
        val result = runCatching { evaluate(view, JS_READ_REPLY) }.getOrNull() ?: return saved
        val reply = result.optString("text", "")
        val count = result.optInt("count", 0)
        val url = result.optString("url", saved.url)
        if (count > 0 && reply.length > saved.reply.length + 20 && reply.contains(saved.prompt.take(12), ignoreCase = true).not()) {
            val done = saved.copy(
                state = ArenaState.DONE,
                reply = reply.take(4_000),
                url = url,
                atMillis = System.currentTimeMillis()
            )
            ArenaStatusStore.save(context, done)
            return done
        }
        return saved.copy(url = url)
    }

    private suspend fun submitInternal(context: Context, prompt: String) {
        val view = ensureWebView(context)
        if (view == null) {
            ArenaStatusStore.save(
                context,
                ArenaStatus(
                    state = ArenaState.NEEDS_LOGIN,
                    prompt = prompt,
                    detail = "Jarvis island overlay is off; enable it in Settings → Island, or open Jarvis Browser to log into Arena.",
                    atMillis = System.currentTimeMillis()
                )
            )
            return
        }

        // Wait until Arena (or an OAuth redirect) finishes loading.
        val deadline = System.currentTimeMillis() + PAGE_TIMEOUT_MS
        var ready: JSONObject? = null
        while (System.currentTimeMillis() < deadline) {
            ready = runCatching { evaluate(view, JS_READY) }.getOrNull()
            val state = ready?.optString("readyState", "")
            val url = ready?.optString("url", "")
            if (state == "complete" && url.orEmpty().startsWith("https://")) break
            delay(700)
        }
        val info = ready ?: JSONObject()
        val url = info.optString("url", ARENA_URL)
        if (info.optBoolean("loginPage", false) || !info.optBoolean("hasComposer", false)) {
            ArenaStatusStore.save(
                context,
                ArenaStatus(
                    state = ArenaState.NEEDS_LOGIN,
                    prompt = prompt,
                    url = url,
                    detail = "Arena login needed or composer not visible; open Jarvis Browser → arena.ai and sign in with GitHub once.",
                    atMillis = System.currentTimeMillis()
                )
            )
            return
        }

        val send = runCatching { evaluate(view, JS_FILL_AND_SEND.format(JSONObject.quote(prompt))) }.getOrNull()
        if (send == null || !send.optBoolean("ok", false)) {
            ArenaStatusStore.save(
                context,
                ArenaStatus(
                    state = ArenaState.ERROR,
                    prompt = prompt,
                    url = url,
                    detail = send?.optString("reason", "Could not find Arena prompt box") ?: "Page script error",
                    atMillis = System.currentTimeMillis()
                )
            )
            return
        }

        val baseline = runCatching { evaluate(view, JS_READ_REPLY) }.getOrNull()?.optString("text", "").orEmpty()
        ArenaStatusStore.save(
            context,
            ArenaStatus(
                state = ArenaState.WAITING,
                prompt = prompt,
                url = url,
                atMillis = System.currentTimeMillis()
            )
        )

        val replyDeadline = System.currentTimeMillis() + REPLY_TIMEOUT_MS
        while (System.currentTimeMillis() < replyDeadline) {
            delay(2_000)
            val page = runCatching { evaluate(view, JS_READ_REPLY) }.getOrNull() ?: continue
            val text = page.optString("text", "")
            val count = page.optInt("count", 0)
            if (count > 0 && text.length > baseline.length + 20) {
                ArenaStatusStore.save(
                    context,
                    ArenaStatus(
                        state = ArenaState.DONE,
                        prompt = prompt,
                        reply = text.take(4_000),
                        url = page.optString("url", url),
                        atMillis = System.currentTimeMillis()
                    )
                )
                return
            }
            if (page.optString("url", "").contains("login", ignoreCase = true)) {
                ArenaStatusStore.save(
                    context,
                    ArenaStatus(
                        state = ArenaState.NEEDS_LOGIN,
                        prompt = prompt,
                        detail = "Arena session expired during the request; log in again in Jarvis Browser.",
                        atMillis = System.currentTimeMillis()
                    )
                )
                return
            }
        }
        // Still waiting: never claim completion.
        ArenaStatusStore.save(
            context,
            ArenaStatus(
                state = ArenaState.WAITING,
                prompt = prompt,
                detail = "Arena ne abhi tak naya jawab nahi dikhaya; status baad me check karo.",
                atMillis = System.currentTimeMillis()
            )
        )
    }

    private suspend fun evaluate(view: WebView, script: String): JSONObject = withContext(Dispatchers.Main) {
        val deferred = kotlinx.coroutines.CompletableDeferred<String>()
        handler.post {
            runCatching { view.evaluateJavascript(script) { deferred.complete(it ?: "{}") } }
                .onFailure { deferred.complete("{}") }
        }
        val raw = deferred.await()
        runCatching { JSONObject(raw.removePrefix("null").ifBlank { "{}" }) }.getOrDefault(JSONObject())
    }

    private val JS_READY = """
        (function(){
          var inputs = Array.from(document.querySelectorAll('textarea, [contenteditable="true"], [role="textbox"]'))
            .filter(function(el){ var r = el.getBoundingClientRect();
              return r.width > 80 && r.height > 18 && getComputedStyle(el).visibility !== 'hidden'; });
          return JSON.stringify({
            readyState: document.readyState,
            url: location.href,
            title: document.title,
            hasComposer: inputs.length > 0,
            loginPage: /login|signin|sign-in|auth|oauth/i.test(location.href)
          });
        })()
    """.trimIndent()

    private val JS_FILL_AND_SEND = """
        (function(){
          var prompt = %s;
          var inputs = Array.from(document.querySelectorAll('textarea, [contenteditable="true"], [role="textbox"]'))
            .filter(function(el){ var r = el.getBoundingClientRect();
              return r.width > 80 && r.height > 18 && getComputedStyle(el).visibility !== 'hidden'; });
          if (!inputs.length) return JSON.stringify({ok:false, reason:'Arena prompt box not found'});
          var el = inputs[inputs.length - 1];
          el.focus();
          if (el.isContentEditable) {
            document.execCommand('selectAll', false, null);
            document.execCommand('insertText', false, prompt);
            if ((el.innerText || '').indexOf(prompt.slice(0, 10)) < 0) {
              el.textContent = prompt;
              el.dispatchEvent(new InputEvent('input', {bubbles:true, data:prompt}));
            }
          } else {
            var setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
            setter.call(el, prompt);
            el.dispatchEvent(new Event('input', {bubbles:true}));
            el.dispatchEvent(new Event('change', {bubbles:true}));
          }
          var buttons = Array.from(document.querySelectorAll('button, [role="button"]')).filter(function(b){
            var label = ((b.getAttribute('aria-label')||'') + ' ' + (b.getAttribute('title')||'') + ' ' + (b.innerText||'')).toLowerCase();
            var r = b.getBoundingClientRect();
            return r.width > 10 && r.height > 10 && (label.indexOf('send') >= 0 || label.indexOf('submit') >= 0 || label.indexOf('bhej') >= 0);
          });
          if (buttons.length) { buttons[buttons.length - 1].click(); return JSON.stringify({ok:true, via:'button'}); }
          el.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));
          return JSON.stringify({ok:true, via:'enter'});
        })()
    """.trimIndent()

    private val JS_READ_REPLY = """
        (function(){
          var nodes = Array.from(document.querySelectorAll('[data-testid*="assistant"], [data-role="assistant"], [aria-label*="assistant"], .markdown, .prose, [class*="assistant"]'))
            .map(function(el){ return (el.innerText || '').trim(); })
            .filter(function(t){ return t.length > 8; });
          var text = nodes.length ? nodes[nodes.length - 1] : ((document.querySelector('main') || document.body).innerText || '').trim();
          return JSON.stringify({ok:true, count:nodes.length, text:text.slice(-6000), url:location.href});
        })()
    """.trimIndent()
}
