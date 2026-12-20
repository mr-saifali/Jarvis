package com.jarvis.agent.island

import com.jarvis.agent.service.island.IntentRouter
import com.jarvis.agent.service.island.NotificationContextEngine
import com.jarvis.agent.service.island.ProactiveVoicePolicy

import com.jarvis.agent.persona.MarcusPersonaEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class IslandRoutingTest {

    // ------------------------------------------------------------ IntentRouter

    @Test
    fun callIntentExtractsContactQuery() {
        val routed = IntentRouter.route("call my mom")
        assertEquals(IntentRouter.Route.CONTACT_CALL, routed.route)
        assertEquals("my mom", routed.contactQuery)

        val named = IntentRouter.route("Call Mom")
        assertEquals(IntentRouter.Route.CONTACT_CALL, named.route)
        assertEquals("Mom", named.contactQuery)
    }

    @Test
    fun replyIntentWithoutTargetKeepsExactText() {
        val routed = IntentRouter.route("Reply: I will reach in 20 minutes")
        assertEquals(IntentRouter.Route.NOTIFICATION_REPLY, routed.route)
        assertNull(routed.replyTargetHint)
        assertEquals("I will reach in 20 minutes", routed.replyText)
    }

    @Test
    fun replyIntentWithTargetExtractsBothParts() {
        val routed = IntentRouter.route("reply to Mom: Running 5 minutes late")
        assertEquals(IntentRouter.Route.NOTIFICATION_REPLY, routed.route)
        assertEquals("Mom", routed.replyTargetHint)
        assertEquals("Running 5 minutes late", routed.replyText)
    }

    @Test
    fun notificationQuestionsRouteLocally() {
        assertEquals(
            IntentRouter.Route.NOTIFICATION_LAST,
            IntentRouter.route("What was that?").route
        )
        assertEquals(
            IntentRouter.Route.NOTIFICATION_READ,
            IntentRouter.route("read my notifications").route
        )
        assertEquals(
            IntentRouter.Route.NOTIFICATION_READ,
            IntentRouter.route("Summarize my notifications").route
        )
    }

    @Test
    fun wakeOnlyAndPassthrough() {
        assertEquals(IntentRouter.Route.WAKE_ONLY, IntentRouter.route("").route)
        assertEquals(
            IntentRouter.Route.PASSTHROUGH,
            IntentRouter.route("open WhatsApp").route
        )
        assertTrue(IntentRouter.containsWakePhrase("hey marcus call mom"))
        assertEquals("call mom", IntentRouter.afterWakePhrase("hey marcus call mom"))
        assertEquals("", IntentRouter.afterWakePhrase("Hey Marcus"))
    }

    // ------------------------------------------------- NotificationContextEngine

    @Before
    fun resetEngine() {
        NotificationContextEngine.clear()
    }

    @Test
    fun sensitiveNotificationsAreRedactedAndNeverStoredVerbatim() {
        assertTrue(NotificationContextEngine.isSensitiveText("Your OTP is 123456"))
        assertTrue(NotificationContextEngine.isSensitiveText("Your verification code is 4821"))
        assertFalse(NotificationContextEngine.isSensitiveText("Running late, see you soon"))

        val stored = NotificationContextEngine.record(
            key = "k1",
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            title = "Mom",
            text = "Your OTP is 123456",
            postedAtMillis = 1_000L,
            hasReplyAction = true
        )
        assertEquals(NotificationContextEngine.REDACTED, stored?.text)
        assertEquals(
            NotificationContextEngine.REDACTED,
            NotificationContextEngine.latest()?.text
        )
    }

    @Test
    fun replyTargetPrefersNewestReplyableNotification() {
        NotificationContextEngine.record(
            key = "a", packageName = "com.whatsapp", appLabel = "WhatsApp",
            title = "Dad", text = "Call me", postedAtMillis = 1L, hasReplyAction = false
        )
        NotificationContextEngine.record(
            key = "b", packageName = "com.whatsapp", appLabel = "WhatsApp",
            title = "Mom", text = "Running late", postedAtMillis = 2L, hasReplyAction = true
        )

        assertEquals("b", NotificationContextEngine.findReplyTarget(null)?.key)
        assertEquals("b", NotificationContextEngine.findReplyTarget("Mom")?.key)
        assertEquals("b", NotificationContextEngine.recent(3).first().key)
    }

    @Test
    fun allowlistBlocksOtherPackages() {
        val stored = NotificationContextEngine.record(
            key = "k", packageName = "com.whatsapp", appLabel = "WhatsApp",
            title = "Mom", text = "Hi", postedAtMillis = 1L, hasReplyAction = false,
            allowedPackages = setOf("com.other")
        )
        assertNull(stored)
        assertNull(NotificationContextEngine.latest())
    }

    // ------------------------------------------------------- ProactiveVoicePolicy

    @Test
    fun quietHoursWindow() {
        assertTrue(ProactiveVoicePolicy.isQuietHour(23, quietHoursEnabled = true))
        assertTrue(ProactiveVoicePolicy.isQuietHour(3, quietHoursEnabled = true))
        assertFalse(ProactiveVoicePolicy.isQuietHour(12, quietHoursEnabled = true))
        assertFalse(ProactiveVoicePolicy.isQuietHour(23, quietHoursEnabled = false))
    }

    @Test
    fun followUpFiresOnceOnlyForUnresolvedActiveSessions() {
        fun should(
            muted: Boolean = false,
            hour: Int = 12,
            unresolved: Boolean = true,
            spoken: Boolean = false
        ) = ProactiveVoicePolicy.shouldFollowUp(
            proactiveEnabled = true,
            globalMicMuted = muted,
            quietHoursEnabled = true,
            hourOfDay = hour,
            sessionActive = true,
            unresolved = unresolved,
            alreadySpokenThisSession = spoken
        )

        assertTrue(should())
        assertFalse(should(muted = true))
        assertFalse(should(hour = 23))
        assertFalse(should(unresolved = false))
        assertFalse(should(spoken = true))
    }

    // ----------------------------------------------------------------- Persona

    @Test
    fun spokenLinesUseMyLordAddress() {
        assertEquals(
            "I am here, my lord.",
            MarcusPersonaEngine.spokenLine(MarcusPersonaEngine.SpokenLine.HERE)
        )
        assertEquals("Calling Mom, my lord.", MarcusPersonaEngine.callingLine("Mom"))
        assertEquals(
            "Sending your reply, my lord.",
            MarcusPersonaEngine.sendingReplyLine()
        )
        assertTrue(MarcusPersonaEngine.PERSONALITY_INSTRUCTION.contains("my lord"))
    }
}
