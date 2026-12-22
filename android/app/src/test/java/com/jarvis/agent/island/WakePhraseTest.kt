package com.jarvis.agent.island

import com.jarvis.agent.service.island.WakePhrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wake word has to survive whatever the platform recogniser returns.
 * On this phone the language is Hindi, so "Hey Marcus" comes back as
 * "हे मार्कस" — the old English-only regex never matched it, which is why the
 * listener only beeped and the capsule never opened.
 */
class WakePhraseTest {

    @Test
    fun englishSpellingsAreAllAccepted() {
        assertTrue(WakePhrase.contains("Hey Marcus"))
        assertTrue(WakePhrase.contains("hey markus, call mom"))
        assertTrue(WakePhrase.contains("Hey Marcos"))
        assertTrue(WakePhrase.contains("Marcus"))
        assertTrue(WakePhrase.contains("ok marcus what's the time"))
    }

    @Test
    fun hindiRecognitionSpellingsAreAccepted() {
        assertTrue(WakePhrase.contains("हे मार्कस"))
        assertTrue(WakePhrase.contains("हे मार्कस, गाना चलाओ"))
        assertTrue(WakePhrase.contains("ओ मार्कस"))
        assertTrue(WakePhrase.contains("मार्कुस"))
    }

    @Test
    fun ordinaryWordsNeverWakeIt() {
        assertFalse(WakePhrase.contains("march month"))
        assertFalse(WakePhrase.contains("marks laao"))
        assertFalse(WakePhrase.contains("market price batao"))
        assertFalse(WakePhrase.contains("open WhatsApp"))
        // The name used inside a command is not a wake-up.
        assertFalse(WakePhrase.contains("please call marcus"))
        assertFalse(WakePhrase.contains("मार्कस को call karo"))
    }

    @Test
    fun phraseOnlyIsTheNudgeCase() {
        assertTrue(WakePhrase.isPhraseOnly("Hey Marcus"))
        assertTrue(WakePhrase.isPhraseOnly("हे मार्कस"))
        assertTrue(WakePhrase.isPhraseOnly("Hey Marcus."))
        assertFalse(WakePhrase.isPhraseOnly("hey marcus call mom"))
    }

    @Test
    fun commandAfterThePhraseSurvivesIntact() {
        assertEquals("call mom", WakePhrase.after("hey marcus, call mom"))
        assertEquals("What's the time?", WakePhrase.after("Hey Marcus. What's the time?"))
        assertEquals("गाना चलाओ", WakePhrase.after("हे मार्कस गाना चलाओ"))
        assertEquals("status report", WakePhrase.after("Marcus suno: status report"))
        assertEquals("", WakePhrase.after("Hey Marcus"))
    }

    @Test
    fun strippingOnlyTouchesALeadingPhrase() {
        assertEquals("status report", WakePhrase.stripLeading("Hey Marcus, status report"))
        assertEquals("status report", WakePhrase.stripLeading("Marcus suno: status report"))
        assertEquals("open WhatsApp", WakePhrase.stripLeading("open WhatsApp"))
        assertEquals("", WakePhrase.stripLeading("Hey Marcus"))
    }
}
