package com.jarvis.agent.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

internal object DynamicIslandSettings {
    private const val PREFS = "jarvis_dynamic_island"
    private const val KEY_MODE = "position_mode"
    private const val KEY_OFFSET = "calibration_offset_dp"

    fun mode(context: Context): DynamicIslandMode {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODE, DynamicIslandMode.AUTO.name)
        return DynamicIslandMode.entries.firstOrNull { it.name == raw } ?: DynamicIslandMode.AUTO
    }

    fun calibrationOffsetDp(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_OFFSET, 0).coerceIn(-32, 64)

    fun save(context: Context, mode: DynamicIslandMode, calibrationOffsetDp: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODE, mode.name)
            .putInt(KEY_OFFSET, calibrationOffsetDp.coerceIn(-32, 64))
            .apply()
    }
}

internal enum class LiveUpdatePurpose {
    ACTIVE_VOICE,
    ONGOING_CALL,
    TASK_PROGRESS,
    PERMANENT_LAUNCHER,
    AMBIENT_INFORMATION
}

internal data class LiveUpdateDecision(
    val platformSupported: Boolean,
    val policyEligible: Boolean,
    val postingImplemented: Boolean = false,
    val reason: String
)

/** Policy only: a eligible result is not evidence of a posted or promoted notification. */
internal fun evaluateLiveUpdate(
    sdkInt: Int,
    purpose: LiveUpdatePurpose,
    userInitiated: Boolean,
    active: Boolean,
    finite: Boolean
): LiveUpdateDecision {
    if (purpose == LiveUpdatePurpose.PERMANENT_LAUNCHER) {
        return LiveUpdateDecision(
            platformSupported = sdkInt >= 36,
            policyEligible = false,
            reason = "A permanent arbitrary assistant launcher is not an eligible Live Update."
        )
    }
    if (purpose == LiveUpdatePurpose.AMBIENT_INFORMATION) {
        return LiveUpdateDecision(
            platformSupported = sdkInt >= 36,
            policyEligible = false,
            reason = "Ambient information is not an eligible ongoing user activity."
        )
    }
    if (sdkInt < 36) {
        return LiveUpdateDecision(
            platformSupported = false,
            policyEligible = false,
            reason = "Promoted Live Updates require Android 16/API 36; this device cannot use Strategy B."
        )
    }
    if (!userInitiated) {
        return LiveUpdateDecision(
            platformSupported = true,
            policyEligible = false,
            reason = "The ongoing activity was not explicitly initiated by the user."
        )
    }
    if (!active || !finite) {
        return LiveUpdateDecision(
            platformSupported = true,
            policyEligible = false,
            reason = "Live Updates need a distinct active start and end, not a persistent launcher."
        )
    }
    return LiveUpdateDecision(
        platformSupported = true,
        policyEligible = true,
        postingImplemented = false,
        reason = "Policy-eligible only. API 36 posting, notification permission, user promotion settings, and OEM behaviour remain unverified."
    )
}

internal data class DynamicIslandDiagnosticSnapshot(
    val position: DynamicIslandPosition? = null,
    val requestedLeft: Int? = null,
    val requestedTop: Int? = null,
    val requestedWidth: Int? = null,
    val requestedHeight: Int? = null,
    val measuredLeft: Int? = null,
    val measuredTop: Int? = null,
    val measuredWidth: Int? = null,
    val measuredHeight: Int? = null,
    val windowVisible: Boolean = false,
    val liveUpdate: LiveUpdateDecision? = null,
    val error: String = "",
    val updatedAt: Long = 0L
)

internal object DynamicIslandDiagnosticsStore {
    private val mutable = MutableStateFlow(DynamicIslandDiagnosticSnapshot())
    val snapshot: StateFlow<DynamicIslandDiagnosticSnapshot> = mutable

    fun updatePosition(position: DynamicIslandPosition, error: String = "") {
        mutable.update {
            it.copy(
                position = position,
                requestedLeft = position.left,
                requestedTop = position.top,
                requestedWidth = position.width,
                requestedHeight = position.height,
                error = error.take(500),
                updatedAt = System.currentTimeMillis()
            )
        }
    }

    fun updateMeasurement(
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        visible: Boolean
    ) {
        mutable.update {
            it.copy(
                measuredLeft = left,
                measuredTop = top,
                measuredWidth = width,
                measuredHeight = height,
                windowVisible = visible,
                updatedAt = System.currentTimeMillis()
            )
        }
    }

    fun updateLiveUpdate(decision: LiveUpdateDecision) {
        mutable.update { it.copy(liveUpdate = decision, updatedAt = System.currentTimeMillis()) }
    }

    fun reportError(message: String) {
        mutable.update {
            it.copy(error = message.take(500), updatedAt = System.currentTimeMillis())
        }
    }

    fun markStopped() {
        mutable.update {
            it.copy(windowVisible = false, updatedAt = System.currentTimeMillis())
        }
    }
}
