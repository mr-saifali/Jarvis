package com.jarvis.agent.service

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarcusReplyStyleTest {
    @Test
    fun repliesRotateThroughFifteenHumanLines() {
        val seen = (0 until 15).map { MarcusReplyStyle.next("start") }.toSet()
        assertEquals(15, seen.size)
        assertEquals(MarcusReplyStyle.next("start"), seen.first())
    }

    @Test
    fun noRoboticWordsInAnyPool() {
        val all = (0 until 15).flatMap { listOf(MarcusReplyStyle.next("start"), MarcusReplyStyle.next("done")) } +
            (0 until 8).map { MarcusReplyStyle.next("fail") } +
            (0 until 4).map { MarcusReplyStyle.next("approval") }
        assertTrue(all.size >= 42)
        for (line in all) {
            for (word in listOf("Queued", "Agent:", "receipt", "deterministic", "NOT CONFIRMED", "BRAIN", "status", "step(s)")) {
                assertFalse("Robotic word $word in: $line", line.contains(word, ignoreCase = true))
            }
        }
    }

    @Test
    fun actionListUsesEverydayWords() {
        val actions = JSONArray()
            .put(JSONObject().put("type", "set_volume").put("level", 45))
            .put(JSONObject().put("type", "media_control").put("command", "play"))
            .put(JSONObject().put("type", "set_flashlight").put("enabled", true))
        val labels = MarcusReplyStyle.friendlyActionList(actions)
        assertTrue(labels.contains("volume 45%"))
        assertTrue(labels.contains("gaana play"))
        assertTrue(labels.contains("torch on"))
        val start = MarcusReplyStyle.startMessage(actions)
        assertNotEquals(MarcusReplyStyle.startMessage(actions), start)
    }

    private fun assertEquals(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
