package com.jarvis.agent.island

import com.jarvis.agent.service.island.DynamicIslandPositionManager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicIslandPositionManagerTest {

    private fun input(
        widthPx: Int = 1080,
        heightPx: Int = 2400,
        cutout: DynamicIslandPositionManager.IslandRect? = null,
        calibrationPx: Int = 0
    ) = DynamicIslandPositionManager.IslandGeometryInput(
        displayWidthPx = widthPx,
        displayHeightPx = heightPx,
        density = 3f,
        statusTopInsetPx = 72, // 24dp at density 3
        cutoutRect = cutout,
        calibrationOffsetPx = calibrationPx,
        compactPillHeightPx = 114, // 38dp compact capsule
        compactPillMinWidthPx = 378, // 126dp iPhone-proportion minimum
        compactPillHorizontalPaddingPx = 24, // 8dp
        windowVerticalPaddingPx = 18 // 6dp
    )

    private val centerCutout = DynamicIslandPositionManager.IslandRect(
        left = 420, top = 45, right = 660, bottom = 135
    ) // centre (540, 90) on a 1080-wide display

    @Test
    fun centeredCutoutCentersPillOnCamera() {
        val geometry = DynamicIslandPositionManager.compute(input(cutout = centerCutout))

        assertEquals(
            DynamicIslandPositionManager.IslandStrategy.TOP_CUTOUT_OVERLAY,
            geometry.strategy
        )
        assertTrue(geometry.isCutoutCentered)
        assertEquals(90, geometry.anchorCenterYPx)
        assertEquals(90 - 57, geometry.pillTopPx)
        assertEquals(540, geometry.pillCenterXPx)
    }

    @Test
    fun missingCutoutCentersOnStatusBarRow() {
        val geometry = DynamicIslandPositionManager.compute(input())

        assertEquals(
            DynamicIslandPositionManager.IslandStrategy.TOP_OVERLAY_BELOW_STATUS_BAR,
            geometry.strategy
        )
        assertFalse(geometry.isCutoutCentered)
        // Centre of the status-bar row: inset 72px / 2 = 36px, in line with the clock.
        assertEquals(36 - 57, geometry.pillTopPx)
        assertEquals(36, geometry.anchorCenterYPx)
        assertEquals(378, geometry.compactWidthPx)
    }

    @Test
    fun cornerCutoutIsNotTreatedAsTopCentered() {
        val corner = DynamicIslandPositionManager.IslandRect(0, 0, 120, 120)

        assertFalse(DynamicIslandPositionManager.isTopCenteredCutout(corner, 1080, 2400))
        val geometry = DynamicIslandPositionManager.compute(input(cutout = corner))
        assertEquals(
            DynamicIslandPositionManager.IslandStrategy.TOP_OVERLAY_BELOW_STATUS_BAR,
            geometry.strategy
        )
    }

    @Test
    fun calibrationIsAppliedAndClamped() {
        val shifted = DynamicIslandPositionManager.compute(
            input(cutout = centerCutout, calibrationPx = 90) // +30dp at density 3
        )
        assertEquals(90 - 57 + 90, shifted.pillTopPx)

        val clamped = DynamicIslandPositionManager.compute(
            input(cutout = centerCutout, calibrationPx = -100_000)
        )
        // Never hides more than half the capsule above the screen.
        assertEquals(-57, clamped.pillTopPx)
    }

    @Test
    fun rotationRecomputesCenterWithoutVerticalDrift() {
        // Landscape: same camera centre-Y, display centre-X moves to 1200.
        val landscapeCutout = DynamicIslandPositionManager.IslandRect(
            left = 1080, top = 45, right = 1320, bottom = 135
        )
        val geometry = DynamicIslandPositionManager.compute(
            input(widthPx = 2400, heightPx = 1080, cutout = landscapeCutout)
        )

        assertEquals(1200, geometry.pillCenterXPx)
        assertEquals(90, geometry.anchorCenterYPx)
        assertEquals(90 - 57, geometry.pillTopPx)
    }

    @Test
    fun restingDotIsAHalfHeightSquareCenteredOnTheAnchor() {
        val geometry = DynamicIslandPositionManager.compute(input(cutout = centerCutout))
        assertEquals(144, geometry.dotWindowPx) // 48dp at density 3

        val dotY = DynamicIslandPositionManager.windowYForHeight(geometry.anchorCenterYPx, geometry.dotWindowPx)
        assertEquals(90 - 72, dotY)
        // Same anchor centre as the capsule: the dot sits where the capsule's middle is.
        val capsuleY = DynamicIslandPositionManager.windowYForHeight(geometry.anchorCenterYPx, 114)
        assertEquals(capsuleY + 57 - 72, dotY)
    }

    @Test
    fun legacyTopOriginOffsetRaisesWindowToThePhysicalTop() {
        val cutoutGeom = DynamicIslandPositionManager.compute(input(cutout = centerCutout))
        val withOffset = DynamicIslandPositionManager.compute(
            input(cutout = centerCutout).copy(topOriginOffsetPx = 72)
        )
        // Window Y is pulled up by the platform's status-bar offset…
        assertEquals(cutoutGeom.windowYPx - 72, withOffset.windowYPx)
        // …while the visible capsule anchor stays identical.
        assertEquals(cutoutGeom.anchorCenterYPx, withOffset.anchorCenterYPx)
        // Equivalent frame positions across the two offset conventions.
        assertEquals(
            DynamicIslandPositionManager.windowYForHeight(cutoutGeom.anchorCenterYPx, 114),
            DynamicIslandPositionManager.windowYForHeight(withOffset.anchorCenterYPx, 114, 72) + 72
        )
    }

    @Test
    fun compactCapsuleUsesIphoneProportions() {
        assertTrue(DynamicIslandPositionManager.PILL_HEIGHT_DP in 36f..40f)
        assertTrue(DynamicIslandPositionManager.PILL_MIN_WIDTH_DP in 120f..132f)
        val ratio = DynamicIslandPositionManager.PILL_MIN_WIDTH_DP / DynamicIslandPositionManager.PILL_HEIGHT_DP
        assertTrue(ratio in 3.0f..3.5f)
        assertTrue(DynamicIslandPositionManager.DOT_WINDOW_DP < DynamicIslandPositionManager.PILL_MIN_WIDTH_DP)
    }

    @Test
    fun selectionPicksWidestTopCenteredCutoutOnly() {
        val corner = DynamicIslandPositionManager.IslandRect(0, 0, 120, 120)
        val smallCenter = DynamicIslandPositionManager.IslandRect(500, 40, 580, 120)

        val selected = DynamicIslandPositionManager.selectTopCenteredCutout(
            listOf(corner, smallCenter, centerCutout), 1080, 2400
        )

        assertEquals(centerCutout, selected)
        assertNull(
            DynamicIslandPositionManager.selectTopCenteredCutout(listOf(corner), 1080, 2400)
        )
    }
}
