package com.jarvis.agent.agentic

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * On-device AES-256-GCM storage backed by Android Keystore.
 * Personal memory, promises, decisions and project notes stay encrypted at
 * rest on the phone; no key ever leaves the device. Falls back honestly to
 * null when Keystore is unavailable so existing app-private prefs still work.
 */
object OnDeviceVault {
    private const val PREFS = "marcus_on_device_vault"
    private const val ALIAS = "marcus_on_device_key"

    private fun key(): java.security.Key {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            gen.generateKey()
        }
        return ks.getKey(ALIAS, null) ?: error("Android Keystore key missing")
    }

    fun putString(c: Context, key: String, plain: String): Boolean = runCatching {
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(128, iv))
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = iv + data
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(key, Base64.getEncoder().encodeToString(packed)).apply()
        true
    }.getOrDefault(false)

    fun getString(c: Context, key: String): String? = runCatching {
        val raw = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, "") ?: return null
        if (raw.isBlank()) return null
        val packed = Base64.getDecoder().decode(raw)
        if (packed.size < 29) return null
        val iv = packed.copyOfRange(0, 12)
        val data = packed.copyOfRange(12, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(data), Charsets.UTF_8)
    }.getOrNull()
}
