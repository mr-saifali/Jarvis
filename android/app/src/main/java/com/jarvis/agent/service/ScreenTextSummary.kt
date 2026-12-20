package com.jarvis.agent.service

internal data class ScreenTextSummary(val text: String, val truncated: Boolean)

internal enum class ScreenTextStatus {
    SUCCESS,
    EMPTY,
    UNAVAILABLE,
    ERROR
}

internal data class ScreenTextCaptureResult(
    val status: ScreenTextStatus,
    val packageName: String = "",
    val summary: ScreenTextSummary? = null,
    val message: String
)

/** Password and editable nodes are excluded before either text or content description is read. */
internal fun shouldExcludeScreenTextNode(
    isPassword: Boolean,
    isEditable: Boolean,
    viewIdResourceName: String?
): Boolean {
    val id = viewIdResourceName.orEmpty().lowercase()
    return isPassword || isEditable ||
        "password" in id || "passwd" in id || "pin_entry" in id
}

/** Bounded, on-device summary of accessibility-visible text; no image or network payload. */
internal fun summarizeScreenTexts(
    values: List<String>,
    maxItems: Int = 10,
    maxChars: Int = 480
): ScreenTextSummary {
    require(maxItems > 0 && maxChars > 0)
    val clean = values
        .map { it.replace(Regex("\\s+"), " ").trim() }
        .filter { it.isNotEmpty() }
        .distinct()
    val builder = StringBuilder()
    var truncated = clean.size > maxItems

    for (item in clean.take(maxItems)) {
        val separator = if (builder.isEmpty()) "" else " · "
        val remaining = maxChars - builder.length - separator.length
        if (remaining <= 0) {
            truncated = true
            break
        }
        val piece = item.take(remaining)
        builder.append(separator).append(piece)
        if (piece.length < item.length) {
            truncated = true
            break
        }
    }
    return ScreenTextSummary(builder.toString(), truncated)
}

internal fun screenTextFailureMessage(status: ScreenTextStatus): String = when (status) {
    ScreenTextStatus.EMPTY -> "No readable text was exposed. The screen may be blank, secure, or custom-drawn."
    ScreenTextStatus.UNAVAILABLE -> "Accessibility is not connected or no active window is available. No screen text was read."
    ScreenTextStatus.ERROR -> "Android could not read this window. It may be secure or accessibility access may be restricted."
    ScreenTextStatus.SUCCESS -> ""
}
