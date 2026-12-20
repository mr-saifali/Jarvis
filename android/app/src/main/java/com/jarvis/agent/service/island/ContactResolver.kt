package com.jarvis.agent.service.island

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.jarvis.agent.data.MarcusLogStore

/**
 * Contact-based calling (Project Marcus 2.0, Part 6): resolve "call my mom"
 * through ContactsContract with user-taught aliases, then start the call
 * through the permitted Android path — direct `ACTION_CALL` only when
 * CALL_PHONE is granted, otherwise the dialer via `ACTION_DIAL`.
 *
 * Honesty rules: a successful intent launch is reported as "Calling …"
 * (the dialer/call UI accepted it), never as "call connected"; failures and
 * ambiguous matches are reported, never guessed.
 */
class ContactResolver(context: Context) {

    private val appContext = context.applicationContext

    data class ResolvedContact(
        val displayName: String,
        val number: String
    )

    sealed interface Resolution {
        data class Found(val contact: ResolvedContact) : Resolution
        data class Multiple(val contacts: List<ResolvedContact>) : Resolution
        data object NotFound : Resolution
        data object PermissionMissing : Resolution
    }

    sealed interface CallOutcome {
        /** ACTION_CALL was accepted by Android (CALL_PHONE granted). */
        data object DirectCallStarted : CallOutcome

        /** ACTION_DIAL fallback: the dialer opened with the number filled in. */
        data object DialerOpened : CallOutcome

        data class Failed(val reason: String) : CallOutcome
    }

    fun hasContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    fun hasCallPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED

    fun resolve(query: String): Resolution {
        if (!hasContactsPermission()) return Resolution.PermissionMissing
        val normalizedQuery = query.trim().lowercase()
        if (normalizedQuery.isEmpty()) return Resolution.NotFound

        // 1) User-taught alias ("mom" -> the number they confirmed earlier).
        learnedNumber(normalizedQuery)?.let { number ->
            val name = query.trim().replaceFirstChar { it.titlecase() }
            return Resolution.Found(ResolvedContact(name, number))
        }

        // 2) Built-in family aliases, then the literal query itself.
        val searchNames = buildList {
            addAll(BUILT_IN_ALIASES[normalizedQuery].orEmpty())
            add(query.trim())
        }.distinct()

        val matchesByNumber = linkedMapOf<String, ResolvedContact>()
        for (name in searchNames) {
            queryContactsByName(name).forEach { contact ->
                matchesByNumber.putIfAbsent(contact.number, contact)
            }
            if (matchesByNumber.size > 1 && BUILT_IN_ALIASES.containsKey(normalizedQuery)) {
                // Family alias matched several real contacts: clarification needed.
                break
            }
        }

        val matches = matchesByNumber.values.take(MAX_MATCHES)
        return when (matches.size) {
            0 -> Resolution.NotFound
            1 -> Resolution.Found(matches.first())
            else -> Resolution.Multiple(matches)
        }
    }

    /** Remember query -> number after a successful unique resolution. */
    fun learnAlias(query: String, number: String) {
        val key = query.trim().lowercase()
        if (key.isEmpty() || number.isBlank()) return
        appContext.getSharedPreferences(ALIAS_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(key, number)
            .apply()
    }

    private fun learnedNumber(query: String): String? =
        appContext.getSharedPreferences(ALIAS_PREFS, Context.MODE_PRIVATE)
            .getString(query, null)
            ?.takeIf { it.isNotBlank() }

    private fun queryContactsByName(name: String): List<ResolvedContact> {
        val results = mutableListOf<ResolvedContact>()
        val selectionArgs = arrayOf("%$name%")
        try {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                selectionArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                )
                val numberIndex = cursor.getColumnIndexOrThrow(
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                )
                while (cursor.moveToNext() && results.size < MAX_MATCHES) {
                    val displayName = cursor.getString(nameIndex)?.trim().orEmpty()
                    val number = cursor.getString(numberIndex)?.trim().orEmpty()
                    if (displayName.isNotBlank() && number.isNotBlank()) {
                        results += ResolvedContact(displayName, number)
                    }
                }
            }
        } catch (e: Exception) {
            MarcusLogStore.append("Contact lookup failed: ${e.message}")
        }
        return results
    }

    /**
     * Start the call. Uses ACTION_CALL only with CALL_PHONE granted;
     * otherwise opens the dialer (ACTION_DIAL) so the user confirms the call.
     * Never bypasses telecom/background-launch restrictions.
     */
    fun call(contact: ResolvedContact): CallOutcome {
        val telUri = Uri.parse("tel:${Uri.encode(contact.number)}")
        val canDirect = hasCallPermission()
        val intent = if (canDirect) {
            Intent(Intent.ACTION_CALL, telUri)
        } else {
            Intent(Intent.ACTION_DIAL, telUri)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            appContext.startActivity(intent)
            MarcusLogStore.append(
                if (canDirect) {
                    "Call intent accepted for ${contact.displayName}; connection was not confirmed"
                } else {
                    "Dialer opened for ${contact.displayName} (no CALL_PHONE permission)"
                }
            )
            if (canDirect) CallOutcome.DirectCallStarted else CallOutcome.DialerOpened
        } catch (e: SecurityException) {
            MarcusLogStore.append("Call blocked by Android permission policy: ${e.message}")
            CallOutcome.Failed("Android blocked the call. Check phone permissions in Settings → Island.")
        } catch (e: Exception) {
            MarcusLogStore.append("Call could not start: ${e.message}")
            CallOutcome.Failed("The call could not be started, my lord. Please try again.")
        }
    }

    companion object {
        private const val ALIAS_PREFS = "marcus_contact_aliases"
        private const val MAX_MATCHES = 5

        /** Spoken alias -> contact names to try, in order. */
        private val BUILT_IN_ALIASES: Map<String, List<String>> = mapOf(
            "mom" to listOf("Mom", "Mother", "Mummy", "Amma", "Ammi", "Maa"),
            "mother" to listOf("Mother", "Mom", "Mummy", "Amma", "Ammi", "Maa"),
            "mum" to listOf("Mum", "Mom", "Mother", "Mummy"),
            "dad" to listOf("Dad", "Father", "Papa", "Abbu", "Baba"),
            "father" to listOf("Father", "Dad", "Papa", "Abbu", "Baba"),
            "papa" to listOf("Papa", "Dad", "Father"),
            "brother" to listOf("Brother", "Bhai"),
            "bhai" to listOf("Bhai", "Brother"),
            "sister" to listOf("Sister", "Behen"),
            "behen" to listOf("Behen", "Sister"),
            "wife" to listOf("Wife"),
            "husband" to listOf("Husband")
        )
    }
}
