package com.jarvis.agent.service.island

/**
 * Proactive follow-up policy (Project Marcus 2.0, Part 5). Pure decisions,
 * unit-tested; the island controller owns the actual timer and TTS.
 *
 * Hard rules encoded here:
 * - Only after the user deliberately started a voice session.
 * - Exactly one follow-up per session, never indefinite.
 * - Never during quiet hours (22:00–07:00 when enabled), never when muted,
 *   never for an already-resolved interaction.
 */
object ProactiveVoicePolicy {

    /** Silence window before the single follow-up (spec: 8–12 seconds). */
    const val FOLLOW_UP_DELAY_MS = 10_000L

    const val QUIET_START_HOUR = 22
    const val QUIET_END_HOUR = 7

    fun isQuietHour(hourOfDay: Int, quietHoursEnabled: Boolean): Boolean {
        if (!quietHoursEnabled) return false
        val hour = hourOfDay.coerceIn(0, 23)
        return hour >= QUIET_START_HOUR || hour < QUIET_END_HOUR
    }

    fun shouldFollowUp(
        proactiveEnabled: Boolean,
        globalMicMuted: Boolean,
        quietHoursEnabled: Boolean,
        hourOfDay: Int,
        sessionActive: Boolean,
        unresolved: Boolean,
        alreadySpokenThisSession: Boolean
    ): Boolean =
        proactiveEnabled &&
            !globalMicMuted &&
            sessionActive &&
            unresolved &&
            !alreadySpokenThisSession &&
            !isQuietHour(hourOfDay, quietHoursEnabled)
}
