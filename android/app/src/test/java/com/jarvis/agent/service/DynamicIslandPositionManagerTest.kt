package com.jarvis.agent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicIslandPositionManagerTest {
    private fun input(
        displayWidth: Int = 1080,
        displayHeight: Int = 2400,
        safeLeft: Int = 0,
        safeTop: Int = 90,
        safeRight: Int = 0,
        safeBottom: Int = 0,
        cutouts: List<IslandRect> = emptyList(),
        width: Int = 120,
        height: Int = 36,
        mode: DynamicIslandMode = DynamicIslandMode.AUTO,
        offset: Int = 0,
        expanded: Boolean = false
    ) = DynamicIslandGeometryInput(
        displayWidth = displayWidth,
        displayHeight = displayHeight,
        density = 3f,
        sdkInt = 35,
        statusBarInsetTop = safeTop,
        safeLeft = safeLeft,
        safeTop = safeTop,
        safeRight = safeRight,
        safeBottom = safeBottom,
        cutoutBounds = cutouts,
        desiredWidth = width,
        desiredHeight = height,
        mode = mode,
        calibrationOffsetDp = offset,
        expanded = expanded
    )

    @Test
    fun fallbackIsTopCentredImmediatelyBelowActualSafeArea() {
        val position = computeDynamicIslandPosition(input())

        assertEquals(DynamicIslandStrategy.PREMIUM_FALLBACK, position.strategy)
        assertEquals(480, position.left)
        assertEquals(102, position.top)
        assertEquals(0, position.windowX)
        assertEquals(102, position.windowY)
        assertEquals(540, position.targetCenterX)
        assertFalse(position.overlapsStatusBarBounds)
        assertEquals("BELOW_TOP_SAFE_AREA", position.positionRelation)
        assertNull(position.cutoutCenterX)
    }

    @Test
    fun actualCutoutAnchorsBestEffortAndReportsPotentialStatusBarOcclusion() {
        val cutout = IslandRect(left = 490, top = 0, right = 590, bottom = 60)
        val position = computeDynamicIslandPosition(input(cutouts = listOf(cutout)))

        assertEquals(DynamicIslandStrategy.BEST_EFFORT_TOP_OVERLAY, position.strategy)
        assertEquals(540, position.cutoutCenterX)
        assertEquals(30, position.cutoutCenterY)
        assertEquals(72, position.top)
        assertEquals(480, position.left)
        assertEquals(0, position.windowX)
        assertTrue(position.overlapsStatusBarBounds)
        assertFalse(position.intersectsCutout)
        assertEquals("STRADDLES_TOP_SAFE_AREA_POTENTIAL_OCCLUSION", position.positionRelation)
    }

    @Test
    fun calibrationUsesDensityAndNeverMovesInteractiveContentIntoCutout() {
        val cutout = IslandRect(left = 490, top = 0, right = 590, bottom = 60)
        val down = computeDynamicIslandPosition(input(cutouts = listOf(cutout), offset = 10))
        val up = computeDynamicIslandPosition(input(cutouts = listOf(cutout), offset = -10))

        assertEquals(102, down.top)
        assertEquals(72, up.top)
        assertFalse(down.intersectsCutout)
        assertFalse(up.intersectsCutout)
    }

    @Test
    fun rotationRecomputesCentreAndInsetsInsteadOfRestoringAbsolutePixels() {
        val portrait = computeDynamicIslandPosition(input(width = 360))
        val landscape = computeDynamicIslandPosition(
            input(
                displayWidth = 2400,
                displayHeight = 1080,
                safeLeft = 90,
                safeTop = 120,
                safeRight = 90,
                width = 360
            )
        )

        assertEquals(360, portrait.left)
        assertEquals(102, portrait.top)
        assertEquals(1020, landscape.left)
        assertEquals(132, landscape.top)
        assertEquals(0, landscape.windowX)
        assertEquals(1200, landscape.targetCenterX)
    }

    @Test
    fun expandedContentAlwaysUsesSafeFallback() {
        val cutout = IslandRect(left = 490, top = 0, right = 590, bottom = 60)
        val position = computeDynamicIslandPosition(
            input(cutouts = listOf(cutout), mode = DynamicIslandMode.BEST_EFFORT, expanded = true)
        )

        assertEquals(DynamicIslandStrategy.PREMIUM_FALLBACK, position.strategy)
        assertEquals("EXPANDED_CONTENT_USES_SAFE_FALLBACK", position.reason)
        assertTrue(position.top >= position.topSafeArea)
    }

    @Test
    fun forcedBestEffortWithoutCutoutIsExplicitAboutPotentialOcclusion() {
        val position = computeDynamicIslandPosition(input(mode = DynamicIslandMode.BEST_EFFORT))

        assertEquals(DynamicIslandStrategy.BEST_EFFORT_TOP_OVERLAY, position.strategy)
        assertEquals(0, position.top)
        assertEquals("FORCED_BEST_EFFORT_WITHOUT_CUTOUT_BOUNDS", position.reason)
        assertTrue(position.overlapsStatusBarBounds)
    }

    @Test
    fun constrainedDisplayReportsLimitInsteadOfClaimingSafePlacement() {
        val cutout = IslandRect(left = 40, top = 0, right = 80, bottom = 100)
        val position = computeDynamicIslandPosition(
            input(
                displayWidth = 120,
                displayHeight = 200,
                safeTop = 20,
                cutouts = listOf(cutout),
                width = 500,
                height = 180
            )
        )

        assertTrue(position.width >= 1)
        assertTrue(position.height >= 1)
        assertTrue(position.intersectsCutout)
        assertEquals("CUTOUT_AVOIDANCE_LIMIT_REPORTED", position.reason)
    }
}
