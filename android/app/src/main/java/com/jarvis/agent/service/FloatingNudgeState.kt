package com.jarvis.agent.service

internal enum class FloatingNudgeState {
    IDLE,
    NUDGE,
    EXPANDED,
    LISTENING,
    THINKING,
    EXECUTING,
    RESULT,
    ERROR
}

internal data class NudgeUiModel(
    val state: FloatingNudgeState = FloatingNudgeState.IDLE,
    val expanded: Boolean = false,
    val message: String = "",
    val task: String = "",
    val detail: String = "",
    val busy: Boolean = false,
    val status: String = "Ready",
    val persistent: Boolean = false
) {
    val waveformActive: Boolean
        get() = state == FloatingNudgeState.LISTENING || state == FloatingNudgeState.THINKING
    val showProgress: Boolean
        get() = state == FloatingNudgeState.EXECUTING || state == FloatingNudgeState.THINKING
}

internal data class NudgeQuickAction(
    val id: String,
    val label: String,
    val prompt: String? = null,
    val requiresReview: Boolean = false
)

/**
 * UI-independent state machine. Expansion is orthogonal to activity: opening the card never
 * erases a result, approval, listening, thinking, or executing state.
 */
internal class FloatingNudgeStateMachine {
    var model: NudgeUiModel = NudgeUiModel()
        private set

    fun update(
        state: FloatingNudgeState,
        message: String = model.message,
        task: String = model.task,
        detail: String = model.detail,
        status: String = state.label(),
        busy: Boolean = state.isBusy(),
        persistent: Boolean = state == FloatingNudgeState.ERROR || state.isBusy(),
        expanded: Boolean = model.expanded
    ) {
        if (state == FloatingNudgeState.IDLE) {
            model = NudgeUiModel()
            return
        }
        model = model.copy(
            state = state,
            expanded = expanded || state == FloatingNudgeState.EXPANDED,
            message = message,
            task = task,
            detail = detail,
            busy = busy,
            status = status,
            persistent = persistent
        )
    }

    fun expand() {
        if (model.expanded) return
        model = if (model.state == FloatingNudgeState.IDLE) {
            model.copy(
                state = FloatingNudgeState.EXPANDED,
                expanded = true,
                status = "Assistant",
                persistent = false,
                busy = false
            )
        } else {
            model.copy(expanded = true)
        }
    }

    fun minimize() {
        if (!model.expanded) return
        if (model.state == FloatingNudgeState.EXPANDED) {
            model = NudgeUiModel()
            return
        }
        model = model.copy(
            expanded = false,
            busy = model.state.isBusy()
        )
    }

    fun dismiss() {
        model = NudgeUiModel()
    }
}

internal fun FloatingNudgeState.isBusy(): Boolean =
    this == FloatingNudgeState.LISTENING ||
        this == FloatingNudgeState.THINKING ||
        this == FloatingNudgeState.EXECUTING

internal fun FloatingNudgeState.label(): String = when (this) {
    FloatingNudgeState.IDLE -> "Ready"
    FloatingNudgeState.NUDGE -> "Update"
    FloatingNudgeState.EXPANDED -> "Assistant"
    FloatingNudgeState.LISTENING -> "Listening"
    FloatingNudgeState.THINKING -> "Thinking"
    FloatingNudgeState.EXECUTING -> "Working"
    FloatingNudgeState.RESULT -> "Done"
    FloatingNudgeState.ERROR -> "Attention"
}

internal fun compactNudgeText(raw: String, maxChars: Int = 72): String {
    require(maxChars > 0)
    val clean = raw.replace(Regex("\\s+"), " ").trim()
    if (clean.length <= maxChars) return clean
    return clean.take((maxChars - 1).coerceAtLeast(0)).trimEnd() + "…"
}

internal fun outcomeNudgeState(outcome: CommandOutcome): FloatingNudgeState = when (outcome.state) {
    CommandState.LOCAL_FAILED,
    CommandState.FAILED,
    CommandState.SANDBOX_FAILED,
    CommandState.ERROR -> FloatingNudgeState.ERROR
    CommandState.APPROVAL,
    CommandState.QUEUED -> FloatingNudgeState.NUDGE
    else -> FloatingNudgeState.RESULT
}

internal fun outcomeIsPersistent(outcome: CommandOutcome): Boolean =
    outcome.state == CommandState.APPROVAL ||
        outcome.state == CommandState.QUEUED ||
        outcomeNudgeState(outcome) == FloatingNudgeState.ERROR

internal fun outcomeDisplayMessage(outcome: CommandOutcome): String = when (outcome.state) {
    CommandState.APPROVAL -> "Approval needed · ${outcome.message}"
    CommandState.QUEUED -> "Queued · execution not confirmed. ${outcome.message}"
    CommandState.CANCELLED -> "Cancelled · ${outcome.message}"
    CommandState.LOCAL_FAILED,
    CommandState.FAILED,
    CommandState.SANDBOX_FAILED,
    CommandState.ERROR -> "Needs attention · ${outcome.message}"
    else -> outcome.message
}

internal fun outcomeCompactMessage(outcome: CommandOutcome): String =
    compactNudgeText(outcomeDisplayMessage(outcome))

internal fun shouldAutoHideNudge(model: NudgeUiModel): Boolean =
    !model.expanded && !model.persistent && !model.busy &&
        (model.state == FloatingNudgeState.NUDGE || model.state == FloatingNudgeState.RESULT)

internal fun autoHideDelayMillis(model: NudgeUiModel): Long = when (model.state) {
    FloatingNudgeState.RESULT -> 8_000L
    FloatingNudgeState.NUDGE -> 6_000L
    else -> 0L
}

internal fun canSwipeDismissNudge(model: NudgeUiModel): Boolean =
    !model.expanded && model.state != FloatingNudgeState.IDLE &&
        model.state != FloatingNudgeState.EXPANDED && !model.persistent && !model.busy

internal fun quickActionsFor(
    state: FloatingNudgeState,
    outcome: CommandOutcome?,
    hasPrompt: Boolean
): List<NudgeQuickAction> = when {
    outcome?.state == CommandState.APPROVAL -> listOf(
        NudgeQuickAction("review", "Review"),
        NudgeQuickAction("cancel", "Cancel")
    )
    outcome?.state == CommandState.QUEUED -> listOf(
        NudgeQuickAction("cancel", "Cancel queued"),
        NudgeQuickAction("open", "Full assistant")
    )
    state == FloatingNudgeState.ERROR && hasPrompt -> listOf(
        NudgeQuickAction("retry", "Retry"),
        NudgeQuickAction("dismiss", "Dismiss")
    )
    state == FloatingNudgeState.ERROR -> listOf(
        NudgeQuickAction("dismiss", "Dismiss"),
        NudgeQuickAction("open", "Full assistant")
    )
    state == FloatingNudgeState.RESULT -> listOf(
        NudgeQuickAction("new", "New request"),
        NudgeQuickAction("dismiss", "Dismiss")
    )
    state == FloatingNudgeState.LISTENING -> listOf(
        NudgeQuickAction("stop_voice", "Stop listening"),
        NudgeQuickAction("minimize", "Minimize")
    )
    state == FloatingNudgeState.THINKING || state == FloatingNudgeState.EXECUTING -> listOf(
        NudgeQuickAction("minimize", "Minimize"),
        NudgeQuickAction("open", "Full assistant")
    )
    else -> listOf(
        NudgeQuickAction("new", "New request"),
        NudgeQuickAction("open", "Full assistant")
    )
}
