package com.jarvis.agent.browser

import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.MarcusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In-app browser DevTools / Inspect panel, opened by the developer with one
 * tap from the browser toolbar. Shows DOM elements, console/page errors,
 * live JS expression evaluation and page HTML. Nothing runs automatically:
 * every inspection is user-triggered, and "Marcus ko bhej" saves a snapshot
 * that Marcus can read on-device with the browser_inspect tool.
 */
@Composable
fun BrowserInspectSheet(webView: WebView?, onClose: () -> Unit) {
    val context = LocalContext.current
    val palette = MarcusColors.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var output by remember { mutableStateOf("Inspect khol raha hoon…") }
    var selected by remember { mutableStateOf<String?>(null) }
    var expression by remember { mutableStateOf("document.title") }
    var tick by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }

    val labels = listOf("Elements", "Console", "Eval", "HTML")
    fun runInspect(script: String, label: String) {
        scope.launch {
            if (webView == null) { output = "Page ready nahi hai."; return@launch }
            val url = withContext(Dispatchers.Main) { webView.url.orEmpty() }
            if (!url.startsWith("https://")) {
                output = "Refused: only HTTPS pages can be inspected."
                return@launch
            }
            val raw = BrowserDomController.evaluateRaw(webView, script)
            output = raw.take(24_000).ifBlank { "(empty result)" }
            BrowserInspectStore.saveSnapshot(context, "$label · ${url.take(80)}", output)
            notice = ""
            tick++
        }
    }

    fun selectTab(index: Int) {
        tab = index
        selected = null
        when (index) {
            0 -> runInspect(JS_ELEMENTS, "Elements")
            3 -> runInspect(JS_HTML, "HTML")
            else -> Unit
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(palette.background)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            labels.forEachIndexed { i, label ->
                TextButton(onClick = { selectTab(i) }) {
                    Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = if (tab == i) palette.accent else palette.secondaryText)
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                BrowserInspectStore.saveSnapshot(context, labels[tab], output)
                notice = "Saved — chat me 'inspect report' bolo"
            }) { Text("Marcus ko bhej", fontSize = 11.sp, color = palette.accent) }
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = "Close Inspect", tint = palette.text)
            }
        }
        HorizontalDivider(color = palette.outline)
        if (notice.isNotBlank()) {
            Text(notice, color = palette.success, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
        Text("HTTPS-only · user-triggered local DevTools · $output chars", color = palette.mutedText,
            fontSize = 10.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))

        when (tab) {
            1 -> {
                run { tick; BrowserInspectStore.console(context) }.let { lines ->
                    if (lines.isEmpty()) {
                        Text("Console abhi khali hai. Page errors aur logs yahan dikhenge.",
                            color = palette.mutedText, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
                            items(lines, key = { it.optLong("at", 0L) }) { row ->
                                Text("[${row.optString("level")}] ${row.optString("message")}",
                                    fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                                    color = if (row.optString("level").contains("ERROR", true)) palette.error else palette.text,
                                    modifier = Modifier.padding(vertical = 4.dp))
                            }
                        }
                    }
                }
                Row(modifier = Modifier.padding(horizontal = 10.dp)) {
                    TextButton(onClick = { BrowserInspectStore.clearConsole(context); tick++ }) {
                        Text("Clear console", fontSize = 11.sp, color = palette.secondaryText)
                    }
                }
            }
            2 -> {
                OutlinedTextField(
                    value = expression,
                    onValueChange = { expression = it },
                    label = { Text("JavaScript expression", fontSize = 11.sp) },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = palette.text),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = palette.surfaceVariant,
                        unfocusedContainerColor = palette.surfaceVariant,
                        focusedTextColor = palette.text,
                        unfocusedTextColor = palette.text,
                        focusedIndicatorColor = palette.accentDim,
                        unfocusedIndicatorColor = Color.Transparent
                    )
                )
                Row(modifier = Modifier.padding(horizontal = 10.dp)) {
                    TextButton(onClick = {
                        val expr = expression.trim().take(2000)
                        if (expr.isBlank()) return@TextButton
                        val js = "(function(){try{var v=($expr);return typeof v==='string'?v:JSON.stringify(v);}catch(e){return 'Error: '+String(e);}})()"
                        runInspect(js, "Eval: ${expr.take(60)}")
                    }) { Text("Run expression", color = palette.accent, fontWeight = FontWeight.SemiBold) }
                }
                Text(output, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = palette.text,
                    modifier = Modifier.fillMaxSize().padding(12.dp))
            }
            else -> {
                selected?.let { line ->
                    Column(modifier = Modifier.fillMaxWidth().background(palette.surfaceVariant).padding(10.dp)) {
                        Text("Selected element", color = palette.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Text(line.take(1200), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = palette.text)
                        TextButton(onClick = { selected = null }) { Text("Dismiss", fontSize = 11.sp) }
                    }
                }
                val lines = output.lines().filter { it.isNotBlank() }
                LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                    items(lines) { line ->
                        Text(line.take(300), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = palette.text,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selected = line }
                                .padding(vertical = 5.dp, horizontal = 6.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

private val JS_ELEMENTS = """
    (function(){
      var els = Array.from(document.querySelectorAll('*')).filter(function(el){
        var r = el.getBoundingClientRect();
        return r.width > 0 && r.height > 0;
      }).slice(0, 160);
      return els.map(function(el, i){
        var id = el.id ? '#' + el.id : '';
        var cls = (el.className && typeof el.className === 'string') ? '.' + el.className.trim().split(/\s+/).slice(0,3).join('.') : '';
        var txt = (el.children.length === 0 ? (el.innerText || el.getAttribute('aria-label') || '') : '').trim().replace(/\s+/g,' ').slice(0,70);
        var attrs = Array.from(el.attributes || []).filter(function(a){return /^(role|aria-|data-|href|src|type|name)$/.test(a.name);}).slice(0,4).map(function(a){return a.name+'='+a.value.slice(0,60);}).join(' ');
        return i + ': <' + el.tagName.toLowerCase() + id + cls + '> ' + (txt ? '"' + txt + '"' : '') + (attrs ? ' [' + attrs + ']' : '');
      }).join('\n');
    })()
""".trimIndent()

private val JS_HTML = """
    (function(){ return (document.documentElement ? document.documentElement.outerHTML : '').slice(0, 24000); })()
""".trimIndent()
