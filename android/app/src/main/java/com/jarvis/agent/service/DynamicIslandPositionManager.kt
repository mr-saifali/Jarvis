package com.jarvis.agent.service

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

internal enum class DynamicIslandMode {
    AUTO,
    BEST_EFFORT,
    FALLBACK
}

internal enum class DynamicIslandStrategy {
    BEST_EFFORT_TOP_OVERLAY,
    PREMIUM_FALLBACK
}

internal data class IslandRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2

    fun intersects(otherLeft: Int, otherTop: Int, otherWidth: Int, otherHeight: Int): Boolean =
        otherLeft < right && otherLeft + otherWidth > left &&
            otherTop < bottom && otherTop + otherHeight > top
}

internal data class DynamicIslandGeometryInput(
    val displayWidth: Int,
    val displayHeight: Int,
    val density: Float,
    val sdkInt: Int,
    val statusBarInsetTop: Int,
    val safeLeft: Int,
    val safeTop: Int,
    val safeRight: Int,
    val safeBottom: Int,
    val cutoutBounds: List<IslandRect> = emptyList(),
    val desiredWidth: Int,
    val desiredHeight: Int,
    val mode: DynamicIslandMode = DynamicIslandMode.AUTO,
    val calibrationOffsetDp: Int = 0,
    val expanded: Boolean = false
)

internal data class DynamicIslandPosition(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val windowX: Int,
    val windowY: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val density: Float,
    val statusBarInsetTop: Int,
    val topSafeArea: Int,
    val safeLeft: Int,
    val safeRight: Int,
    val safeBottom: Int,
    val cutoutBounds: List<IslandRect>,
    val cutoutCenterX: Int?,
    val cutoutCenterY: Int?,
    val targetCenterX: Int,
    val targetCenterY: Int,
    val strategy: DynamicIslandStrategy,
    val reason: String,
    val mode: DynamicIslandMode,
    val calibrationOffsetDp: Int,
    val overlapsStatusBarBounds: Boolean,
    val intersectsCutout: Boolean
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
    val positionRelation: String
        get() = when {
            intersectsCutout -> "INTERSECTS_REPORTED_CUTOUT"
            top >= topSafeArea -> "BELOW_TOP_SAFE_AREA"
            bottom <= topSafeArea -> "WITHIN_STATUS_BAR_BOUNDS_POTENTIAL_OCCLUSION"
            else -> "STRADDLES_TOP_SAFE_AREA_POTENTIAL_OCCLUSION"
        }
}

/**
 * Pure geometry core. windowX is an offset for Gravity.TOP | Gravity.CENTER_HORIZONTAL;
 * left/top are absolute display coordinates for diagnostics.
 */
