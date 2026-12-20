package com.jarvis.agent.service

internal data class SafeNudgePosition(val x: Int, val y: Int)

internal fun safeNudgePosition(
    rawX: Int,
    rawY: Int,
    width: Int,
    height: Int,
    displayWidth: Int,
    displayHeight: Int,
    safeLeft: Int,
    safeTop: Int,
    safeRight: Int,
    safeBottom: Int,
    margin: Int
): SafeNudgePosition {
    val minX = safeLeft + margin
    val maxX = (displayWidth - safeRight - margin - width).coerceAtLeast(minX)
    val minY = safeTop + margin
    val maxY = (displayHeight - safeBottom - margin - height).coerceAtLeast(minY)
    return SafeNudgePosition(
        x = rawX.coerceIn(minX, maxX),
        y = rawY.coerceIn(minY, maxY)
    )
}

internal fun nearestSafeEdgeX(
    currentX: Int,
    width: Int,
    displayWidth: Int,
    safeLeft: Int,
    safeRight: Int,
    margin: Int
): Int {
    val minX = safeLeft + margin
    val maxX = (displayWidth - safeRight - margin - width).coerceAtLeast(minX)
    val clamped = currentX.coerceIn(minX, maxX)
    val viewCenter = clamped + width / 2
    val safeCenter = (safeLeft + displayWidth - safeRight) / 2
    return if (viewCenter <= safeCenter) minX else maxX
}

internal fun responsiveNudgeWidth(
    displayWidth: Int,
    safeLeft: Int,
    safeRight: Int,
    margin: Int,
    maximumWidth: Int
): Int {
    val available = (displayWidth - safeLeft - safeRight - margin * 2)
        .coerceAtLeast(1)
    return available.coerceAtMost(maximumWidth.coerceAtLeast(1))
}

internal fun boundedNudgeHeight(
    displayHeight: Int,
    safeTop: Int,
    safeBottom: Int,
    margin: Int,
    desiredHeight: Int
): Int = desiredHeight.coerceAtLeast(1).coerceAtMost(
    (displayHeight - safeTop - safeBottom - margin * 2).coerceAtLeast(1)
)
