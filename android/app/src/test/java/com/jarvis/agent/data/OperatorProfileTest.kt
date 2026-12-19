package com.jarvis.agent.data

import org.junit.Assert.assertEquals
import org.junit.Test

class OperatorProfileTest {
    @Test
    fun blankProfileUsesNeutralDefaults() {
        val profile = OperatorProfile.sanitized(
            OperatorProfile(name = "", callSign = "", title = "")
        )
        assertEquals("Operator", profile.name)
        assertEquals("", profile.callSign)
        assertEquals("Personal assistant", profile.title)
    }

    @Test
    fun explicitDisplayNameAndCallSignArePreserved() {
        val profile = OperatorProfile.sanitized(
            OperatorProfile(name = "Ada", callSign = "alpha", title = "Operator")
        )
        assertEquals("Ada", profile.name)
        assertEquals("ALPHA", profile.callSign)
        assertEquals("Operator", profile.title)
    }
}
