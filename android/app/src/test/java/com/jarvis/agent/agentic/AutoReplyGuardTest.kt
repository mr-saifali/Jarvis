package com.jarvis.agent.agentic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoReplyGuardTest {
    private val wa = "com.whatsapp"

    @Test
    fun zudioAdAndSponsorMessagesAreNeverAutoReplied() {
        assertFalse(
            AutoReplyGuard.shouldAutoReply(
                wa, "Zudio", isGroup = false,
                title = "Zudio", text = "Flat 50% off on new collection! Shop now at your nearest store."
            )
        )
        assertFalse(
            AutoReplyGuard.shouldAutoReply(
                wa, "Zudio Official", isGroup = false,
                title = "Zudio", text = "Festive offer live now"
            )
        )
        assertFalse(
            AutoReplyGuard.shouldAutoReply(
                wa, "Ravi Sharma", isGroup = false,
                title = "Ravi Sharma", text = "Sponsored: Buy now, flat 40% off, use code ZUDIO40"
            )
        )
        assertFalse(AutoReplyGuard.isPromotionalSender("AD-92123"))
        assertFalse(AutoReplyGuard.isPromotionalSender("9212345678"))
    }

    @Test
    fun realPersonalOneToOneChatGetsAutoReply() {
        assertTrue(
            AutoReplyGuard.shouldAutoReply(
                wa, "Ravi Sharma", isGroup = false,
                title = "Ravi Sharma", text = "Bhai kal shaam 6 baje call karunga?"
            )
        )
        assertTrue(
            AutoReplyGuard.shouldAutoReply(
                "com.google.android.apps.messaging", "Mom", isGroup = false,
                title = "Mom", text = "Beta khana kha liya?"
            )
        )
        assertTrue(
            AutoReplyGuard.shouldAutoReply(
                wa, "Ankit (Office)", isGroup = false,
                title = "Ankit (Office)", text = "Document bhej diya kya?"
            )
        )
    }

    @Test
    fun groupsChannelsOtpAndTransactionsAreSkipped() {
        assertFalse(AutoReplyGuard.shouldAutoReply(wa, "Ravi Sharma", true, "Ravi", "Hi"))
        assertFalse(AutoReplyGuard.shouldAutoReply(wa, "Ravi Sharma", false, "Ravi", "Your OTP is 482193"))
        assertFalse(AutoReplyGuard.shouldAutoReply(wa, "Ravi Sharma", false, "Ravi", "Order #123 shipped, out for delivery"))
        assertFalse(AutoReplyGuard.shouldAutoReply(wa, "Family Group", false, "Family Group", "Hi all"))
        assertFalse(AutoReplyGuard.shouldAutoReply("com.slack.com.team", "Ravi", false, "Ravi", "Hello"))
        assertFalse(AutoReplyGuard.shouldAutoReply(wa, "News Channel", false, "News Channel", "Breaking news"))
    }

    @Test
    fun allowAndBlockOverridesWin() {
        assertTrue(
            AutoReplyGuard.shouldAutoReply(
                wa, "Zudio", false, "Zudio", "Hi", allowed = setOf("Zudio")
            )
        )
        assertFalse(
            AutoReplyGuard.shouldAutoReply(
                wa, "Ravi Sharma", false, "Ravi Sharma", "Hi", blocked = setOf("Ravi")
            )
        )
    }
}
