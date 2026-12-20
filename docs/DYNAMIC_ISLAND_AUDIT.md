# Dynamic Island positioning audit

Audit date: 2026-12-18

Branch base: `6ab9780c9270ffa782a6334c728036bb8d16ed2f`

Inspected revisions: `6ab9780`, `f8f7ffe`, `562f715`, and the unmerged positioning work beginning at `adb7318`.

## 1. Exact cause of the original low / incorrect position

The branch-base implementation did not calculate a top-safe or cutout-aware position:

- `FloatingChatHeadService.createBubble()` used `Gravity.TOP or Gravity.START`, manually centred X from `resources.displayMetrics.widthPixels`, and hardcoded **`y = dp(80)`**.
- Its separate 300dp × 380dp voice window used `Gravity.TOP or Gravity.CENTER_HORIZONTAL` and hardcoded **`y = dp(60)`**.
- Dragging applied `MotionEvent.rawX/rawY` deltas directly to `LayoutParams.x/y` without display, status-bar, navigation-bar, or cutout bounds.
- No `WindowInsets`, `DisplayCutout`, density-independent safe-area model, rotation recalculation, or diagnostic output existed.

The later `f8f7ffe` revision added cutout code but retained the underlying problems:

- It still used two windows and `TOP|START` manual offsets.
- It called `positionBubbleAtCutout()` immediately after `addView`, before the first inset callback, so initial cutout/inset values could be null/zero.
- When no cutout rectangle was exposed, it treated `displayCutoutInsets.top / 2` as a punch-hole centre. A status-bar-sized inset is not proof of a centred camera.
- `collapsedNudgeGeometry()` did not constrain the result to a safe top-area rectangle.
- `constrainBubble()` deliberately permitted negative X/Y, allowing the view to move beneath system windows or off screen.
- Once dragged, rotation/inset changes constrained the old absolute position instead of recomputing a top-centre anchor.
- The expanded window was independently placed at `safeTop + 8dp`, so it was a separate popup below the safe area, not a morphing island.

The current `562f715` single-window rewrite removed the negative-drag behaviour, but it is intentionally a fallback: the idle orb defaults to the **right edge** at `safeTop + 72dp`, and `safeNudgePosition()` clamps Y to at least `safeTop + 12dp`. It therefore does not satisfy the requested top-centre Dynamic Island behaviour.

## 2. Window and platform findings

- Window type: `TYPE_APPLICATION_OVERLAY` on Android 8+, with `TYPE_PHONE` fallback for the app's minSdk 24.
- Flags at inspected revision `562f715`: `FLAG_NOT_FOCUSABLE` while collapsed, `FLAG_NOT_TOUCH_MODAL`, and `FLAG_LAYOUT_NO_LIMITS`.
- Gravity at `562f715`: `TOP|START` with absolute manual X/Y.
- Cutout mode at `562f715`: `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` on API 28+.
- New integration at `adb7318`: `TOP|CENTER_HORIZONTAL`, no `FLAG_LAYOUT_NO_LIMITS`, `DEFAULT` cutout mode for fallback, and best-effort-only in-screen/cutout layout modes. This revision's first CI run failed compilation; fixes are not yet CI-verified.
- App configuration: minSdk 24, targetSdk 34, compileSdk 35. `MainActivity` calls `enableEdgeToEdge`; that activity configuration does not change the overlay window's system-window layer.
- Android documentation states that `TYPE_APPLICATION_OVERLAY` is above activity windows but **below critical system windows such as the status bar and IME**. The system may also move or resize overlay windows.
- `FLAG_LAYOUT_IN_SCREEN`, cutout modes, and `FLAG_LAYOUT_NO_LIMITS` can change layout bounds; none promotes the app above the status bar. `FLAG_LAYOUT_NO_LIMITS` also permits unsafe off-screen placement and will not be used by the new manager.
- Android's cutout guidance says not to place interactive elements in the cutout and specifically advises against `SHORT_EDGES` for floating windows. Any best-effort overlap mode must therefore be diagnostic/calibrated, not represented as guaranteed system integration.

Sources:
- https://developer.android.com/reference/kotlin/android/view/WindowManager.LayoutParams
- https://developer.android.com/develop/ui/views/layout/display-cutout
- https://developer.android.com/about/versions/oreo/android-8.0-changes.html
- https://developer.android.com/about/versions/15/behavior-changes-15

## 3. Rendering strategies

### Strategy A — best-effort top overlay

Implement a dedicated `DynamicIslandPositionManager` using current window metrics, density, status-bar/display-cutout insets, actual cutout rectangles, rotation/configuration callbacks, and a top-centre gravity offset. Actual cutout bounds are required for cutout anchoring; a status-bar inset alone is not treated as a camera location. Interactive content must not intentionally intersect a reported cutout rectangle.

This remains best-effort. Requested coordinates, measured view coordinates, cutout intersection, and potential status-bar intersection will be shown in diagnostics. Physical occlusion can only be confirmed on the device/OEM.

### Strategy B — Android Live Updates

**Not available on the requested Android 15/API 35 device.** Official Live Updates guidance places promoted ongoing notifications on Android 16/API 36+, with `POST_PROMOTED_NOTIFICATIONS`, an ongoing eligible notification, `EXTRA_REQUEST_PROMOTED_ONGOING` / `setRequestPromotedOngoing`, and user/system promotion eligibility. It is intended for finite, user-initiated, time-sensitive activities such as active calls/navigation—not a permanent arbitrary assistant launcher.

The current compileSdk is 35. No API 36 promotion call will be faked or represented as working on Android 15. Active voice/task/call state can be evaluated by a policy hook, but actual promoted posting requires an API 36 compile/target and a compatible device/OEM.

Source: https://developer.android.com/develop/ui/compose/notifications/live-update

### Strategy C — premium fallback

When actual top anchoring is unavailable or blocked, place a compact top-centred capsule immediately below the maximum status-bar/display-cutout safe inset, with a small calibrated gap. Recompute from current metrics after rotation rather than restoring absolute pixels. Never hide the status bar or force fullscreen to simulate an island.

## 4. Verification status

- Previous integrated revision `562f715`: GitHub run `50587064724` completed successfully for Brain tests, Android unit tests, and debug assembly. This is CI evidence, not physical positioning evidence.
- No Android 15 physical-device test has been performed from this sandbox.
- The implementation must expose resolution, density, status-bar inset, top safe area, cutout bounds, requested/measured overlay coordinates, target coordinates, selected strategy, OEM/model, and failures in an on-device diagnostic screen.
- Final overlap claims require the user's physical Android 15 device and OEM-specific validation.
