package com.jarvis.agent.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarcusPersonaEngineTest {
    @Test
    fun marcusWakeWordIsStrippedWithoutChangingTheCommand() {
        assertEquals("status report", MarcusPersonaEngine.stripWakeWord("Hey Marcus, status report"))
        assertEquals("status report", MarcusPersonaEngine.stripWakeWord("Marcus suno: status report"))
        assertEquals("open WhatsApp", MarcusPersonaEngine.stripWakeWord("open WhatsApp"))
    }

    @Test
    fun legacyModeRequestDoesNotClaimAHudWasActivated() {
        val reply = MarcusPersonaEngine.respond("stark mode", PersonaContext()).orEmpty()
        assertTrue(reply.contains("No special mode was activated"))
        assertFalse(reply.contains("HUD active"))
    }

    @Test
    fun defaultPersonaIsNeutralAndDoesNotInventACallSign() {
        val context = PersonaContext()
        assertEquals("Operator", context.operatorName)
        assertEquals("", context.callSign)
        val reply = MarcusPersonaEngine.respond("hello", context).orEmpty()
        assertTrue(reply.contains("Operator"))
        assertFalse(reply.contains("ALPHA"))
        assertFalse(reply.contains("Sir"))
    }

    @Test
    fun retiredWakeWordsCannotFallThroughAsCommandsOrPersona() {
        assertEquals("", MarcusPersonaEngine.stripWakeWord("Hey Jarvis, open WhatsApp"))
        assertEquals("", MarcusPersonaEngine.stripWakeWord("J.A.R.V.I.S., status report"))
        assertNull(MarcusPersonaEngine.respond("Hey Jarvis", PersonaContext()))
    }
}
