package com.jarvis.agent.persona

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MarcusCoreTest {
    @Test fun roundTripWithRightPassphrase() {
        val plain = "Saif ka Marcus".toByteArray()
        val file = MarcusCore.encrypt(plain, "builder-in-progress", iterations = 1000)
        assertFalse(file.contains("Saif ka Marcus"))
        assertArrayEquals(plain, MarcusCore.decrypt(file, "builder-in-progress"))
    }

    @Test fun wrongPassphraseFails() {
        val file = MarcusCore.encrypt("x".toByteArray(), "builder-in-progress", iterations = 1000)
        assertThrows(IllegalArgumentException::class.java) { MarcusCore.decrypt(file, "someone-else-123") }
    }

    @Test fun shortPassphraseRejected() {
        assertThrows(IllegalArgumentException::class.java) { MarcusCore.encrypt("x".toByteArray(), "short") }
    }

    @Test fun secretsAreNeverPortable() {
        listOf("jarvis_agent_prefs", "marcus_gmail", "jarvis_personal_browser", "jarvis_arena_bridge", "marcus_recall")
            .forEach { assertFalse(it, it in MarcusCore.PORTABLE_PREFS) }
        assertTrue("marcus_on_device_memory" in MarcusCore.PORTABLE_PREFS)
    }
}
