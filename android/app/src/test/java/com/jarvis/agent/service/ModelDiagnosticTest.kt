package com.jarvis.agent.service

import com.jarvis.agent.data.OperatorProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDiagnosticTest {
    @Test
    fun modelErrorIsTrimmedAndBounded() {
        assertEquals("x".repeat(500), cleanModelErrorDetail("  ${"x".repeat(600)}  "))
        assertEquals("", cleanModelErrorDetail(null))
        assertEquals("", cleanModelErrorDetail("  \n"))
    }

    @Test
    fun modelFailureLabelsFallbackWithoutChangingActionState() {
        val fallback = CommandOutcome(
            "Model abhi unreachable hai.",
            CommandState.BRAIN_ANSWER,
            OperatorProfile(),
            modelError = "[RATE_LIMITED] Google 429"
        )

        assertEquals("BRAIN FALLBACK · MODEL UNAVAILABLE", fallback.statusLabel)
        assertEquals(CommandState.BRAIN_ANSWER, fallback.state)
        assertEquals("[RATE_LIMITED] Google 429", fallback.modelError)
    }

    @Test
    fun rateLimitedModelFailureUsesCalmCopyWithoutChangingFallbackLabel() {
        val detail = "[RATE_LIMITED] Google 429: quota exceeded"
        assertEquals("Model is briefly rate limited", modelErrorTitle(detail))
        assertTrue(modelErrorFriendlyDetail(detail).contains("temporary rate or quota limit"))
        assertTrue(modelErrorIsRateLimited(detail))
        assertEquals("Model timed out", modelErrorTitle("[PROVIDER_TIMEOUT] Google request failed: timeout"))
        assertEquals("Model was unavailable", modelErrorTitle("[AUTH] Google 401: bad key"))
        assertFalse(modelErrorIsRateLimited(""))
    }

    @Test
    fun successfulModelAnswerKeepsItsExistingLabel() {
        val answer = CommandOutcome(
            "Hello!",
            CommandState.BRAIN_ANSWER,
            OperatorProfile()
        )

        assertEquals("BRAIN ANSWER", answer.statusLabel)
        assertEquals("", answer.modelError)
    }
}
