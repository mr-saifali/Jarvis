package com.jarvis.agent.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.jarvis.agent.MarcusColors
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import com.jarvis.agent.marcusSafeInsetPadding

/**
 * Jarvis personal browser — an in-app WebView so Marcus can open and read the
 * whole web without handing the user off to another browser. History and
 * bookmarks stay on this phone; private mode never records history.
 */
@Composable
fun JarvisBrowserScreen(
    initialQuery: String = "",
    voiceLanguage: String = "en-US",
    onRequestMicPermission: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val palette = MarcusColors.current
    val scope = rememberCoroutineScope()
    val brainApi = remember(context) { MarcusApiClient(MarcusConfig(context)) }

    var tabs by rememberSaveable { mutableStateOf(listOf("tab-1")) }
    var activeTab by rememberSaveable { mutableStateOf("tab-1") }
    var addressText by rememberSaveable { mutableStateOf("") }
    var currentUrl by rememberSaveable { mutableStateOf(JarvisBrowserResolver.HOME_URL) }
    var currentTitle by rememberSaveable { mutableStateOf("Jarvis Browser") }
    var progress by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var privateMode by rememberSaveable { mutableStateOf(false) }
    val privateModeState = remember { mutableStateOf(privateMode) }.apply { value = privateMode }
    var showLibrary by remember { mutableStateOf(false) }
    var showInspect by remember { mutableStateOf(false) }
    var libraryTab by remember { mutableIntStateOf(0) }
    var libraryTick by remember { mutableIntStateOf(0) }
    var bookmarked by remember { mutableStateOf(false) }

    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    val tabStates = remember { mutableMapOf<String, Bundle>() }
    val tabUrls = rememberSaveable { mutableMapOf("tab-1" to JarvisBrowserResolver.HOME_URL) }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                .orEmpty()
            if (spoken.isNotBlank()) {
                val url = JarvisBrowserResolver.resolve(spoken)
                addressText = url
                webViewRef.value?.loadUrl(url)
            }
        }
    }

    fun startVoice() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            onRequestMicPermission()
            return
        }
        runCatching {
            voiceLauncher.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, voiceLanguage)
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a site or search in Jarvis Browser")
                }
            )
        }.onFailure {
            MarcusLogStore.append("Browser voice input unavailable: ${it.message}")
        }
    }

    fun navigate(raw: String) {
        val local = JarvisBrowserResolver.resolve(raw)
        loadError = null
        addressText = local
        currentUrl = local
        tabUrls[activeTab] = local
        webViewRef.value?.loadUrl(local)

        // Optional read-only upgrade through the Brain's existing browser
        // resolver (NCERT/app/book patterns), only while this query is still
        // the current page. Offline or unpaired? Local search already loaded.
        if (!JarvisBrowserResolver.isUrlLike(raw)) {
            val requestedTab = activeTab
            scope.launch(Dispatchers.IO) {
                val better = brainApi.resolveBrowserUrl(raw.trim().take(200)) ?: return@launch
                launch(Dispatchers.Main) {
                    if (activeTab == requestedTab && currentUrl == local && addressText == local && better != local) {
                        addressText = better
                        currentUrl = better
                        tabUrls[activeTab] = better
                        loadError = null
                        webViewRef.value?.loadUrl(better)
                    }
                }
            }
        }
    }

    fun closeTab() {
        webViewRef.value?.let { tabStates[activeTab] = Bundle().also { state -> it.saveState(state) } }
        if (tabs.size == 1) {
            onClose()
            return
        }
        val index = tabs.indexOf(activeTab)
        val remaining = tabs.filterNot { it == activeTab }
        val next = remaining[index.coerceAtMost(remaining.lastIndex)]
        tabs = remaining
        activeTab = next
        addressText = tabUrls[next] ?: JarvisBrowserResolver.HOME_URL
        currentUrl = addressText
        loadError = null
    }

    fun newTab(url: String = JarvisBrowserResolver.HOME_URL) {
        webViewRef.value?.let { tabStates[activeTab] = Bundle().also { state -> it.saveState(state) } }
        val id = "tab-${System.currentTimeMillis()}"
        tabs = tabs + id
        activeTab = id
        tabStates[id] = Bundle()
        tabUrls[id] = url
        addressText = url
        currentUrl = url
        loadError = null
    }

    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank()) navigate(initialQuery)
    }

    BackHandler {
        when {
            showLibrary -> showLibrary = false
            webViewRef.value?.canGoBack() == true -> webViewRef.value?.goBack()
            tabs.size > 1 -> closeTab()
            else -> onClose()
        }
    }

    DisposableEffect(activeTab) {
        onDispose {
            webViewRef.value?.let { tabStates[activeTab] = Bundle().also { state -> it.saveState(state) } }
            webViewRef.value?.let { BrowserDomController.detach(it) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background)
            .marcusSafeInsetPadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BrowserIconButton(Icons.Filled.Close, "Back to chat") { onClose() }
            BrowserIconButton(Icons.Filled.ArrowBack, "Back") { webViewRef.value?.goBack() }
            BrowserIconButton(Icons.Filled.ArrowForward, "Forward") { webViewRef.value?.goForward() }
            BrowserIconButton(Icons.Filled.Refresh, "Reload") { webViewRef.value?.reload() }
            OutlinedTextField(
                value = addressText,
                onValueChange = { addressText = it },
                modifier = Modifier.weight(1f).height(46.dp),
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                textStyle = TextStyle(fontSize = 13.sp, color = palette.text),
                placeholder = { Text("Search or enter a website", color = palette.mutedText, fontSize = 13.sp) },
                leadingIcon = {
                    Icon(Icons.Filled.Lock, contentDescription = "HTTPS", modifier = Modifier.size(16.dp), tint = palette.success)
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { navigate(addressText) }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = palette.surfaceVariant,
                    unfocusedContainerColor = palette.surfaceVariant,
                    focusedTextColor = palette.text,
                    unfocusedTextColor = palette.text,
                    focusedIndicatorColor = palette.accentDim,
                    unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = palette.accent
                )
            )
            BrowserIconButton(Icons.Filled.Search, "Go") { navigate(addressText) }
            BrowserIconButton(Icons.Filled.Mic, "Voice search") { startVoice() }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            BrowserIconButton(Icons.Filled.Home, "Home") { navigate(JarvisBrowserResolver.HOME_URL) }
            BrowserIconButton(Icons.Filled.Add, "New tab") { newTab() }
            BrowserIconButton(
                if (bookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                if (bookmarked) "Remove bookmark" else "Bookmark this page"
            ) {
                bookmarked = JarvisBrowserStore.toggleBookmark(
                    context, currentTitle.ifBlank { JarvisBrowserResolver.displayHost(currentUrl) }, currentUrl
                )
                libraryTick++
            }
            BrowserIconButton(Icons.Filled.History, "History and bookmarks") {
                showLibrary = !showLibrary
                libraryTick++
            }
            BrowserIconButton(Icons.Filled.Code, "Inspect page (DevTools)") {
                showInspect = !showInspect
            }
            BrowserIconButton(Icons.Filled.Share, "Share this page") {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, currentUrl) }
                            .let { Intent.createChooser(it, "Share page") }
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            Text(
                "${tabs.size} tab${if (tabs.size == 1) "" else "s"}",
                color = palette.mutedText,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { privateMode = !privateMode }) {
                Text(
                    if (privateMode) "Private" else "Normal",
                    color = if (privateMode) palette.warning else palette.secondaryText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            BrowserIconButton(Icons.Filled.Close, "Close tab") { closeTab() }
        }

        if (progress in 1..99 && loadError == null) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = palette.accent,
                trackColor = Color.Transparent
            )
        }
        HorizontalDivider(color = palette.outline)

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            key(activeTab) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        createBrowserWebView(
                            context = ctx,
                            tabId = activeTab,
                            tabStates = tabStates,
                            webViewRef = webViewRef,
                            privateModeState = privateModeState,
                            onProgress = { progress = it },
                            onError = { loadError = it },
                            onPage = { url, title ->
                                currentUrl = url
                                currentTitle = title
                                addressText = url
                                tabUrls[activeTab] = url
                                progress = 100
                                loadError = null
                                bookmarked = JarvisBrowserStore.isBookmarked(context, url)
                                libraryTick++
                            }
                        )
                    }
                )
            }

            loadError?.let { error ->
                Column(
                    modifier = Modifier.fillMaxSize().background(palette.background).padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Page load failed", color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(error, color = palette.secondaryText, fontSize = 13.sp)
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { navigate(currentUrl) },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
                    ) { Text("Retry") }
                    TextButton(onClick = { navigate(JarvisBrowserResolver.HOME_URL) }) {
                        Text("Go to Google", color = palette.text)
                    }
                }
            }

            if (showInspect) {
                BrowserInspectSheet(webView = webViewRef.value, onClose = { showInspect = false })
            }

            if (showLibrary) {
                BrowserLibrarySheet(
                    history = run { libraryTick; JarvisBrowserStore.history(context) },
                    bookmarks = run { libraryTick; JarvisBrowserStore.bookmarks(context) },
                    selectedTab = libraryTab,
                    onSelectTab = { libraryTab = it },
                    onOpen = { place ->
                        showLibrary = false
                        navigate(place.url)
                    },
                    onClearHistory = {
                        JarvisBrowserStore.clearHistory(context)
                        libraryTick++
                    },
                    onClose = { showLibrary = false }
                )
            }
        }

        Text(
            text = "$currentTitle · ${JarvisBrowserResolver.displayHost(currentUrl)}" +
                if (privateMode) " · Private (no history)" else "",
            color = palette.mutedText,
            fontSize = 11.sp,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun BrowserIconButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    val palette = MarcusColors.current
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(icon, contentDescription = description, tint = palette.text, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun BrowserLibrarySheet(
    history: List<BrowserPlace>,
    bookmarks: List<BrowserPlace>,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onOpen: (BrowserPlace) -> Unit,
    onClearHistory: () -> Unit,
    onClose: () -> Unit
) {
    val palette = MarcusColors.current
    val places = if (selectedTab == 0) history else bookmarks
    Column(modifier = Modifier.fillMaxSize().background(palette.background)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            TextButton(onClick = { onSelectTab(0) }) {
                Text("History", color = if (selectedTab == 0) palette.text else palette.mutedText, fontWeight = FontWeight.SemiBold)
            }
            TextButton(onClick = { onSelectTab(1) }) {
                Text("Bookmarks", color = if (selectedTab == 1) palette.text else palette.mutedText, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.weight(1f))
            if (selectedTab == 0 && history.isNotEmpty()) {
                TextButton(onClick = onClearHistory) { Text("Clear", color = palette.error, fontSize = 12.sp) }
            }
            BrowserIconButton(Icons.Filled.Close, "Close library", onClose)
        }
        HorizontalDivider(color = palette.outline)
        if (places.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (selectedTab == 0) "No history yet" else "No bookmarks yet",
                    color = palette.mutedText,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(places, key = { it.url }) { place ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpen(place) }
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Text(
                            place.title.ifBlank { JarvisBrowserResolver.displayHost(place.url) },
                            color = palette.text,
                            fontSize = 14.sp,
                            maxLines = 1
                        )
                        Text(place.url, color = palette.mutedText, fontSize = 11.sp, maxLines = 1)
                    }
                    HorizontalDivider(color = palette.outline)
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createBrowserWebView(
    context: Context,
    tabId: String,
    tabStates: MutableMap<String, Bundle>,
    webViewRef: MutableState<WebView?>,
    privateModeState: MutableState<Boolean>,
    onProgress: (Int) -> Unit,
    onError: (String?) -> Unit,
    onPage: (String, String) -> Unit
): WebView = WebView(context).apply {
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        useWideViewPort = true
        loadWithOverviewMode = true
        setSupportZoom(true)
        builtInZoomControls = true
        displayZoomControls = false
        allowFileAccess = false
        allowContentAccess = false
        setGeolocationEnabled(false)
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
        userAgentString = "${settings.userAgentString} JarvisPersonalBrowser/1.0"
    }
    BrowserInspectStore.AppHolder.context = context.applicationContext
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (url.startsWith("https://")) return false
            // Cleartext HTTP is blocked by the app's network security config.
            if (url.startsWith("http://")) {
                onError("Only HTTPS links are allowed in Jarvis Browser.")
                return true
            }
            // Hand external schemes (mailto:, tel:, app links) to Android.
            return runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(true)
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
            onError(null)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (!url.startsWith("https://")) return
            tabStates[tabId] = Bundle().also { view.saveState(it) }
            JarvisBrowserStore.recordHistory(context, view.title.orEmpty(), url, privateModeState.value)
            onPage(url, view.title.orEmpty())
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            val detail = error.description?.toString().orEmpty()
            MarcusLogStore.append("Jarvis browser page error ${error.errorCode}: $detail")
            BrowserInspectStore.addConsole("error", "HTTP ${error.errorCode}: $detail")
            onError(detail.ifBlank { "Check your internet connection and try again." })
        }
    }
    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) = onProgress(newProgress)
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
            BrowserInspectStore.addConsole(msg.messageLevel().name, "${msg.sourceId()}:${msg.lineNumber()} ${msg.message()}")
            return true
        }
    }
    setDownloadListener { url, _, _, _, _ ->
        // Never claim the file was saved; hand the download URL to Android.
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    webViewRef.value = this
    BrowserDomController.attach(this)
    val saved = tabStates[tabId]
    if (saved != null && saved.containsKey("webview")) {
        restoreState(saved)
    } else {
        loadUrl(JarvisBrowserResolver.HOME_URL)
    }
}
