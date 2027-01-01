package com.jarvis.agent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM checks for TinyASR helpers (no native .so or Android runtime needed). */
class TinyAsrEngineTest {
    @Test
    fun parsesNestedTinyAsrPieceArraysIntoReadableText() {
        val json = """[[{"text":"aar","start":0.1,"end":0.4},{"text":"samajh","start":0.4,"end":0.8}],[{"text":"gaya","start":0.8,"end":1.1}]]"""
        assertEquals("aar samajh gaya", TinyAsrEngine.parsePieces(json))
        assertEquals("", TinyAsrEngine.parsePieces(""))
        assertEquals("", TinyAsrEngine.parsePieces("[]"))
    }

    @Test
    fun convertsPcm16ToNormalizedFloat() {
        val pcm = shortArrayOf(0, 16384, -32768, 32767)
        val floats = TinyAsrEngine.pcm16ToFloat(pcm)
        assertEquals(4, floats.size)
        assertEquals(0f, floats[0], 0.0001f)
        assertEquals(0.5f, floats[1], 0.0001f)
        assertTrue(floats[2] <= -0.9999f)
        assertTrue(floats[3] <= 1f)
    }

    @Test
    fun nativeLibraryStaysDormantOnJvmWithoutAndroidSo() {
        assertFalse(TinyAsrEngine.isNativeReady())
    }
}
