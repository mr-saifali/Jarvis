package com.jarvis.agent.service

import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingNudgeGeometryTest {
    @Test
    fun positionAvoidsStatusAndNavigationInsets() {
        val position = safeNudgePosition(
            rawX = 20,
            rawY = 0,
            width = 320,
            height = 72,
            displayWidth = 1080,
            displayHeight = 2400,
            safeLeft = 0,
            safeTop = 90,
            safeRight = 0,
            safeBottom = 120,
            margin = 24
        )

        assertEquals(24, position.x)
        assertEquals(114, position.y)
    }

    @Test
    fun rotationClampsExistingPositionToNarrowerSafeArea() {
        val position = safeNudgePosition(
            rawX = 900,
            rawY = 1800,
            width = 360,
            height = 500,
            displayWidth = 1080,
            displayHeight = 2400,
            safeLeft = 30,
            safeTop = 80,
            safeRight = 30,
            safeBottom = 100,
            margin = 24
        )

        assertEquals(666, position.x)
        assertEquals(1776, position.y)
    }

    @Test
    fun releaseSnapsToNearestSafeEdge() {
        assertEquals(
            24,
            nearestSafeEdgeX(100, 48, 1080, 0, 0, 24)
        )
        assertEquals(
            1008,
            nearestSafeEdgeX(900, 48, 1080, 0, 0, 24)
        )
    }

    @Test
    fun compactAndExpandedWidthsRespectAvailableSpace() {
        assertEquals(320, responsiveNudgeWidth(1080, 0, 0, 24, 320))
        assertEquals(360, responsiveNudgeWidth(1080, 0, 0, 24, 360))
        assertEquals(312, responsiveNudgeWidth(360, 0, 0, 24, 360))
        assertEquals(1, responsiveNudgeWidth(20, 0, 0, 24, 360))
    }

    @Test
    fun expandedHeightIsBoundedAfterRotation() {
        assertEquals(572, boundedNudgeHeight(800, 80, 100, 24, 900))
        assertEquals(240, boundedNudgeHeight(800, 80, 100, 24, 240))
    }
}
