package com.jarvis.agent.persona

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Marcus Core — Saif's portable, phone-side Marcus in one encrypted file.
 *
 * Moves what Marcus learned on this phone (people, places, desk, focus,
 * auto-reply style, watchlists, toggles) to a new device. Encrypted with a
 * passphrase only Saif knows: PBKDF2-HMAC-SHA256 → AES-256-GCM.
 *
 * Never included: pairing token, Gmail App Password, browser cookies/session,
 * screen-recall text, pending jobs. Long-term memory lives in Saif's Brain and
 * is shared by every device he pairs, so it does not need to be in the file.
 */
object MarcusCore {
    const val FORMAT = "marcus-core"
    const val VERSION = 1
    private const val ITERATIONS = 310_000
    const val MIN_PASSPHRASE = 8

    /** Phone-side state that is Marcus's "self". Secrets are deliberately absent. */
    val PORTABLE_PREFS = listOf(
        "jarvis_operator_profile",
        "marcus_on_device_memory",
        "marcus_on_device_vault",
        "marcus_founder_desk",
        "personal_desk",
        "marcus_contact_aliases",
        "marcus_expenses",
        "marcus_focus_mode",
        "marcus_autoreply",
        "marcus_background_autopilot",
        "marcus_autopilot_controls",
        "marcus_background_watchlist",
        "marcus_background_flows",
        "marcus_read_later",
        "marcus_harness",
        "marcus_wake_cue",
        "marcus_execution_guard",
        "marcus_learning_queue",
        "marcus_decision_journal",
        "marcus_project_rooms",
        "marcus_pending_replies"
    )

    // ---------- pure crypto (JVM-testable) ----------

    private fun key(pass: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(pass, salt, iterations, 256)
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(bytes, "AES")
    }

    private fun b64(b: ByteArray) = java.util.Base64.getEncoder().encodeToString(b)
    private fun unb64(s: String) = java.util.Base64.getDecoder().decode(s)

    fun encrypt(plain: ByteArray, passphrase: String, iterations: Int = ITERATIONS): String {
        require(passphrase.length >= MIN_PASSPHRASE) { "Passphrase kam se kam $MIN_PASSPHRASE characters ka ho." }
        val rnd = SecureRandom()
        val salt = ByteArray(16).also(rnd::nextBytes)
        val iv = ByteArray(12).also(rnd::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(passphrase.toCharArray(), salt, iterations), GCMParameterSpec(128, iv))
        cipher.updateAAD(FORMAT.toByteArray())
        val data = cipher.doFinal(plain)
        return JSONObject()
            .put("format", FORMAT).put("v", VERSION)
            .put("kdf", "PBKDF2-HMAC-SHA256").put("iter", iterations)
            .put("cipher", "AES-256-GCM")
            .put("salt", b64(salt)).put("iv", b64(iv)).put("data", b64(data))
            .toString()
    }

    fun decrypt(file: String, passphrase: String): ByteArray {
        val o = runCatching { JSONObject(file) }.getOrNull()
        require(o != null && o.optString("format") == FORMAT) { "Ye Marcus Core file nahi hai." }
        require(o.optInt("v") <= VERSION) { "Ye Core naye Marcus version ka hai — pehle app update karo." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(passphrase.toCharArray(), unb64(o.getString("salt")), o.getInt("iter")), GCMParameterSpec(128, unb64(o.getString("iv"))))
        cipher.updateAAD(FORMAT.toByteArray())
        return runCatching { cipher.doFinal(unb64(o.getString("data"))) }
            .getOrElse { throw IllegalArgumentException("Passphrase galat hai ya file kharab hai.") }
    }

    // ---------- prefs <-> JSON ----------

    private fun typed(v: Any?): JSONObject? = when (v) {
        is Boolean -> JSONObject().put("t", "b").put("v", v)
        is Int -> JSONObject().put("t", "i").put("v", v)
        is Long -> JSONObject().put("t", "l").put("v", v)
        is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
        is String -> JSONObject().put("t", "s").put("v", v)
        is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
        else -> null
    }

    fun snapshot(c: Context, owner: String, appVersion: String): JSONObject {
        val prefs = JSONObject()
        for (name in PORTABLE_PREFS) {
            val all = c.getSharedPreferences(name, Context.MODE_PRIVATE).all
            if (all.isEmpty()) continue
            val o = JSONObject()
            all.forEach { (k, v) -> typed(v)?.let { o.put(k, it) } }
            prefs.put(name, o)
        }
        return JSONObject()
            .put("owner", owner)
            .put("createdAt", System.currentTimeMillis())
            .put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            .put("appVersion", appVersion)
            .put("prefs", prefs)
    }

    fun export(c: Context, passphrase: String, owner: String, appVersion: String): String =
        encrypt(snapshot(c, owner, appVersion).toString().toByteArray(Charsets.UTF_8), passphrase)

    data class Imported(val owner: String, val from: String, val createdAt: Long, val stores: Int)

    /** Restores only the whitelisted stores; anything else in the file is ignored. */
    fun import(c: Context, file: String, passphrase: String): Imported {
        val body = JSONObject(String(decrypt(file, passphrase), Charsets.UTF_8))
        val prefs = body.optJSONObject("prefs") ?: JSONObject()
        var n = 0
        for (name in PORTABLE_PREFS) {
            val o = prefs.optJSONObject(name) ?: continue
            val e = c.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            o.keys().forEach { k ->
                val t = o.getJSONObject(k)
                when (t.optString("t")) {
                    "b" -> e.putBoolean(k, t.getBoolean("v"))
                    "i" -> e.putInt(k, t.getInt("v"))
                    "l" -> e.putLong(k, t.getLong("v"))
                    "f" -> e.putFloat(k, t.getDouble("v").toFloat())
                    "s" -> e.putString(k, t.getString("v"))
                    "ss" -> e.putStringSet(k, t.getJSONArray("v").let { a -> (0 until a.length()).map(a::getString).toSet() })
                }
            }
            e.commit(); n++
        }
        return Imported(body.optString("owner", "Saif"), body.optString("device"), body.optLong("createdAt"), n)
    }
}
