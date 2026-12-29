package com.jarvis.agent.agentic

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.search.FlagTerm

/**
 * Gmail over IMAP/SMTP with a Google App Password. Everything stays on the
 * phone: the password is encrypted with an Android Keystore key and only used
 * to talk to imap.gmail.com / smtp.gmail.com directly.
 */
object GmailSkill {
    private const val PREFS = "marcus_gmail"
    private const val KEY_ALIAS = "marcus_gmail_key"

    data class Mail(val from: String, val subject: String, val date: String, val snippet: String, val unread: Boolean)

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun address(context: Context): String = prefs(context).getString("address", "").orEmpty()
    fun isConfigured(context: Context): Boolean = address(context).isNotBlank() && prefs(context).contains("secret")

    fun save(context: Context, address: String, appPassword: String) {
        val clean = appPassword.replace(" ", "")
        prefs(context).edit()
            .putString("address", address.trim())
            .putString("secret", encrypt(clean))
            .apply()
    }

    fun clear(context: Context) = prefs(context).edit().clear().apply()

    private fun password(context: Context): String? =
        prefs(context).getString("secret", null)?.let { runCatching { decrypt(it) }.getOrNull() }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        if (Build.VERSION.SDK_INT < 23) return "p:" + Base64.encodeToString(plain.toByteArray(), Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val iv = Base64.encodeToString(c.iv, Base64.NO_WRAP)
        val data = Base64.encodeToString(c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
        return "g:$iv:$data"
    }

    private fun decrypt(stored: String): String {
        if (stored.startsWith("p:")) return String(Base64.decode(stored.removePrefix("p:"), Base64.NO_WRAP))
        val parts = stored.split(":")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[1], Base64.NO_WRAP)))
        return String(c.doFinal(Base64.decode(parts[2], Base64.NO_WRAP)))
    }

    private fun session(): Session {
        val p = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.host", "imap.gmail.com")
            put("mail.imaps.port", "993")
            put("mail.imaps.timeout", "15000")
            put("mail.imaps.connectiontimeout", "15000")
            put("mail.smtp.host", "smtp.gmail.com")
            put("mail.smtp.port", "587")
            put("mail.smtp.auth", "true")
            put("mail.smtp.starttls.enable", "true")
            put("mail.smtp.timeout", "15000")
            put("mail.smtp.connectiontimeout", "15000")
        }
        return Session.getInstance(p)
    }

    /** Latest mails. [unreadOnly] = only unseen; [query] filters by sender/subject. Nothing is marked read. */
    suspend fun fetch(context: Context, unreadOnly: Boolean, query: String = "", limit: Int = 6): List<Mail> = withContext(Dispatchers.IO) {
        val user = address(context)
        val pass = password(context) ?: throw IllegalStateException("Gmail not set up")
        val store = session().getStore("imaps")
        store.connect("imap.gmail.com", user, pass)
        try {
            val inbox = store.getFolder("INBOX")
            inbox.open(Folder.READ_ONLY)
            val messages: Array<Message> = if (unreadOnly) {
                inbox.search(FlagTerm(Flags(Flags.Flag.SEEN), false))
            } else {
                val count = inbox.messageCount
                if (count == 0) emptyArray() else inbox.getMessages(maxOf(1, count - 60), count)
            }
            val q = query.trim().lowercase()
            messages.reversed().asSequence()
                .filter { m ->
                    q.isEmpty() || m.subject.orEmpty().lowercase().contains(q) ||
                        m.from?.joinToString { it.toString() }.orEmpty().lowercase().contains(q)
                }
                .take(limit)
                .map { m ->
                    Mail(
                        from = (m.from?.firstOrNull() as? InternetAddress)?.let { it.personal ?: it.address } ?: m.from?.firstOrNull()?.toString().orEmpty(),
                        subject = m.subject.orEmpty(),
                        date = m.sentDate?.toString().orEmpty(),
                        snippet = runCatching { textOf(m) }.getOrDefault("").replace(Regex("\\s+"), " ").take(600),
                        unread = !m.isSet(Flags.Flag.SEEN)
                    )
                }.toList().also { inbox.close(false) }
        } finally {
            runCatching { store.close() }
        }
    }

    private fun textOf(part: Part): String {
        return when {
            part.isMimeType("text/plain") -> part.content as? String ?: ""
            part.isMimeType("text/html") -> (part.content as? String ?: "").replace(Regex("<[^>]+>"), " ")
            part.isMimeType("multipart/*") -> {
                val mp = part.content as Multipart
                var html = ""
                for (i in 0 until mp.count) {
                    val bp = mp.getBodyPart(i)
                    if (bp.isMimeType("text/plain")) return bp.content as? String ?: ""
                    if (html.isEmpty()) html = textOf(bp)
                }
                html
            }
            else -> ""
        }
    }

    suspend fun send(context: Context, to: String, subject: String, body: String) = withContext(Dispatchers.IO) {
        val user = address(context)
        val pass = password(context) ?: throw IllegalStateException("Gmail not set up")
        val msg = MimeMessage(session()).apply {
            setFrom(InternetAddress(user))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
            setSubject(subject, "UTF-8")
            setText(body, "UTF-8")
        }
        Transport.send(msg, user, pass)
    }

    fun toJson(mails: List<Mail>): JSONArray = JSONArray().apply {
        mails.forEach {
            put(JSONObject().put("from", it.from).put("subject", it.subject).put("date", it.date).put("snippet", it.snippet))
        }
    }
}
