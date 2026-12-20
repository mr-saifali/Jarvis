package com.jarvis.agent.service

import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingNudgeGeometryTest {
    @Test
    fun reportedCutoutCentersTheVisibleDiscAndKeepsItOnScreen() {
        val geometry = collapsedNudgeGeometry(
            displayWidth = 1080,
            containerSize = 44,
            discSize = 32,
            cutoutCenterX = 540,
            cutoutCenterY = 8,
            safeTop = 32,
            fallbackMargin = 4
        )

        assertEquals(540, geometry.centerX)
        assertEquals(16, geometry.centerY)
        assertEquals(518, geometry.containerX)
        assertEquals(-6, geometry.containerY)
        assertEquals(0, geometry.containerY + (44 - 32) / 2)
    }

    @Test
    fun missingCutoutUsesSafeTopCenterFallback() {
        val geometry = collapsedNudgeGeometry(
            displayWidth = 1080,
            containerSize = 44,
            discSize = 32,
            cutoutCenterX = null,
            cutoutCenterY = null,
            safeTop = 24,
            fallbackMargin = 4
        )

        assertEquals(540, geometry.centerX)
        assertEquals(44, geometry.centerY)
        assertEquals(22, geometry.containerY)
        assertEquals(28, geometry.containerY + (44 - 32) / 2)
    }

    @Test
    fun cornerCutoutDoesNotClipTheDiscHorizontally() {
        val geometry = collapsedNudgeGeometry(
            displayWidth = 1080,
            containerSize = 44,
            discSize = 32,
            cutoutCenterX = 2,
            cutoutCenterY = 12,
            safeTop = 32,
            fallbackMargin = 4
        )

        assertEquals(16, geometry.centerX)
        assertEquals(16, geometry.centerY)
        assertEquals(0, geometry.containerX + (44 - 32) / 2)
    }
}
