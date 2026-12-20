package com.jarvis.agent.service.island

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.jarvis.agent.service.MarcusNotificationService

/**
 * One-shot permission snapshot for the Dynamic Island (Part 9 dashboard).
 * Checks only — requesting flows stay in the UI layer (activity launchers and
 * system settings intents), which is where Android requires them to live.
 */
object PermissionManager {

    data class IslandPermissionState(
        val overlay: Boolean,
        val microphone: Boolean,
        val contacts: Boolean,
        val callPhone: Boolean,
        val notificationAccess: Boolean,
        val notificationsPosted: Boolean
    ) {
        val allReady: Boolean
            get() = overlay && microphone && contacts && callPhone &&
                notificationAccess && notificationsPosted
    }

    fun state(context: Context): IslandPermissionState {
        val appContext = context.applicationContext
        fun granted(permission: String): Boolean =
            ContextCompat.checkSelfPermission(appContext, permission) ==
                PackageManager.PERMISSION_GRANTED

        return IslandPermissionState(
            overlay = Settings.canDrawOverlays(appContext),
            microphone = granted(Manifest.permission.RECORD_AUDIO),
            contacts = granted(Manifest.permission.READ_CONTACTS),
            callPhone = granted(Manifest.permission.CALL_PHONE),
            notificationAccess = MarcusNotificationService.isReady(),
            notificationsPosted = if (Build.VERSION.SDK_INT >= 33) {
                granted(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                true
            }
        )
    }
}
