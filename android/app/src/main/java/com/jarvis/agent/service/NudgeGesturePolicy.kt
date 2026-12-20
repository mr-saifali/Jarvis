package com.jarvis.agent.service

import kotlin.math.abs

internal fun shouldDismissNudgeSwipe(
    velocityX: Float,
    velocityY: Float,
    distanceX: Float,
    state: FloatingNudgeState,
    velocityThreshold: Float,
    distanceThreshold: Float
): Boolean = state != FloatingNudgeState.IDLE &&
    abs(distanceX) >= distanceThreshold &&
    abs(velocityX) >= velocityThreshold &&
    abs(velocityX) > abs(velocityY) * 1.4f
