package com.jarvis.agent.service

internal const val NUDGE_TRANSITION_MS = 220L

internal fun shouldStopForOverlayPermission(granted: Boolean, running: Boolean): Boolean =
    running && !granted

internal fun isFreshNudgeEvent(createdAt: Long, now: Long, maxAgeMs: Long = 30_000L): Boolean =
    createdAt in (now - maxAgeMs)..now