internal fun computeDynamicIslandPosition(
    input: DynamicIslandGeometryInput
): DynamicIslandPosition {
    require(input.displayWidth > 0 && input.displayHeight > 0)
    require(input.density > 0f)
    val density = input.density
    val gap = (4 * density).roundToInt().coerceAtLeast(1)
    val horizontalMargin = (8 * density).roundToInt().coerceAtLeast(1)
    val calibration = (input.calibrationOffsetDp.coerceIn(-32, 64) * density).roundToInt()
    val topSafeArea = max(0, max(input.statusBarInsetTop, input.safeTop))
    val availableWidth = (input.displayWidth - input.safeLeft - input.safeRight - horizontalMargin * 2)
        .coerceAtLeast(1)
    val width = input.desiredWidth.coerceAtLeast(1).coerceAtMost(availableWidth)
    val availableHeight = (input.displayHeight - input.safeBottom - gap * 2).coerceAtLeast(1)
    val height = input.desiredHeight.coerceAtLeast(1).coerceAtMost(availableHeight)
    val displayCenter = input.safeLeft + (input.displayWidth - input.safeLeft - input.safeRight) / 2
    val cutout = input.cutoutBounds
        .filter { rect ->
            rect.width > 0 && rect.height > 0 && rect.top <= topSafeArea &&
                abs(rect.centerX - displayCenter) <= input.displayWidth / 4
        }
        .minByOrNull { abs(it.centerX - displayCenter) }
    val targetCenterX = cutout?.centerX ?: displayCenter
    val minLeft = input.safeLeft + horizontalMargin
    val maxLeft = (input.displayWidth - input.safeRight - horizontalMargin - width).coerceAtLeast(minLeft)
    val left = (targetCenterX - width / 2).coerceIn(minLeft, maxLeft)
    val maxTop = (input.displayHeight - input.safeBottom - gap - height).coerceAtLeast(0)

    fun fallback(reason: String): DynamicIslandPosition {
        var top = (topSafeArea + gap + calibration.coerceAtLeast(0)).coerceIn(0, maxTop)
        input.cutoutBounds.forEach { rect ->
            if (rect.intersects(left, top, width, height)) {
                top = (rect.bottom + gap).coerceIn(0, maxTop)
            }
        }
        val intersectsCutout = input.cutoutBounds.any { it.intersects(left, top, width, height) }
        return DynamicIslandPosition(
            left = left,
            top = top,
            width = width,
            height = height,
            windowX = left + width / 2 - input.displayWidth / 2,
            windowY = top,
            displayWidth = input.displayWidth,
            displayHeight = input.displayHeight,
            density = density,
            statusBarInsetTop = input.statusBarInsetTop,
            topSafeArea = topSafeArea,
            safeLeft = input.safeLeft,
            safeRight = input.safeRight,
            safeBottom = input.safeBottom,
            cutoutBounds = input.cutoutBounds,
            cutoutCenterX = cutout?.centerX,
            cutoutCenterY = cutout?.centerY,
            targetCenterX = left + width / 2,
            targetCenterY = top + height / 2,
            strategy = DynamicIslandStrategy.PREMIUM_FALLBACK,
            reason = if (intersectsCutout) "CUTOUT_AVOIDANCE_LIMIT_REPORTED" else reason,
            mode = input.mode,
            calibrationOffsetDp = input.calibrationOffsetDp.coerceIn(-32, 64),
            overlapsStatusBarBounds = top < topSafeArea && top + height > 0,
            intersectsCutout = intersectsCutout
        )
    }

    val fallbackReason = when {
        input.expanded -> "EXPANDED_CONTENT_USES_SAFE_FALLBACK"
        input.sdkInt < 28 -> "DISPLAY_CUTOUT_API_UNAVAILABLE"
        input.mode == DynamicIslandMode.FALLBACK -> "FALLBACK_EXPLICITLY_SELECTED"
        cutout == null && input.mode == DynamicIslandMode.AUTO -> "NO_TOP_CENTRE_CUTOUT_BOUNDS"
        else -> "BEST_EFFORT_UNAVAILABLE"
    }
    val bestEffortRequested = !input.expanded && input.sdkInt >= 28 &&
        (input.mode == DynamicIslandMode.BEST_EFFORT ||
            (input.mode == DynamicIslandMode.AUTO && cutout != null))
    if (!bestEffortRequested) return fallback(fallbackReason)

    val anchorTop = cutout?.bottom?.plus(gap) ?: 0
    val bestEffortRegionMax = max(
        topSafeArea + (96 * density).roundToInt(),
        cutout?.bottom?.plus(gap) ?: 0
    )
    var top = (anchorTop + calibration).coerceIn(0, maxTop.coerceAtMost(bestEffortRegionMax))
    input.cutoutBounds.forEach { rect ->
        if (rect.intersects(left, top, width, height)) {
            top = (rect.bottom + gap + calibration.coerceAtLeast(0)).coerceIn(0, maxTop)
        }
    }
    if (input.cutoutBounds.any { it.intersects(left, top, width, height) }) {
        return fallback("CUTOUT_AVOIDANCE_REQUIRED_FALLBACK")
    }
    return DynamicIslandPosition(
        left = left,
        top = top,
        width = width,
        height = height,
        windowX = left + width / 2 - input.displayWidth / 2,
        windowY = top,
        displayWidth = input.displayWidth,
        displayHeight = input.displayHeight,
        density = density,
        statusBarInsetTop = input.statusBarInsetTop,
        topSafeArea = topSafeArea,
        safeLeft = input.safeLeft,
        safeRight = input.safeRight,
        safeBottom = input.safeBottom,
        cutoutBounds = input.cutoutBounds,
        cutoutCenterX = cutout?.centerX,
        cutoutCenterY = cutout?.centerY,
        targetCenterX = left + width / 2,
        targetCenterY = top + height / 2,
        strategy = DynamicIslandStrategy.BEST_EFFORT_TOP_OVERLAY,
        reason = if (cutout != null) "CUTOUT_ANCHORED_BEST_EFFORT" else "FORCED_BEST_EFFORT_WITHOUT_CUTOUT_BOUNDS",
        mode = input.mode,
        calibrationOffsetDp = input.calibrationOffsetDp.coerceIn(-32, 64),
        overlapsStatusBarBounds = top < topSafeArea && top + height > 0,
        intersectsCutout = false
    )
}

