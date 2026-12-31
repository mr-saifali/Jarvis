package com.jarvis.agent.service

import com.jarvis.agent.data.OperatorProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidReceiptTest {
    @Test
    fun receiptLabelsDistinguishAndroidBrainAndUnknownSources() {
        val android = CommandActionReceipt("Torch", "set_flashlight", "done", source = "android")
        val brain = CommandActionReceipt("Note", "save_to_vault", "done", source = "brain")
        val unknown = CommandActionReceipt("Legacy", "open_app", "done")
        val sandbox = CommandActionReceipt("Terminal", "sandbox_terminal", "done", source = "sandbox")
        assertEquals("Phone ne accept kiya", android.receiptStatusLabel)
        assertEquals("Ho gaya", brain.receiptStatusLabel)
        assertEquals("Ho gaya", unknown.receiptStatusLabel)
        assertEquals("Sandbox me chal gaya", sandbox.receiptStatusLabel)
        assertEquals("Bheja hai · jawab baaki", CommandActionReceipt("Volume", "set_volume", "queued").receiptStatusLabel)
    }

    @Test
    fun completedReceiptSeparatesAndroidAcceptanceFromBrainDoneSteps() {
        val receipt = formatAndroidReceipt(
            "completed",
            AndroidReceiptCounts(accepted = 2, brainCompleted = 1)
        )
        assertTrue(receipt.contains("Android accepted 2/2"))
        assertTrue(receipt.contains("Brain had already reported 1 separate step(s) done"))
        assertTrue(receipt.contains("not independent verification"))
        assertFalse(receipt.contains("External delivery succeeded"))
    }

    @Test
    fun failedReceiptKeepsEveryNegativeStateVisible() {
        val receipt = formatAndroidReceipt(
            "failed",
            AndroidReceiptCounts(accepted = 1, failed = 1, blocked = 1, skipped = 1, unreported = 1)
        )
        assertTrue(receipt.contains("Android receipt failed"))
        assertTrue(receipt.contains("accepted 1/5"))
        assertTrue(receipt.contains("1 failed"))
        assertTrue(receipt.contains("1 blocked"))
        assertTrue(receipt.contains("1 skipped"))
        assertTrue(receipt.contains("1 without a reported result"))
    }

    @Test
    fun mixedReceiptKeepsBrainFailureVisibleAlongsideAndroidAcceptance() {
        val receipt = formatAndroidReceipt(
            "failed",
            AndroidReceiptCounts(accepted = 1, brainCompleted = 1, brainIncomplete = 1)
        )
        assertTrue(receipt.contains("Android receipt failed"))
        assertTrue(receipt.contains("accepted 1/1"))
        assertTrue(receipt.contains("Brain had already reported 1 separate step(s) done"))
        assertTrue(receipt.contains("Brain had already marked 1 separate step(s) blocked"))
        assertFalse(receipt.contains("Android accepted 1/1 action step(s) · Brain"))
    }

    @Test
    fun approvalRequiresCompleteActionReviewDetails() {
        val receipt = CommandActionReceipt(
            "Message",
            "send_message",
            "awaiting_approval",
            reviewDetail = "{\"recipient\":\"Mom\",\"message\":\"hello\"}"
        )
        val ready = CommandOutcome(
            "Review required",
            CommandState.APPROVAL,
            OperatorProfile(),
            commandId = "command-review",
            actionReceipts = listOf(receipt)
        )
        assertTrue(ready.approvalReviewReady)
        assertFalse(ready.copy(actionReceipts = listOf(receipt.copy(reviewDetail = ""))).approvalReviewReady)
        assertFalse(ready.copy(actionReceipts = listOf(receipt.copy(reviewDetail = " \n"))).approvalReviewReady)
        assertFalse(ready.copy(actionReceipts = emptyList()).approvalReviewReady)
        assertFalse(ready.copy(commandId = "").approvalReviewReady)
        assertFalse(ready.copy(commandId = " ").approvalReviewReady)
        assertFalse(ready.copy(state = CommandState.QUEUED).approvalReviewReady)
    }

    @Test
    fun completedStateRequiresNonemptySuccessfulActionReceipts() {
        val done = CommandActionReceipt("DND", "set_dnd", "done")
        assertTrue(successfulActionReceipts(listOf(done)))
        assertTrue(successfulActionReceipts(listOf(done.copy(status = "completed"))))
        assertFalse(successfulActionReceipts(emptyList()))
        assertFalse(successfulActionReceipts(listOf(done.copy(status = "queued"))))
        assertFalse(successfulActionReceipts(listOf(done, done.copy(status = "failed"))))
    }

    @Test
    fun localSuccessRequiresEveryActionToHaveDoneReceipt() {
        assertTrue(localExecutionSucceeded("completed", 2, 2, 2, 0))
        assertFalse(localExecutionSucceeded("completed", 2, 2, 1, 1))
        assertFalse(localExecutionSucceeded("completed", 2, 1, 1, 0))
        assertFalse(localExecutionSucceeded("failed", 2, 2, 2, 0))
        assertFalse(localExecutionSucceeded("completed", 0, 0, 0, 0))
    }

    @Test
    fun emptyAndBrainOnlyReceiptsDoNotClaimAndroidExecution() {
        val empty = formatAndroidReceipt("failed", AndroidReceiptCounts())
        assertTrue(empty.contains("no Android action result was returned"))
        assertFalse(empty.contains("Android accepted"))

        val brainOnly = formatAndroidReceipt(
            "completed",
            AndroidReceiptCounts(brainCompleted = 2)
        )
        assertTrue(brainOnly.contains("Android executed no additional step"))
        assertTrue(brainOnly.contains("No additional Android execution"))
        assertFalse(brainOnly.contains("Android accepted"))
    }
}
