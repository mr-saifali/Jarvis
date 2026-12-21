package com.jarvis.agent.service.island

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import com.jarvis.agent.data.MarcusConfig
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * True top-anchored Dynamic Island positioning (Project Marcus 2.0, Part 1).
 *
 * Why this class exists — see docs/DYNAMIC_ISLAND_DIAGNOSTIC.md. In short, the old
 * pill centred itself on cutout data that arrived late (or never) through overlay
 * window insets, and its fallback formula deliberately placed the disc *below*
 * the status-bar safe inset. This manager instead:
 *
 * 1. Reads the display cutout synchronously from [Display] (API 28+) at window
 *    creation — no waiting for an insets callback that some OEMs never deliver
 *    to overlays.
 * 2. Filters cutout rects to genuine **top-centre camera** cutouts.
 * 3. Centres the capsule on the camera rect centre (strategy A), or centres it on
 *    the status-bar row (strategy C fallback) — never at a
 *    hardcoded pixel Y.
 * 4. Is recomputed on every configuration change (rotation/fold/resize).
 *
 * Platform honesty: `TYPE_APPLICATION_OVERLAY` windows sit below critical system
 * windows. `layoutInDisplayCutoutMode` + `FLAG_LAYOUT_NO_LIMITS` let the window
 * *draw into* the cutout region where the OEM honours it; nothing here promotes
 * the overlay above the status bar, and Android 16 Live Updates (strategy B)
 * require compile/target SDK 36+, so they are reported — not faked.
 */
object DynamicIslandPositionManager {

    enum class IslandStrategy {
        /** Best-effort top overlay centred on a real top-centre camera cutout. */
        TOP_CUTOUT_OVERLAY,

        /** No usable cutout: capsule centred on the status-bar row. */
        TOP_OVERLAY_BELOW_STATUS_BAR,

        /** Device/Android could use system Live Updates in a future SDK target. */
        LIVE_UPDATE_ELIGIBLE
    }

