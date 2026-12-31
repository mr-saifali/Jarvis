package com.jarvis.agent.agentic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalMemoryTest {
    @Test
    fun learnsFounderNameRelationsAndFactsFromPlainHinglish() {
        var s = PersonalMemory.Snapshot()
        s = PersonalMemory.learnFromCommand(s, "mera naam Saif hai", 100L)!!
        assertEquals("Saif", s.founderName)

        s = PersonalMemory.learnFromCommand(s, "meri maa ko Ji Maa bolna", 200L)!!
        assertEquals("Ji Maa", PersonalMemory.addressFor("Mom", s))
        assertEquals("Ji Maa", s.styles.getValue("mom").address)

        s = PersonalMemory.learnFromCommand(s, "Ravi mera dost hai", 300L)!!
        assertEquals("Bhai", PersonalMemory.addressFor("Ravi", s))
        assertEquals("dost", s.styles.getValue("ravi").relation)

        s = PersonalMemory.learnFromCommand(s, "yaad rakh blood group = O+", 400L)!!
        assertEquals("O+", s.facts.getValue("blood group").value)
        assertEquals(4, s.corrections)
    }

    @Test
    fun neverMemorisesSecrets() {
        val s = PersonalMemory.Snapshot()
        assertNull(PersonalMemory.learnFromCommand(s, "yaad rakh upi pin = 123456", 1L))
        assertNull(PersonalMemory.learnFromCommand(s, "yaad rakh otp = 482193", 1L))
    }

    @Test
    fun exactSavedPlaceMatchesOnlyNearbyCoordinatesOffline() {
        val places = listOf(
            PersonalMemory.Place("Home", 25.5941, 85.1376),
            PersonalMemory.Place("Office", 25.6100, 85.1500)
        )
        val nearHome = PersonalMemory.nearestPlace(25.5943, 85.1378, places)
        assertNotNull(nearHome)
        assertEquals("Home", nearHome!!.name)
        assertNull(PersonalMemory.nearestPlace(26.5, 86.0, places))
        assertTrue(PersonalMemory.distanceMeters(25.5941, 85.1376, 25.5941, 85.1376) < 0.01)
    }

    @Test
    fun familiarityGrowsWithEachIncomingMessageWithoutStoringBody() {
        var s = PersonalMemory.Snapshot()
        repeat(5) { s = PersonalMemory.observeIncoming(s, "Mom", 100L + it) }
        assertEquals(5, s.observations)
        assertEquals(5, s.styles.getValue("mom").messages)
        assertEquals("Maa", PersonalMemory.addressFor("Mom", s))
        assertTrue(PersonalMemory.isFamily("Mom", s))
    }

    @Test
    fun recallAnswersUseOnlyOnDeviceMemory() {
        var s = PersonalMemory.Snapshot()
        s = PersonalMemory.learnFromCommand(s, "mera naam Saif hai", 1L)!!
        s = PersonalMemory.learnFromCommand(s, "yaad rakh city = Patna", 2L)!!
        assertTrue(PersonalMemory.recallAnswer(s, "mera naam kya hai")!!.contains("Saif"))
        assertTrue(PersonalMemory.recallAnswer(s, "meri city kya hai")!!.contains("Patna"))
    }
}
