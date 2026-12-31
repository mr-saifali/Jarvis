package com.jarvis.agent.agentic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoReplyBrainTest {
    @Test
    fun repliesAreContextualAndDifferentPerQuestion() {
        val meeting = AutoReplyBrain.decide("Ravi", "Kal shaam 6 baje meeting kar sakte hain?")
        val doc = AutoReplyBrain.decide("Client", "Invoice aur quote bhej diya hai, check kar lena")
        val greet = AutoReplyBrain.decide("Mom", "Good morning beta, kaise ho?")

        assertNotEquals(meeting.reply, doc.reply)
        assertNotEquals(doc.reply, greet.reply)
        assertTrue(meeting.reply!!.contains("Kal shaam 6 baje meeting"))
        assertTrue(doc.reply!!.contains("Invoice"))
        assertTrue(greet.reply!!.contains("sir", ignoreCase = true))
        assertTrue(meeting.topic == AutoReplyBrain.Topic.TIME_MEETING)
        assertTrue(doc.topic == AutoReplyBrain.Topic.DOCUMENT_INVOICE)
    }

    @Test
    fun sameTopicRotatesThroughManyHumanLines() {
        val seen = (0 until 12).map {
            AutoReplyBrain.decide("Ravi", "Project ka status kya hai?").reply.orEmpty()
        }.toSet()
        assertTrue("Expected varied replies, got ${seen.size}", seen.size >= 10)
    }

    @Test
    fun neverFabricatesCommitmentsOrTimes() {
        val text = AutoReplyBrain.decide("Ravi", "Kal shaam 6 baje call karunga?").reply.orEmpty()
        assertTrue("Should acknowledge the real message snippet", text.contains("Kal shaam 6 baje call karunga"))
        val withoutQuote = text.replace(Regex("'[^']*'"), "")
        assertFalse(withoutQuote.contains("6 baje"))
        assertFalse(withoutQuote.contains("Haan karunga"))
        assertFalse(text.contains("Main aa raha hoon"))
        assertTrue(withoutQuote.isNotBlank())
    }

    @Test
    fun emergencyAndMoneyAreHeldInsteadOfAutoReplied() {
        val emergency = AutoReplyBrain.decide("Mom", "Emergency hai, hospital jana pad raha hai, turant call karo")
        assertTrue(emergency.urgent)
        assertNull(emergency.reply)
        assertTrue(emergency.hold)

        val money = AutoReplyBrain.decide("Ravi", "UPI se ₹500 bhej diya, confirm kar do")
        assertTrue(money.hold)
        assertNull(money.reply)
    }

    @Test
    fun customReplyIsRespectedForNormalChats() {
        val decision = AutoReplyBrain.decide("Ravi", "Kya haal hai?", customText = "Sir busy hain, 1 ghante me call")
        assertEquals("Sir busy hain, 1 ghante me call", decision.reply)
    }
}
