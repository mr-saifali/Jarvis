package com.jarvis.agent.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveUpdatePolicyTest {
    @Test
    fun android15CannotUsePromotedLiveUpdatesEvenForAnActiveCall() {
        val decision = evaluateLiveUpdate(
            sdkInt = 35,
            purpose = LiveUpdatePurpose.ONGOING_CALL,
            userInitiated = true,
            active = true,
            finite = true
        )

        assertFalse(decision.platformSupported)
        assertFalse(decision.policyEligible)
        assertFalse(decision.postingImplemented)
    }

    @Test
    fun permanentLauncherAndAmbientInformationAreNeverEligible() {
        val launcher = evaluateLiveUpdate(36, LiveUpdatePurpose.PERMANENT_LAUNCHER, true, active = true, finite = false)
        val ambient = evaluateLiveUpdate(36, LiveUpdatePurpose.AMBIENT_INFORMATION, false, active = false, finite = false)

        assertFalse(launcher.policyEligible)
        assertFalse(ambient.policyEligible)
    }

    @Test
    fun api36PolicyEligibilityDoesNotClaimPostingOrPromotion() {
        val decision = evaluateLiveUpdate(
            sdkInt = 36,
            purpose = LiveUpdatePurpose.ACTIVE_VOICE,
            userInitiated = true,
            active = true,
            finite = true
        )

        assertTrue(decision.platformSupported)
        assertTrue(decision.policyEligible)
        assertFalse(decision.postingImplemented)
        assertTrue(decision.reason.contains("unverified"))
    }

    @Test
    fun inactiveOrNonUserInitiatedActivityIsNotEligible() {
        val inactive = evaluateLiveUpdate(36, LiveUpdatePurpose.TASK_PROGRESS, true, active = false, finite = true)
        val ambientTrigger = evaluateLiveUpdate(36, LiveUpdatePurpose.TASK_PROGRESS, false, active = true, finite = true)

        assertFalse(inactive.policyEligible)
        assertFalse(ambientTrigger.policyEligible)
    }
}