    /** Density-independent rect used by the pure geometry core (unit-testable). */
    data class IslandRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
    }

    data class IslandGeometryInput(
        val displayWidthPx: Int,
        val displayHeightPx: Int,
        val density: Float,
        val statusTopInsetPx: Int,
        val cutoutRect: IslandRect?,
        val calibrationOffsetPx: Int,
        val compactPillHeightPx: Int,
        val compactPillMinWidthPx: Int,
        val compactPillHorizontalPaddingPx: Int,
        val windowVerticalPaddingPx: Int,
        /**
         * Vertical distance between the physical screen top and the window frame
         * origin. 0 on API 30+ where the overlay clears its fit insets; on older
         * releases the platform starts overlay frames below the status bar, so the
         * service subtracts the status-bar inset (refined at runtime from the real
         * on-screen location).
         */
        val topOriginOffsetPx: Int = 0
    )

    data class IslandGeometry(
        val strategy: IslandStrategy,
        /** LayoutParams.y for a Gravity.TOP | CENTER_HORIZONTAL window. */
        val windowYPx: Int,
        /** Full window height (pill + breathing room for stroke/shadow). */
        val windowHeightPx: Int,
        /** Visible capsule top edge relative to the physical screen top. */
        val pillTopPx: Int,
        /** Vertical centre the capsule must stay anchored to while morphing. */
        val anchorCenterYPx: Int,
        val pillCenterXPx: Int,
        val compactWidthPx: Int,
        val expandedWidthPx: Int,
        /** Square window for the resting dot (default island state). */
        val dotWindowPx: Int,
        val isCutoutCentered: Boolean
    )

    /** Everything the diagnostics page shows, collected from the real device. */
    data class CollectedGeometry(
        val geometry: IslandGeometry,
        val displayWidthPx: Int,
        val displayHeightPx: Int,
        val density: Float,
        val statusTopInsetPx: Int,
        val cutoutRect: IslandRect?,
        val sdkInt: Int,
        val deviceModel: String,
        /** Initial guess for the window-frame origin offset (refined at runtime). */
        val windowTopOriginOffsetPx: Int = 0
    )

    fun isTopCenteredCutout(rect: IslandRect, displayWidthPx: Int, displayHeightPx: Int): Boolean {
        if (displayWidthPx <= 0 || displayHeightPx <= 0) return false
        if (rect.width <= 0 || rect.height <= 0) return false
        val tolerancePx = (displayWidthPx * 0.18f).roundToInt().coerceAtLeast(1)
        val horizontallyCentered = abs(rect.centerX - displayWidthPx / 2) <= tolerancePx
        val nearTop = rect.top <= displayHeightPx / 8 && rect.centerY <= displayHeightPx / 4
        return horizontallyCentered && nearTop
    }

    /** Widest genuine top-centre camera cutout, or null when there is none. */
    fun selectTopCenteredCutout(
        rects: List<IslandRect>,
        displayWidthPx: Int,
        displayHeightPx: Int
    ): IslandRect? = rects
        .filter { isTopCenteredCutout(it, displayWidthPx, displayHeightPx) }
        .maxByOrNull { it.width }

    fun compute(input: IslandGeometryInput): IslandGeometry {
        val density = input.density.coerceAtLeast(0.1f)
        val pillHeightPx = input.compactPillHeightPx.coerceAtLeast(1)
        val widthPx = input.displayWidthPx.coerceAtLeast(pillHeightPx)
        val heightPx = input.displayHeightPx.coerceAtLeast(pillHeightPx)

        val rect = input.cutoutRect
        val centered = rect != null && isTopCenteredCutout(rect, widthPx, heightPx)
        val strategy = if (centered) {
            IslandStrategy.TOP_CUTOUT_OVERLAY
        } else {
            IslandStrategy.TOP_OVERLAY_BELOW_STATUS_BAR
        }

        val desiredPillTop = if (centered && rect != null) {
            rect.centerY - pillHeightPx / 2
        } else {
            // No usable cutout: centre the capsule on the status-bar row itself
            // (in line with the clock), so collapsed and expanded share one anchor.
            input.statusTopInsetPx.coerceAtLeast(0) / 2 - pillHeightPx / 2
        } + input.calibrationOffsetPx

        // Never hide more than half the capsule above the screen, never push it
        // into the lower half of the display (calibration stays in permitted bounds).
        val pillTopPx = desiredPillTop.coerceIn(-pillHeightPx / 2, heightPx / 2)
        val anchorCenterYPx = pillTopPx + pillHeightPx / 2

        val zoneBottomPx = if (centered && rect != null) {
            maxOf(rect.bottom, pillTopPx + pillHeightPx)
        } else {
            pillTopPx + pillHeightPx
        }
        val zoneTopPx = minOf(pillTopPx, if (centered && rect != null) rect.top else pillTopPx)
        val windowHeightPx = (zoneBottomPx - zoneTopPx + input.windowVerticalPaddingPx).coerceAtLeast(pillHeightPx)
        val windowYPx = (zoneTopPx - input.windowVerticalPaddingPx / 2 - input.topOriginOffsetPx)
            .coerceAtLeast(-windowHeightPx / 2)

        val compactWidthPx = if (centered && rect != null) {
            (rect.width + input.compactPillHorizontalPaddingPx * 2)
                .coerceIn(input.compactPillMinWidthPx, (widthPx * 0.62f).roundToInt().coerceAtLeast(input.compactPillMinWidthPx))
        } else {
            input.compactPillMinWidthPx
        }

        val screenMarginPx = (24f * density).roundToInt()
        val expandedCapPx = (344f * density).roundToInt()
        val expandedWidthPx = (widthPx - screenMarginPx * 2)
            .coerceAtMost(expandedCapPx)
            .coerceAtLeast(minOf(compactWidthPx, widthPx - screenMarginPx))
            .coerceAtLeast(1)

        return IslandGeometry(
            strategy = strategy,
            windowYPx = windowYPx,
            windowHeightPx = windowHeightPx,
            pillTopPx = pillTopPx,
            anchorCenterYPx = anchorCenterYPx,
            pillCenterXPx = widthPx / 2,
            compactWidthPx = compactWidthPx,
            expandedWidthPx = expandedWidthPx,
            dotWindowPx = (DOT_WINDOW_DP * density).roundToInt().coerceAtLeast(1),
            isCutoutCentered = centered
        )
    }

    /**
     * Y for a morphed window of [windowHeightPx] around the same anchor.
     * [topOriginOffsetPx] is the distance between the physical screen top and the
     * window frame origin (0 when the overlay draws from the very top).
     */
    fun windowYForHeight(anchorCenterYPx: Int, windowHeightPx: Int, topOriginOffsetPx: Int = 0): Int =
        (anchorCenterYPx - windowHeightPx / 2 - topOriginOffsetPx).coerceAtLeast(-windowHeightPx / 2)

    fun dpToPx(context: Context, valueDp: Float): Int =
        (valueDp * context.resources.displayMetrics.density).roundToInt()

    fun statusBarHeightPx(context: Context): Int {
        val res = context.resources
        val identifier = res.getIdentifier("status_bar_height", "dimen", "android")
        if (identifier > 0) {
            return runCatching { res.getDimensionPixelSize(identifier) }.getOrDefault(0)
        }
        return (24f * res.displayMetrics.density).roundToInt()
    }

    /**
     * Synchronous device collection: real metrics + Display cutout (API 28+).
     * Safe to call from a Service or an Activity.
     */
    fun collect(context: Context, calibrationOffsetDp: Int): CollectedGeometry {
        val appContext = context.applicationContext
        val density = appContext.resources.displayMetrics.density
        val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val (widthPx, heightPx) = displaySizePx(windowManager)
        val rects = cutoutRects(appContext)
        val selected = selectTopCenteredCutout(rects, widthPx, heightPx)
        val statusTopInsetPx = statusBarHeightPx(appContext)

        val input = IslandGeometryInput(
            displayWidthPx = widthPx,
            displayHeightPx = heightPx,
            density = density,
            statusTopInsetPx = statusTopInsetPx,
            cutoutRect = selected,
            calibrationOffsetPx = (calibrationOffsetDp * density).roundToInt(),
            compactPillHeightPx = dpToPx(appContext, PILL_HEIGHT_DP),
            compactPillMinWidthPx = dpToPx(appContext, PILL_MIN_WIDTH_DP),
            compactPillHorizontalPaddingPx = dpToPx(appContext, COMPACT_PILL_HORIZONTAL_PADDING_DP),
            windowVerticalPaddingPx = dpToPx(appContext, WINDOW_VERTICAL_PADDING_DP),
            // API 30+ clears fit insets on the overlay so the window frame starts at
            // y = 0 (physical screen top). Older releases start it below the status bar.
            topOriginOffsetPx = if (Build.VERSION.SDK_INT >= 30) 0 else statusTopInsetPx
        )
        return CollectedGeometry(
            geometry = compute(input),
            displayWidthPx = widthPx,
            displayHeightPx = heightPx,
            density = density,
            statusTopInsetPx = statusTopInsetPx,
            cutoutRect = selected,
            sdkInt = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            windowTopOriginOffsetPx = if (Build.VERSION.SDK_INT >= 30) 0 else statusTopInsetPx
        )
    }

    /** Current live metrics (rotation/fold aware), never cached service resources. */
    fun displaySizePx(windowManager: WindowManager): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = windowManager.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun cutoutRects(context: Context): List<IslandRect> {
        if (Build.VERSION.SDK_INT < 28) return emptyList()
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return emptyList()
        val display: Display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return emptyList()
        val cutout = display.cutout ?: return emptyList()
        return cutout.boundingRects.map { rect ->
            IslandRect(rect.left, rect.top, rect.right, rect.bottom)
        }
    }

    /** Convenience for callers that only need the live geometry. */
    fun collectGeometry(context: Context, config: MarcusConfig): CollectedGeometry =
        collect(context, config.dynamicIslandOffsetDp)

    /** Resting state: one small glowing point (window includes its 4dp aura margin). */
    const val DOT_WINDOW_DP = 48f

    /**
     * Active compact capsule — iPhone Dynamic Island proportion (≈126×38dp) rather
     * than the old wide 168×42dp bar: art on the left, control icon on the right.
     */
    const val PILL_HEIGHT_DP = 38f
    const val PILL_MIN_WIDTH_DP = 126f
    const val COMPACT_PILL_HORIZONTAL_PADDING_DP = 8f
    const val WINDOW_VERTICAL_PADDING_DP = 6f

    /** Permitted calibration range, enforced here and in settings. */
    const val MIN_CALIBRATION_DP = -24
    const val MAX_CALIBRATION_DP = 64
}
