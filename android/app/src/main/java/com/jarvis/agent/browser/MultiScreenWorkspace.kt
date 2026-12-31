package com.jarvis.agent.browser

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.speech.RecognizerIntent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jarvis.agent.MarcusColors
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.service.DeviceActionExecutor
import com.jarvis.agent.service.MarcusAccessibilityService
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import java.util.Locale

/**
 * Android ViewGroup that keeps up to 6 live WebViews (or app readout tiles)
 * attached and simply re-lays them out when Saif expands/shrinks/t swaps panes.
 * Repositioning instead of recreating avoids page reloads and parent conflicts.
 */
private class PaneHost(context: Context) : ViewGroup(context) {
    private val children = mutableMapOf<String, View>()
    private var rects: Map<String, MultiWindowLogic.Rect> = emptyMap()
    private var headerPx = 0

    fun sync(
        panes: List<MultiWindowLogic.Pane>,
        create: (MultiWindowLogic.Pane) -> View,
        rects: Map<String, MultiWindowLogic.Rect>,
        headerPx: Int
    ) {
        val wanted = panes.map { it.id }.toSet()
        (children.keys - wanted).forEach { id -> removeView(children.remove(id)) }
        panes.forEach { p ->
            if (!children.containsKey(p.id)) {
                val v = create(p).apply { layoutParams = LayoutParams(0, 0) }
                children[p.id] = v
                addView(v)
            }
        }
        this.rects = rects
        this.headerPx = headerPx
        requestLayout()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(w, h)
        for ((id, v) in children) {
            val r = rects[id] ?: continue
            val vh = (r.h - headerPx).coerceAtLeast(1)
            v.measure(
                MeasureSpec.makeMeasureSpec(r.w.coerceAtLeast(1), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(vh, MeasureSpec.EXACTLY)
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for ((id, v) in children) {
            val rect = rects[id] ?: continue
            val vh = (rect.h - headerPx).coerceAtLeast(1)
            v.layout(rect.x, rect.y + headerPx, rect.x + rect.w, rect.y + headerPx + vh)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createPaneWebView(context: Context, pane: MultiWindowLogic.Pane): WebView {
    val app = context.applicationContext
    return WebView(app).apply {
        setBackgroundColor(Color.WHITE)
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
            userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.scheme != "https"
            override fun onPageFinished(view: WebView, url: String) {
                if (url.startsWith("https://")) JarvisBrowserStore.recordHistory(app, view.title.orEmpty(), url, false)
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(v: WebView, url: String, message: String, result: JsResult): Boolean {
                result.cancel(); return true
            }
            override fun onJsConfirm(v: WebView, url: String, message: String, result: JsResult): Boolean {
                result.cancel(); return true
            }
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(this, true) }
        loadUrl(pane.url.ifBlank { JarvisBrowserResolver.HOME_URL })
    }
}

private fun createAppTile(context: Context, pane: MultiWindowLogic.Pane): TextView =
    TextView(context.applicationContext).apply {
        setBackgroundColor(Color.parseColor("#141B29"))
        setTextColor(Color.parseColor("#E8EEF8"))
        textSize = 13f
        setPadding(24, 24, 24, 24)
        val readout = runCatching { MarcusAccessibilityService.instance?.screenSnapshot() }.getOrNull().orEmpty().take(600)
        text = "${pane.app}\n\n" +
            "Android dusre app ki live screen is window ke andar embed nahi kar deta.\n" +
            "'Kholun' dabao ya bolo '${pane.app} kholo' — asli app front par aa jayegi.\n\n" +
            (if (readout.isBlank()) "Abhi live screen text unavailable hai (Accessibility?)."
             else "Abhi ka screen readout:\n$readout")
        setOnClickListener {
            runCatching { DeviceActionExecutor(context.applicationContext).openApp(pane.app) }
        }
    }

/**
 * Marcus multi-screen workspace: up to 6 live in-app browser tab panes + phone
 * app tiles, expand/shrink/grid/switch with one tap or voice. Routine layout
 * work is deterministic and local (0 Brain tokens). Nudge is untouched.
 */
@Composable
fun MultiScreenWorkspace(
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val palette = MarcusColors.current
    var panes by remember { mutableStateOf(MultiWindowStore.load(context)) }
    var notice by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var addText by remember { mutableStateOf("") }
    var addAsApp by remember { mutableStateOf(false) }
    val host = remember { PaneHost(context) }

    fun applyCommand(command: MultiWindowLogic.Command) {
        val msg = MultiScreenBridge.dispatch(context, command)
        panes = MultiWindowStore.load(context)
        notice = msg
    }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
        if (spoken.isNotBlank()) {
            val cmd = MultiWindowLogic.parseVoice(spoken)
            if (cmd != null) applyCommand(cmd)
            else notice = "Bola: \"$spoken\". Screen command bolo: 'naya screen <url>', 'app screen <name>', 'screen expand', 'sab screen chhote karo'."
        }
    }

    LaunchedEffect(Unit) {
        MultiScreenBridge.request.collect {
            panes = MultiWindowStore.load(context)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Pane WebViews stay alive inside host; host is disposed with the composable.
        }
    }

    Column(Modifier.fillMaxSize().background(ComposeColor(0xFF0C1019))) {
        Row(
            modifier = Modifier.fillMaxWidth().background(ComposeColor(0xFF151D2C)).padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Multi-Screen ${panes.size}/${MultiWindowLogic.MAX_PANES}", color = palette.text, fontWeight = FontWeight.Medium, fontSize = 13.sp)
            Spacer(Modifier.width(6.dp))
            IconButton(onClick = { applyCommand(MultiWindowLogic.Command.Tile()) }) {
                Icon(Icons.Default.GridView, contentDescription = "Grid", tint = palette.text)
            }
            IconButton(onClick = { adding = !adding }) {
                Icon(Icons.Default.Add, contentDescription = "Add screen", tint = palette.text)
            }
            IconButton(onClick = {
                runCatching {
                    voiceLauncher.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Bolo: naya screen <url>, app screen <name>, screen expand, screen band karo")
                    })
                }.onFailure { notice = "Voice input unavailable: ${it.message?.take(100)}" }
            }) {
                Icon(Icons.Default.Mic, contentDescription = "Voice add screen", tint = palette.text)
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Close workspace", tint = palette.text)
            }
        }
        if (notice.isNotBlank()) {
            Text(notice, color = palette.mutedText, fontSize = 10.sp,
                modifier = Modifier.fillMaxWidth().background(ComposeColor(0xFF111827)).padding(horizontal = 10.dp, vertical = 3.dp)
                    .clickable { notice = "" })
        }
        if (adding) {
            Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = addText,
                    onValueChange = { addText = it },
                    placeholder = { Text(if (addAsApp) "App name e.g. WhatsApp" else "URL ya search", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (addText.isNotBlank()) {
                            applyCommand(if (addAsApp) MultiWindowLogic.Command.AddApp(addText.trim())
                            else MultiWindowLogic.Command.AddWeb(addText.trim()))
                            addText = ""; adding = false
                        }
                    })
                )
                Spacer(Modifier.width(4.dp))
                Button(onClick = { addAsApp = !addAsApp }) { Text(if (addAsApp) "App" else "Web", fontSize = 11.sp) }
                Spacer(Modifier.width(4.dp))
                Button(onClick = {
                    if (addText.isNotBlank()) {
                        applyCommand(if (addAsApp) MultiWindowLogic.Command.AddApp(addText.trim())
                        else MultiWindowLogic.Command.AddWeb(addText.trim()))
                        addText = ""; adding = false
                    }
                }) { Text("Jodo", fontSize = 11.sp) }
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxSize().weight(1f)) {
            val wPx = with(density) { maxWidth.toPx() }.toInt()
            val hPx = with(density) { maxHeight.toPx() }.toInt()
            val headerPx = with(density) { 34.dp.toPx() }.toInt()
            val rects = remember(panes, wPx, hPx, headerPx) {
                MultiWindowLogic.layout(panes, wPx, hPx, headerPx)
            }
            LaunchedEffect(panes, rects, headerPx) {
                host.sync(
                    panes,
                    create = { p ->
                        if (p.kind == MultiWindowLogic.Kind.WEB) createPaneWebView(context, p)
                        else createAppTile(context, p)
                    },
                    rects = rects,
                    headerPx = headerPx
                )
            }
            AndroidView(factory = { host }, modifier = Modifier.fillMaxSize())
            panes.forEach { p ->
                val rect = rects[p.id] ?: return@forEach
                val rw = with(density) { rect.w.toDp() }
                val rh = with(density) { rect.h.toDp() }
                Column(
                    modifier = Modifier.offset { IntOffset(rect.x, rect.y) }.size(rw, rh)
                        .border(1.dp, ComposeColor(0xFF2E3B55), RoundedCornerShape(4.dp))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(34.dp)
                            .background(if (p.expanded) ComposeColor(0xFF223552) else ComposeColor(0xFF1A2436))
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${p.id.uppercase(Locale.US)} · ${p.title.take(if (p.expanded) 44 else 22)}",
                            color = palette.text, fontSize = 10.sp, fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f).clickable { applyCommand(MultiWindowLogic.Command.Switch(p.id)) }
                        )
                        IconButton(onClick = {
                            applyCommand(if (p.expanded) MultiWindowLogic.Command.Shrink(p.id) else MultiWindowLogic.Command.Expand(p.id))
                        }, modifier = Modifier.size(26.dp)) {
                            Icon(
                                if (p.expanded) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                contentDescription = "Expand or shrink", tint = palette.text, modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(onClick = { applyCommand(MultiWindowLogic.Command.Close(p.id)) }, modifier = Modifier.size(26.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Close pane", tint = palette.text, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
        }
    }
}
