package com.jarvis.agent.service

/** Pixel geometry for the collapsed camera nudge; keeps the visible disc on screen. */
internal data class CollapsedNudgeGeometry(
    val centerX: Int,
    val centerY: Int,
    val containerX: Int,
    val containerY: Int
)

internal fun collapsedNudgeGeometry(
    displayWidth: Int,
    containerSize: Int,
    discSize: Int,
    cutoutCenterX: Int?,
    cutoutCenterY: Int?,
    safeTop: Int,
    fallbackMargin: Int
): CollapsedNudgeGeometry {
    require(displayWidth >= discSize) { "Display must fit the collapsed nudge" }
    require(discSize > 0) { "Nudge disc must have a positive size" }
    require(containerSize >= discSize) { "Touch container must contain the nudge disc" }

    val discRadius = discSize / 2
    val centerX = (cutoutCenterX ?: (displayWidth / 2)).coerceIn(discRadius, displayWidth - discRadius)
    val centerY = cutoutCenterY?.coerceAtLeast(discRadius)
        ?: (safeTop + discRadius + fallbackMargin)
    return CollapsedNudgeGeometry(
        centerX = centerX,
        centerY = centerY,
        containerX = centerX - containerSize / 2,
        containerY = centerY - containerSize / 2
    )
}
