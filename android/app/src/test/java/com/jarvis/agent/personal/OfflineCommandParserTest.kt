package com.jarvis.agent.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineCommandParserTest {
    @Test
    fun parsesExplicitSafeControls() {
        val flashlight = OfflineCommandParser.parse("Turn on flashlight")!!
        assertEquals(1, flashlight.size)
        assertEquals("set_flashlight", flashlight[0].type)
        assertEquals(true, flashlight[0].parameters["enabled"])

        val off = OfflineCommandParser.parse("Turn off flashlight")!!
        assertEquals(false, off[0].parameters["enabled"])

        val brightness = OfflineCommandParser.parse("Set brightness to 30%")!!
        assertEquals("set_brightness", brightness[0].type)
        assertEquals(30, brightness[0].parameters["level"])

        val app = OfflineCommandParser.parse("WhatsApp kholo")!!
        assertEquals("open_app", app[0].type)
        assertEquals("WhatsApp", app[0].parameters["app"])
    }

    @Test
    fun parsesCompoundHudProtocolInOrderWithStopOnFailure() {
        val actions = OfflineCommandParser.parse(
            "Turn on Do Not Disturb, then set brightness to 30%, then set volume to 20%"
        )!!

        assertEquals(listOf("set_dnd", "set_brightness", "set_volume"), actions.map { it.type })
        assertEquals(30, actions[1].parameters["level"])
        assertEquals(20, actions[2].parameters["level"])
        assertFalse(actions[0].stopOnFailure)
        assertTrue(actions[1].stopOnFailure)
        assertTrue(actions[2].stopOnFailure)
    }

    @Test
    fun parsesBoundedAlarmAndTimer() {
        val alarm = OfflineCommandParser.parse("Set alarm for 7:30 pm")!!
        assertEquals("set_alarm", alarm[0].type)
        assertEquals("19:30", alarm[0].parameters["time"])

        val timer = OfflineCommandParser.parse("Set timer for 10 minutes")!!
        assertEquals("set_timer", timer[0].type)
        assertEquals(600, timer[0].parameters["seconds"])

        assertNull(OfflineCommandParser.parse("Set alarm for 25:99"))
        assertNull(OfflineCommandParser.parse("Set timer for 0 seconds"))
    }

    @Test
    fun sensitiveArbitraryUiAndUncertainCommandsNeverExecuteLocally() {
        val rejected = listOf(
            "Call Mom",
            "Send SMS to Mom saying hello",
            "Send WhatsApp message to Mom",
            "Take a screenshot",
            "Delete all files",
            "Tap on submit",
            "Scroll down",
            "Lock the screen",
            "Maybe turn on flashlight",
            "Do not turn on flashlight",
            "Turn on flashlight around 5",
            "Open javascript:alert(1)"
        )

        rejected.forEach { command ->
            assertNull("Command must use the validated approval path: $command", OfflineCommandParser.parse(command))
        }
    }
}
