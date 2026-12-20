package com.jarvis.agent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FloatingNudgeEventsTest {
    @Test
    fun otherAppNotificationCopyNeverContainsTitleMessageOrSource() {
        val event = FloatingNudgeEvent(
            id = "notification-1",
            kind = FloatingNudgeEventKind.NOTIFICATION,
            message = "Private title",
            detail = "Private message",
            source = "Private app",
            createdAt = 1_000L
        )

        val copy = nudgeEventCopy(event)
        val rendered = listOf(copy.task, copy.message, copy.detail).joinToString(" ")
        assertEquals("New notification", copy.message)
        assertFalse(rendered.contains("Private title"))
        assertFalse(rendered.contains("Private message"))
        assertFalse(rendered.contains("Private app"))
    }

    @Test
    fun reminderCopyIsBoundedButKeepsTheUsersOwnReminder() {
        val copy = nudgeEventCopy(
            FloatingNudgeEvent(
                id = "reminder-1",
                kind = FloatingNudgeEventKind.REMINDER,
                message = "  Drink\nwater  ",
                detail = "Posted by Marcus",
                source = "Reminder",
                createdAt = 1_000L
            )
        )

        assertEquals("Drink water", copy.message)
        assertEquals("Reminder", copy.task)
    }
}
