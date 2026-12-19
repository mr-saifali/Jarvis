package com.jarvis.agent.personal

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val VoidBlack = Color(0xFF030508)
private val GlassSurface = Color(0xB00B111A)
private val GlassBorder = Color(0x2900E5FF)
private val ArcCyan = Color(0xFF00E5FF)
private val IceWhite = Color(0xFFF2F8FF)
private val MutedSlate = Color(0xFF6C8198)

@Composable
internal fun WriterCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf(false) }
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var word by rememberSaveable { mutableStateOf(false) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && uri != null) {
            val heading = title.trim().ifEmpty { "Marcus note" }; val text = body; val docx = word
            scope.launch {
                status = try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { out ->
                            if (docx) writeDocument(out, heading, text) else out.write("$heading\n\n$text".toByteArray(Charsets.UTF_8))
                        }
                    }; "Saved."
                } catch (_: Exception) { "Save failed. Your draft is still here." }
            }
        }
    }

    fun export(docx: Boolean) {
        word = docx
        val name = title.trim().replace(Regex("[^\\p{L}\\p{N} _-]"), "_").ifEmpty { "Marcus note" }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(if (docx) "application/vnd.openxmlformats-officedocument.wordprocessingml.document" else "text/plain")
            .putExtra(Intent.EXTRA_TITLE, name + if (docx) ".docx" else ".txt")
        try { save.launch(intent) } catch (_: android.content.ActivityNotFoundException) { status = "File picker unavailable." }
    }

    fun share(pkg: String) {
        val text = listOf(title.trim(), body.trim()).filter { it.isNotEmpty() }.joinToString("\n\n")
        try {
            context.startActivity(Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(pkg).putExtra(Intent.EXTRA_TEXT, text))
            status = "Choose the chat and confirm Send."
        } catch (_: android.content.ActivityNotFoundException) { status = "Messaging app unavailable." }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(GlassSurface)
            .border(1.dp, GlassBorder, RoundedCornerShape(18.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "DRAFTER // AI",
            fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp,
            color = ArcCyan,
            modifier = Modifier.background(ArcCyan.copy(alpha = 0.1f), RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
        Text("Notes, docs & messages", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = IceWhite)

        Button(
            onClick = { open = !open },
            modifier = Modifier.shadow(8.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)),
            colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidBlack),
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
        ) {
            Text(if (open) "HIDE EDITOR" else "WRITE A DRAFT ✦", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 0.5.sp)
        }

        if (open) {
            OutlinedTextField(
                title, { title = it.take(100) },
                label = { Text("Title (optional)", color = MutedSlate, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ArcCyan, unfocusedBorderColor = GlassBorder,
                    focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = ArcCyan
                ), shape = RoundedCornerShape(12.dp)
            )
            OutlinedTextField(
                body, { body = it.take(12000) },
                label = { Text("Your note or message", color = MutedSlate, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                minLines = 3, modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ArcCyan, unfocusedBorderColor = GlassBorder,
                    focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = ArcCyan
                ), shape = RoundedCornerShape(12.dp)
            )
            if (body.isBlank()) TextButton(onClick = { body = "Summary:\n\nKey points:\n• \n\nNext steps:\n• " }) {
                Text("Start with meeting notes", color = ArcCyan, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = body.isNotBlank(), onClick = { export(false) }) { Text("Save .txt", color = ArcCyan, fontSize = 12.sp) }
                TextButton(enabled = body.isNotBlank(), onClick = { export(true) }) { Text("Save .docx", color = ArcCyan, fontSize = 12.sp) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = body.isNotBlank(), onClick = { share("com.whatsapp") }) { Text("WhatsApp", color = ArcCyan, fontSize = 12.sp) }
                TextButton(enabled = body.isNotBlank(), onClick = { share("org.telegram.messenger") }) { Text("Telegram", color = ArcCyan, fontSize = 12.sp) }
            }
            if (status.isNotEmpty()) Text(status, fontSize = 12.sp, color = MutedSlate, fontFamily = FontFamily.Monospace)
        }
    }
}
