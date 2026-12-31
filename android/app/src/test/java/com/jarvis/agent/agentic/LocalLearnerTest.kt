package com.jarvis.agent.agentic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLearnerTest {
    @Test
    fun learnsFounderNameFromRealIncomingMessagesWithoutTeaching() {
        var s = PersonalMemory.Snapshot()
        s = LocalLearner.observeIncoming(s, "Mom", "Saif kahan ho?", 100L)
        assertEquals("Saif", s.founderName)
        assertEquals("Maa", PersonalMemory.addressFor("Mom", s))
        assertTrue(s.topics.getValue("LOCATION_ETA") >= 1)

        // Never mistakes the sender's own name for the founder's name.
        var other = PersonalMemory.Snapshot()
        other = LocalLearner.observeIncoming(other, "Mom", "Mom kahan ho?", 100L)
        assertEquals("Sir", other.founderName)
    }

    @Test
    fun learnsContactsAndProfileFromOwnCommandsWithZeroTokens() {
        var s = PersonalMemory.Snapshot()
        s = LocalLearner.observeCommand(s, "Ravi ko message bhej kal milna", 100L)
        assertTrue(s.styles.containsKey("ravi"))
        s = LocalLearner.observeCommand(s, "Maa ko call karo", 200L)
        assertEquals("Maa", PersonalMemory.addressFor("Mom", s))
        s = LocalLearner.observeProfile(s, "Saif Ali", "")
        assertEquals("Saif Ali", s.founderName)
        assertTrue(s.autoLearned >= 3)
    }

    @Test
    fun gpsFixClustersOfflineAndIsThrottled() {
        var s = PersonalMemory.Snapshot()
        s = LocalLearner.observeLocationSample(s, 25.5941, 85.1376, 10_000L)
        assertEquals(1, s.anchors.size)
        // Same second ignored (throttled).
        val ignored = LocalLearner.observeLocationSample(s, 25.5942, 85.1377, 20_000L)
        assertEquals(1, ignored.autoLearned)
        // Repeat 30s later near same spot → same cluster, higher confidence.
        s = LocalLearner.observeLocationSample(s, 25.5942, 85.1377, 40_000L)
        assertEquals(1, s.anchors.size)
        assertEquals(2, s.anchors[0].hits)
        // Named place upgrades the anchor label.
        s = LocalLearner.labelAnchor(s, "Home", 25.5941, 85.1376)
        assertEquals("Home", s.anchors[0].label)
    }

    @Test
    fun memoryStaysBoundedNoMatterHowManyDaysPass() {
        var s = PersonalMemory.Snapshot()
        for (i in 0..30) {
            s = LocalLearner.observeLocationSample(s, 25.5 + i * 0.05, 85.1 + i * 0.05, (i + 1) * 60_000L)
            s = LocalLearner.observeCommand(s, "command$i bhej", (i + 1) * 60_000L)
            s = LocalLearner.observeIncoming(s, "Ravi$i", "Project status kya hai?", (i + 1) * 60_000L)
        }
        assertTrue(s.anchors.size <= LocalLearner.MAX_ANCHORS)
        assertTrue(s.topics.size <= LocalLearner.MAX_TOPICS)
        assertTrue(s.commands.size <= LocalLearner.MAX_COMMANDS)
        assertFalse(s.topics.values.any { it > 31 })
        assertFalse("No message body is ever stored", s.toString().contains("Project status kya hai"))
    }
}
