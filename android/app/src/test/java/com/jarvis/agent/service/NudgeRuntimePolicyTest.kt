package com.jarvis.agent.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NudgeRuntimePolicyTest {
    @Test
    fun transitionStaysWithinRequestedRange() {
        assertTrue(NUDGE_TRANSITION_MS in 180L..250L)
    }

    @Test
    fun permissionRevocationStopsOnlyARunningOverlay() {
        assertTrue(shouldStopForOverlayPermission(granted = false, running = true))
        assertFalse(shouldStopForOverlayPermission(granted = false, running = false))
        assertFalse(shouldStopForOverlayPermission(granted = true, running = true))
    }

    @Test
    fun staleEventsAreNotPlayedWhenQueuedEventsDrain() {
        assertTrue(isFreshNudgeEvent(createdAt = 9_000L, now = 10_000L))
        assertFalse(isFreshNudgeEvent(createdAt = 1L, now = 40_000L))
        assertFalse(isFreshNudgeEvent(createdAt = 11_000L, now = 10_000L))
    }
}
