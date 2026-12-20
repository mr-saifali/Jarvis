package com.jarvis.agent.service

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

internal enum class FloatingNudgeEventKind {
    REMINDER,
    NOTIFICATION,
    SYSTEM
}

internal data class FloatingNudgeEvent(
    val id: String,
    val kind: FloatingNudgeEventKind,
    val message: String,
    val detail: String,
    val source: String,
    val createdAt: Long = System.currentTimeMillis()
)

internal data class NudgeEventCopy(
    val task: String,
    val message: String,
    val detail: String
)

/** Notification payloads are deliberately replaced with generic copy at the presentation boundary. */
internal fun nudgeEventCopy(event: FloatingNudgeEvent): NudgeEventCopy = when (event.kind) {
    FloatingNudgeEventKind.NOTIFICATION -> NudgeEventCopy(
        task = "Notification",
        message = "New notification",
        detail = "Another app posted a notification. Its title and message are not copied into this overlay."
    )
    FloatingNudgeEventKind.REMINDER -> NudgeEventCopy(
        task = "Reminder",
        message = compactNudgeText(event.message.ifBlank { "Marcus reminder" }),
        detail = compactNudgeText(event.detail.ifBlank { "From your Marcus reminders." }, 160)
    )
    FloatingNudgeEventKind.SYSTEM -> NudgeEventCopy(
        task = event.source.ifBlank { "System" }.let { compactNudgeText(it, 32) },
        message = compactNudgeText(event.message.ifBlank { "System update" }),
        detail = compactNudgeText(event.detail, 160)
    )
}

/**
 * Process-local, non-replayed events. Emitting an event never starts a foreground service;
 * only an already running, user-enabled floating nudge collects it.
 */
internal object FloatingNudgeEvents {
    private val mutableEvents = MutableSharedFlow<FloatingNudgeEvent>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<FloatingNudgeEvent> = mutableEvents.asSharedFlow()

    fun emit(event: FloatingNudgeEvent) {
        mutableEvents.tryEmit(event)
    }
}
