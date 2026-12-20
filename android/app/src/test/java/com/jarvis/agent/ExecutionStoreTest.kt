package com.jarvis.agent

import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionStoreTest {
    @Test
    fun sessionHistoryIsBoundedAndKeepsNewestFirst() {
        repeat(105) { index ->
            ExecutionStore.begin("message $index", AutonomyMode.AUTO, "Test")
        }

        val entries = ExecutionStore.entries.value
        assertEquals(100, entries.size)
        assertEquals("message 104", entries.first().prompt)
        assertEquals("message 5", entries.last().prompt)
    }

    @Test
    fun chatReceiptPreservesPendingApprovalAndConfirmedReplacement() {
        val id = ExecutionStore.begin("Send the reviewed message", AutonomyMode.AUTO, "Test")
        assertNull(ExecutionStore.entries.value.first { it.id == id }.outcome)

        val approval = CommandOutcome(
            "Awaiting approval; nothing has run.",
            CommandState.APPROVAL,
            OperatorProfile(),
            commandId = "command-1"
        )
        ExecutionStore.complete(id, approval)
        val awaiting = ExecutionStore.entries.value.first { it.id == id }
        assertEquals(CommandState.APPROVAL, awaiting.outcome?.state)
        assertEquals("command-1", awaiting.outcome?.commandId)

        val queued = approval.copy(
            message = "Approval accepted; execution is not confirmed.",
            state = CommandState.QUEUED
        )
        ExecutionStore.replaceOutcome(id, queued, "Approval result")
        val replaced = ExecutionStore.entries.value.first { it.id == id }
        assertEquals(CommandState.QUEUED, replaced.outcome?.state)
        assertEquals("Approval result", replaced.events.last().title)
        assertTrue(replaced.events.any { it.title == awaiting.outcome?.statusLabel })
    }

    @Test
    fun friendlyStatusLabelsStayHonest() {
        assertEquals("Done", friendlyStatusLabel(CommandState.COMPLETED))
        assertEquals("Done — ran on this phone", friendlyStatusLabel(CommandState.LOCAL_EXECUTED))
        assertEquals("Answered", friendlyStatusLabel(CommandState.BRAIN_ANSWER))
        assertEquals("Queued — not done yet", friendlyStatusLabel(CommandState.QUEUED))
        assertEquals("Waiting for your approval", friendlyStatusLabel(CommandState.APPROVAL))
        assertEquals("Cancelled", friendlyStatusLabel(CommandState.CANCELLED))
        assertEquals("Not confirmed", friendlyStatusLabel(CommandState.ERROR))
        assertEquals("Sandbox finished", friendlyStatusLabel(CommandState.SANDBOX_SUCCEEDED))
        assertEquals("Sandbox failed", friendlyStatusLabel(CommandState.SANDBOX_FAILED))
    }

    @Test
    fun clearStartsAFreshConversation() {
        ExecutionStore.begin("Temporary message", AutonomyMode.AUTO, "Test")
        assertTrue(ExecutionStore.entries.value.isNotEmpty())

        ExecutionStore.clear()

        assertEquals(emptyList<WorkbenchEntry>(), ExecutionStore.entries.value)
    }

    @Test
    fun failedActionEventDoesNotEraseThePreviousReceipt() {
        val id = ExecutionStore.begin("Cancel queued work", AutonomyMode.AUTO, "Test")
        val queued = CommandOutcome(
            "Queued; not completed.",
            CommandState.QUEUED,
            OperatorProfile(),
            commandId = "command-2"
        )
        ExecutionStore.complete(id, queued)
        ExecutionStore.event(id, "Cancellation not confirmed", "Check history before retrying.", CommandState.ERROR)

        val entry = ExecutionStore.entries.value.first { it.id == id }
        assertEquals(CommandState.QUEUED, entry.outcome?.state)
        assertEquals(CommandState.ERROR, entry.events.last().tone)
        assertEquals("Check history before retrying.", entry.events.last().detail)
    }
}
