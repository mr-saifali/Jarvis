package com.jarvis.agent

import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

class ExecutionStoreTest {

    @Test
    fun phoneAckTurnsQueuedChatIntoHumanDone() {
        ExecutionStore.clear()
        val id = ExecutionStore.begin("45 gana chalao", AutonomyMode.AUTO, "Voice")
        ExecutionStore.complete(
            id,
            CommandOutcome(
                "Bss abhi krta hu sir… volume 45%, gaana play bhej diya.",
                CommandState.QUEUED,
                OperatorProfile(),
                commandId = "ack-1"
            )
        )
        val actions = JSONArray().put(JSONObject().put("type", "set_volume").put("level", 45))
            .put(JSONObject().put("type", "media_control").put("command", "play"))
        val reply = ExecutionStore.resolveCommandAck("ack-1", true, actions)
        val updated = ExecutionStore.entries.value.first { it.id == id }
        assertEquals(CommandState.COMPLETED, updated.outcome?.state)
        assertEquals(reply, updated.outcome?.message)
        assertTrue(reply!!.contains("volume 45%"))
        assertTrue(reply.contains("gaana play"))
        assertTrue(reply.matches(Regex("^(Done|Ho gaya|Perfect|Boss|Ji sir).*")))
    }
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
    fun friendlyStatusLabelsStayHonestAndHuman() {
        assertEquals("Ho gaya", friendlyStatusLabel(CommandState.COMPLETED))
        assertEquals("Ho gaya", friendlyStatusLabel(CommandState.LOCAL_EXECUTED))
        assertEquals("Jawab mil gaya", friendlyStatusLabel(CommandState.BRAIN_ANSWER))
        assertEquals("Bhej diya · abhi kar raha hu", friendlyStatusLabel(CommandState.QUEUED))
        assertEquals("Approve ka intezaar", friendlyStatusLabel(CommandState.APPROVAL))
        assertEquals("Cancel kar diya", friendlyStatusLabel(CommandState.CANCELLED))
        assertEquals("Thoda issue aaya", friendlyStatusLabel(CommandState.ERROR))
        assertEquals("Ho gaya", friendlyStatusLabel(CommandState.SANDBOX_SUCCEEDED))
        assertEquals("Nahi chal paya", friendlyStatusLabel(CommandState.SANDBOX_FAILED))
        assertTrue(friendlyStatusLabel(CommandState.QUEUED).contains("abhi kar raha hu"))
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
