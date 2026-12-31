package com.jarvis.agent.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarcusVoiceNamesTest {
    @Test
    fun detectsMaleVoicesAndRejectsFemaleVoices() {
        assertTrue(MarcusVoiceNames.isLikelyMaleVoice("Google UK English Male"))
        assertTrue(MarcusVoiceNames.isLikelyMaleVoice("en-IN-language"))
        assertTrue(MarcusVoiceNames.isLikelyMaleVoice("Google हिन्दी Male"))
        assertFalse(MarcusVoiceNames.isLikelyMaleVoice("Google UK English Female"))
        assertFalse(MarcusVoiceNames.isLikelyMaleVoice("Samantha"))
        assertFalse(MarcusVoiceNames.isLikelyMaleVoice("en-US-language"))
        assertTrue(MarcusVoiceNames.isLikelyFemaleVoice("Google US English Female"))
    }
}
