package com.jarvis.agent.service

import com.jarvis.agent.data.OperatorProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingNudgeStateTest {
    @Test
    fun compactMessagesAreShortSingleLineAndBounded() {
        val message = compactNudgeText("  Your   reminder\nis ready.  ")
        assertEquals("Your reminder is ready.", message)
        assertEquals(72, compactNudgeText("x".repeat(200)).length)
        assertTrue(compactNudgeText("x".repeat(200)).endsWith("…"))
    }

    @Test
    fun failuresAndApprovalsDoNotBecomeSuccessResults() {
        val failure = CommandOutcome("Failed", CommandState.FAILED, OperatorProfile())
        val approval = CommandOutcome("Review", CommandState.APPROVAL, OperatorProfile())
        val answer = CommandOutcome("Done", CommandState.BRAIN_ANSWER, OperatorProfile())

        assertEquals(FloatingNudgeState.ERROR, outcomeNudgeState(failure))
        assertEquals(FloatingNudgeState.NUDGE, outcomeNudgeState(approval))
        assertEquals(FloatingNudgeState.RESULT, outcomeNudgeState(answer))
        assertTrue(outcomeIsPersistent(failure))
        assertTrue(outcomeIsPersistent(approval))
        assertFalse(outcomeIsPersistent(answer))
    }

    @Test
    fun onlyOrdinaryCompactNudgesAndResultsAutoHide() {
        val ordinary = NudgeUiModel(state = FloatingNudgeState.RESULT)
        val expanded = ordinary.copy(expanded = true)
        val approval = NudgeUiModel(
            state = FloatingNudgeState.NUDGE,
            persistent = true
        )
        val error = NudgeUiModel(state = FloatingNudgeState.ERROR, persistent = true)
        val busy = NudgeUiModel(state = FloatingNudgeState.EXECUTING, busy = true)

        assertTrue(shouldAutoHideNudge(ordinary))
        assertEquals(8_000L, autoHideDelayMillis(ordinary))
        assertFalse(shouldAutoHideNudge(expanded))
        assertFalse(shouldAutoHideNudge(approval))
        assertFalse(shouldAutoHideNudge(error))
        assertFalse(shouldAutoHideNudge(busy))
    }

    @Test
    fun expansionPreservesActivityAndMinimizeRestoresCompactState() {
        val machine = FloatingNudgeStateMachine()
        machine.update(
            FloatingNudgeState.RESULT,
            message = "Done",
            task = "Real request",
            persistent = false
        )
        machine.expand()
        assertTrue(machine.model.expanded)
        assertEquals(FloatingNudgeState.RESULT, machine.model.state)

        machine.minimize()
        assertFalse(machine.model.expanded)
        assertEquals(FloatingNudgeState.RESULT, machine.model.state)

        machine.update(FloatingNudgeState.LISTENING, busy = true)
        machine.expand()
        assertEquals(FloatingNudgeState.LISTENING, machine.model.state)
        assertTrue(machine.model.expanded)
    }

    @Test
    fun persistentStatesCannotBeSwipeDismissed() {
        val error = NudgeUiModel(state = FloatingNudgeState.ERROR, persistent = true)
        val result = NudgeUiModel(state = FloatingNudgeState.RESULT)
        assertFalse(canSwipeDismissNudge(error))
        assertTrue(canSwipeDismissNudge(result))
    }

    @Test
    fun quickActionsFollowTheActualTaskState() {
        val approval = CommandOutcome("Review", CommandState.APPROVAL, OperatorProfile())
        assertEquals(
            listOf("review", "cancel"),
            quickActionsFor(FloatingNudgeState.NUDGE, approval, true).map { it.id }
        )
        assertEquals(
            listOf("retry", "dismiss"),
            quickActionsFor(FloatingNudgeState.ERROR, null, true).map { it.id }
        )
        assertEquals(
            listOf("new", "open"),
            quickActionsFor(FloatingNudgeState.EXPANDED, null, false).map { it.id }
        )
    }

    @Test
    fun onlyHorizontalFlingsDismissAndSlowDragsOnlyMove() {
        assertTrue(
            shouldDismissNudgeSwipe(
                velocityX = 900f,
                velocityY = 50f,
                distanceX = 120f,
                state = FloatingNudgeState.RESULT,
                velocityThreshold = 650f,
                distanceThreshold = 40f
            )
        )
        assertFalse(
            shouldDismissNudgeSwipe(
                velocityX = 200f,
                velocityY = 20f,
                distanceX = 120f,
                state = FloatingNudgeState.RESULT,
                velocityThreshold = 650f,
                distanceThreshold = 40f
            )
        )
        assertFalse(
            shouldDismissNudgeSwipe(
                velocityX = 900f,
                velocityY = 50f,
                distanceX = 120f,
                state = FloatingNudgeState.IDLE,
                velocityThreshold = 650f,
                distanceThreshold = 40f
            )
        )
    }
}
