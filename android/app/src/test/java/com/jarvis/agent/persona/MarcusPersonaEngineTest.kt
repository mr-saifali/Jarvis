package com.jarvis.agent.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarcusPersonaEngineTest {
    @Test
    fun marcusWakeWordIsStrippedWithoutChangingTheCommand() {
        assertEquals("status report", MarcusPersonaEngine.stripWakeWord("Hey Marcus, status report"))
        assertEquals("status report", MarcusPersonaEngine.stripWakeWord("Marcus suno: status report"))
        assertEquals("open WhatsApp", MarcusPersonaEngine.stripWakeWord("open WhatsApp"))
    }

    @Test
    fun retiredWakeWordsCannotFallThroughAsCommandsOrPersona() {
        assertEquals("", MarcusPersonaEngine.stripWakeWord("Hey Jarvis, open WhatsApp"))
        assertEquals("", MarcusPersonaEngine.stripWakeWord("J.A.R.V.I.S., status report"))
        assertNull(MarcusPersonaEngine.respond("Hey Jarvis", PersonaContext()))
    }
}