/** Android metrics/inset adapter; all decision logic remains in the pure function above. */
internal class DynamicIslandPositionManager(context: Context) {
    private val appContext = context.applicationContext

    fun capture(
        windowInsets: WindowInsetsCompat?,
        desiredWidth: Int,
        desiredHeight: Int,
        mode: DynamicIslandMode,
        calibrationOffsetDp: Int,
        expanded: Boolean
    ): DynamicIslandPosition {
        val metrics = displayMetrics()
        val status = windowInsets?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
        val cutoutInsets = windowInsets?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout())
        val navigation = windowInsets?.getInsets(WindowInsetsCompat.Type.navigationBars())
        val ime = if (expanded) windowInsets?.getInsets(WindowInsetsCompat.Type.ime()) else null
        val safeLeft = maxOf(status?.left ?: 0, cutoutInsets?.left ?: 0, navigation?.left ?: 0)
        val safeTop = maxOf(status?.top ?: 0, cutoutInsets?.top ?: 0, navigation?.top ?: 0)
        val safeRight = maxOf(status?.right ?: 0, cutoutInsets?.right ?: 0, navigation?.right ?: 0)
        val safeBottom = maxOf(
            status?.bottom ?: 0,
            cutoutInsets?.bottom ?: 0,
            navigation?.bottom ?: 0,
            ime?.bottom ?: 0
        )
        val cutoutBounds = windowInsets?.displayCutout?.boundingRects.orEmpty().map { rect ->
            IslandRect(rect.left, rect.top, rect.right, rect.bottom)
        }
        return computeDynamicIslandPosition(
            DynamicIslandGeometryInput(
                displayWidth = metrics.width,
                displayHeight = metrics.height,
                density = metrics.density,
                sdkInt = Build.VERSION.SDK_INT,
                statusBarInsetTop = status?.top ?: 0,
                safeLeft = safeLeft,
                safeTop = safeTop,
                safeRight = safeRight,
                safeBottom = safeBottom,
                cutoutBounds = cutoutBounds,
                desiredWidth = desiredWidth,
                desiredHeight = desiredHeight,
                mode = mode,
                calibrationOffsetDp = calibrationOffsetDp,
                expanded = expanded
            )
        )
    }

    private fun displayMetrics(): DisplayGeometry {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowManager = appContext.getSystemService(WindowManager::class.java)
            val metrics = windowManager.maximumWindowMetrics
            return DisplayGeometry(
                width = metrics.windowBounds.width(),
                height = metrics.windowBounds.height(),
                density = metrics.density
            )
        }
        val metrics = appContext.resources.displayMetrics
        return DisplayGeometry(metrics.widthPixels, metrics.heightPixels, metrics.density)
    }

    private data class DisplayGeometry(val width: Int, val height: Int, val density: Float)
}
