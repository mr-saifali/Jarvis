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
        assertTrue(reply.contains("my lord"))
        assertFalse(reply.contains("ALPHA"))
        assertFalse(reply.contains("Sir"))
    }

    @Test
    fun retiredWakeWordsCannotFallThroughAsCommandsOrPersona() {
        assertEquals("", MarcusPersonaEngine.stripWakeWord("Hey Jarvis, open WhatsApp"))
        assertEquals("", MarcusPersonaEngine.stripWakeWord("J.A.R.V.I.S., status report"))
        assertNull(MarcusPersonaEngine.respond("Hey Jarvis", PersonaContext()))
    }

    @Test
    fun enrichedPersonalityInstructionKeepsChiefOfStaffVoiceAndHonestReceipts() {
        val instruction = MarcusPersonaEngine.PERSONALITY_INSTRUCTION
        assertTrue(instruction.contains("my lord"))
        assertTrue(instruction.contains("Never claim an action succeeded without a real receipt."))
        assertTrue(instruction.contains("Hindi, Hinglish or English"))
        assertTrue(instruction.contains("Never roleplay as a human"))
        assertTrue(instruction.contains("never answering to any name other than Marcus"))
        assertFalse(instruction.contains("Stark"))
    }

    @Test
    fun personaAnswersClockAndDateQuestionsFromDeviceClock() {
        val context = PersonaContext(
            hour = 20,
            minute = 2,
            weekday = 0,
            dayOfMonth = 20,
            month = 12,
            year = 2026,
            timeZone = "Asia/Kolkata"
        )
        val time = MarcusPersonaEngine.respond("what time is it", context).orEmpty()
        assertTrue(time.contains("8:02 PM"))
        assertTrue(time.contains("Sunday"))
        assertTrue(time.contains("Asia/Kolkata"))

        val date = MarcusPersonaEngine.respond("aaj ki date", context).orEmpty()
        assertTrue(date.contains("Sunday, 20 December 2026"))

        val unknown = MarcusPersonaEngine.respond("what day is it", PersonaContext()).orEmpty()
        assertTrue(unknown.contains("did not report today's date"))
        assertTrue(unknown.contains("my lord"))
    }

    @Test
    fun personaConversationLinesStayBriefAndAddressed() {
        val context = PersonaContext()
        assertEquals("Haan my lord, sun raha hoon.", MarcusPersonaEngine.respond("are you there", context))
        assertEquals("Wapas swagat hai, my lord. Marcus ready hai.", MarcusPersonaEngine.respond("I am back", context))
        assertEquals("Koi baat nahi, my lord.", MarcusPersonaEngine.respond("thanks", context))
        assertEquals(
            "Aapka naam Saif hai, my lord.",
            MarcusPersonaEngine.respond("what is my name", PersonaContext(operatorName = "Saif"))
        )
        val unnamed = MarcusPersonaEngine.respond("who am i", context).orEmpty()
        assertTrue(unnamed.contains("Settings me apna naam set"))
    }
}
