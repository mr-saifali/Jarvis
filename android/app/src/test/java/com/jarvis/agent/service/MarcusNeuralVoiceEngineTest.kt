package com.jarvis.agent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM checks for Hinglish neural voice routing (no Android/native runtime needed). */
class MarcusNeuralVoiceEngineTest {
    @Test
    fun splitsHinglishByScriptForCorrectPhonemizer() {
        val segments = MarcusNeuralVoiceEngine.splitForSpeech(
            MarcusNeuralVoiceEngine.normalizeHinglish(
                "Haan sir, aaj ka API update ready hai aur brain fast chal raha hai"
            )
        )
        assertEquals(listOf("hi", "en", "hi", "en", "hi"), segments.map { it.lang })
        assertEquals("हाँ सर, आज का", segments[0].text)
        assertEquals("API update ready", segments[1].text)
        assertEquals("है और", segments[2].text)
        assertEquals("brain fast", segments[3].text)
        assertEquals("चल रहा है", segments[4].text)
    }

    @Test
    fun handlesPureEnglishPureHindiAndEmptyText() {
        val mixed = MarcusNeuralVoiceEngine.splitForSpeech(
            MarcusNeuralVoiceEngine.normalizeHinglish("Done boss, task complete ho gaya?")
        )
        assertEquals(listOf("en", "hi"), mixed.map { it.lang })
        assertEquals("Done boss, task complete", mixed[0].text)
        assertEquals("हो गया?", mixed[1].text)
        val hi = MarcusNeuralVoiceEngine.splitForSpeech("हाँ सर, बस अभी करता हूँ")
        assertEquals(listOf("hi"), hi.map { it.lang })
        assertTrue(MarcusNeuralVoiceEngine.splitForSpeech("   ...  ").isEmpty())
    }

    @Test
    fun packsAreMaleHindiAndEnglishInt8Models() {
        assertEquals(listOf("hi", "en"), MarcusNeuralVoiceEngine.PACKS.map { it.lang })
        assertTrue(MarcusNeuralVoiceEngine.PACKS.all { it.archive.endsWith("-int8") })
        assertTrue(MarcusNeuralVoiceEngine.PACKS.all { it.modelFile.endsWith(".onnx") })
        assertEquals("hi", MarcusNeuralVoiceEngine.PACKS[0].espeakVoice)
        assertEquals("en-us", MarcusNeuralVoiceEngine.PACKS[1].espeakVoice)
    }
}
