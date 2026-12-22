# Dynamic Island — Diagnostic Report (Project Marcus 2.0)

Audit date: 2026-12-20 · App version audited: 3.0.0 (`versionCode 12`→`13` during v3 redesign)
Scope: `FloatingChatHeadService`, `FloatingNudgeGeometry`, overlay window setup, insets handling.

## 1. What existed before

- **Window type:** `TYPE_APPLICATION_OVERLAY` for both windows (correct for minSdk 24 via
  API 26+; the app targets SDK 34 / compiles SDK 35).
- **Collapsed "nudge":** 44dp touch container, 32dp disc centred inside it,
  `Gravity.TOP | Gravity.START`, manually computed `x = (displayWidth - container)/2`, `y = 0`.
- **Flags (collapsed):** `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_NO_LIMITS`,
  `layoutInDisplayCutoutMode = ALWAYS` (API 30+) / `SHORT_EDGES` (API 28–29) — these were already correct.
- **Expanded panel:** `Gravity.TOP | Gravity.CENTER_HORIZONTAL`, `y = safeTop + 8dp`,
  `FLAG_NOT_TOUCH_MODAL` only (needed for its EditText), `SHORT_EDGES` on all API 28+ (inconsistent with collapsed).
- **Cutout detection:** only via `ViewCompat.setOnApplyWindowInsetsListener` attached
  *after* `addView`, using `windowInsets.displayCutout?.boundingRects?.firstOrNull()`.
- **Position math:** `FloatingNudgeGeometry.collapsedNudgeGeometry(...)`.

## 2. Exact cause of the "pill sits too low" bug

### Primary cause (proven from code): the fallback formula targets *below* the safe area

```kotlin
// FloatingNudgeGeometry.kt
val centerY = cutoutCenterY?.coerceAtLeast(discRadius)
    ?: (safeTop + discRadius + fallbackMargin)   // fallbackMargin = 4dp
```

When no cutout centre is known, the disc's centre is placed at
`safeTop + 16dp + 4dp`, i.e. the visible disc **starts 4dp below the status-bar/cutout
inset** and floats detached under the status bar — exactly the "inside the screen"
appearance reported. `safeTop` itself is the union inset
(`statusBars | displayCutout | navigationBars`), so even the best fallback was
"below the bar", never "centred on the camera".

### Why the cutout branch rarely won (proven from code + Android behaviour)

1. **Late, view-only detection.** `positionBubbleAtCutout()` runs immediately after
   `addView`, before any insets callback — with `cutoutCenterX/Y == null` and
   `safeTop == 0`. It is only corrected when `OnApplyWindowInsetsListener` fires.
2. **Overlay insets may never report the cutout.** For `TYPE_APPLICATION_OVERLAY`
   windows (especially with `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, where the window
   is laid out over the cutout region), several OEM builds deliver
   `displayCutout == null` / zero cutout insets to the overlay view. The code then
   falls into the below-status-bar fallback forever. The synchronous source —
   `DisplayManager.getDisplay(DEFAULT_DISPLAY).cutout` (API 28+) — was never read.
3. **Unfiltered `firstOrNull()` rect.** The first bounding rect is not guaranteed to
   be the top-centre camera (waterfall/edge cutouts, multiple sensors). No check that
   the rect is top-centre before centring on it.

### Contributing causes (proven from code)

4. **No repositioning on configuration change.** `onConfigurationChanged` only
   re-applied the theme. After rotation/fold/resize the pill kept a stale `x/y`
   computed from the previous orientation (TEST C failure), and
   `resources.displayMetrics` of a *Service* context is not a reliable source of the
   current window metrics across rotation.
5. **Manual centring with `Gravity.START`.** Centring was hand-computed from
   `displayWidth()`; any stale width (rotation, multi-window, fold) mis-centres the pill.
6. **Expanded panel double offset.** `y = safeTop + 8dp` adds the status/cutout inset
   on top of a window whose own `layoutInDisplayCutoutMode` already constrains it,
   pushing the panel further down; its cutout mode also differed from the collapsed pill.
7. **No calibration offset exists**, so on devices where the fallback won, the user had
   no way to nudge the pill up within permitted bounds.

## 3. Android platform limits (what no app overlay can do)

- `TYPE_APPLICATION_OVERLAY` windows are **below** critical system windows (status bar,
  system UI). `FLAG_LAYOUT_IN_SCREEN`, `FLAG_LAYOUT_NO_LIMITS` and
  `layoutInDisplayCutoutMode` let an overlay *draw into* the cutout/status-bar region
  on supported devices, but they do **not** promote it above the system bar, and OEM
  builds differ. This project therefore implements three honest strategies:
  - **A — Best-effort top overlay:** centre the capsule on the real top-centre cutout
    rect (read synchronously from `Display.cutout`, refined by window insets), using
    `Gravity.TOP | CENTER_HORIZONTAL`, `x = 0`. On devices that honour `ALWAYS`/
    `SHORT_EDGES` modes this visually merges with the camera area.
  - **B — System Live Updates (Android 16 / API 36+ promoted ongoing notifications):**
    not available to this app yet — it compiles against SDK 35 and targets SDK 34, and
    promoted-notification eligibility also requires an *ongoing, user-initiated*
    activity. The diagnostics screen reports this honestly; nothing fakes it.
  - **C — Premium fallback:** when no top-centre cutout exists (or the OEM ignores the
    cutout modes), the capsule sits immediately below the status-bar inset
    (top = inset + 2dp + calibration), visually connected to the top edge.

## 4. Fix implemented (see `DynamicIslandPositionManager`)

- Synchronous cutout read via `DisplayManager` + `WindowManager.currentWindowMetrics`
  (API 30+) with `getRealMetrics` fallback; rects filtered to top-centre camera cutouts.
- Pure, unit-tested geometry: pill centred on the cutout centre-y in strategy A;
  flush under the status inset in strategy C; user calibration offset clamped to
  `[-24dp, +64dp]`; recomputed on every configuration change.
- One morphing window: `Gravity.TOP | CENTER_HORIZONTAL`, `x = 0`, cutout mode
  `ALWAYS` (API 30+) / `SHORT_EDGES` (API 28–29), `FLAG_LAYOUT_NO_LIMITS` retained
  (safe here: NOT_FOCUSABLE + NOT_TOUCH_MODAL + clamped Y).
- Diagnostics/calibration page in Settings → Island showing live geometry, strategy,
  SDK/OEM data and the offset slider — this is also the on-device verification tool.

## 5. What still needs the physical Android 15 device (cannot be verified in CI)

- Whether the user's OEM honours `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` for overlays
  (TEST A/B): read the values on Settings → Island after rotating the phone (TEST C).
- Wake-word session reliability of `SpeechRecognizer` in a foreground service
  (TEST D): recognizer behaviour in FGS differs by OEM/Android version; the pill must
  be started by the user and shows a visible listening state. There is **no**
  guaranteed always-on hotword detection with `SpeechRecognizer` — see
  `docs/` Island page copy and the service state machine comments.
- Live Update notifications (strategy B) require compile/target SDK 36+ and a future
  update; deliberately not faked now.

---

## Implementation status (v3.1.0, Marcus 2.0)

Implemented and CI-verified (GitHub Actions run 50588707584: Brain tests +
Android unit tests + debug APK build):

- `DynamicIslandPositionManager` — synchronous `Display.cutout` collection
  (API 28+), top-centre camera-rect filtering, pure geometry (strategy A
  centred on cutout centre-Y; strategy C flush below status inset + 2dp),
  calibration offset clamped to [-24, +64]dp, rotation/config-change
  recalculation, `Gravity.TOP | CENTER_HORIZONTAL` with x = 0.
- `FloatingChatHeadService` rewritten as ONE morphing capsule window with the
  unified state machine (IDLE, WAKE_DETECTED, EXPANDING, LISTENING, THINKING,
  SPEAKING, EXECUTING, WAITING, RESULT, ERROR, COLLAPSING), spring morph
  between compact/expanded widths, emergency stop and global mute.
- Spotify-style capsule (v3.7.3): near-solid OLED black `#09090b` with a faint
  top gloss and a hairline white (15%) border, 42dp tall, min width 168dp,
  20dp radius, no coloured neon stroke. Compact row = 28dp rounded-square
  Marcus artwork thumbnail + bold white title ("Marcus") + small ash subtitle
  (state line, "Ready" when idle) + a 4-bar mini equalizer in Marcus green (grey when idle).
  The expanded capsule keeps the same art/title header, then detail, controls
  (Talk is the only green primary; secondary buttons are quiet dark) and the
  approval row. Geometry constants: `PILL_HEIGHT_DP = 42f`,
  `PILL_MIN_WIDTH_DP = 168f`, `COMPACT_PILL_HORIZONTAL_PADDING_DP = 20f`.
- **Expanded "Aura" experience (v3.7.4):**
  - `AuraOrbView` sits behind the capsule (in the same overlay window, so it
    never leaves the system-clipped overlay layer) and draws: a breathing
    radial green glow, a rotating comet aurora tracing the capsule border
    (speed/energy follow IDLE / LISTENING / THINKING / SPEAKING / ERROR), a
    slim top specular arc, a scanner dot, and a one-shot burst ring on open.
    Pure `Canvas` + `RadialGradient` (API 24+); pauses itself when not expanded.
  - Capsule background becomes slightly translucent on expand with a green
    hairline so the orb glows through; corner radius springs **20dp → 26dp**
    with the window morph and the orb tracks the spring via `insetDp`.
  - Open choreography: spring overshoot scale on the capsule (90ms dip →
    300ms `OvershootInterpolator(1.1f)`), artwork thumb pops to 1.12x,
    hairline divider fades in, then detail → Talk → secondary strip → approval
    rows reveal with a 140ms + 70ms-per-row staggered fade/rise. Window morph
    is 320ms `OvershootInterpolator(0.72f)`.
  - Expanded layout: `detailText` lives inside a `ScrollView` capped at 126dp
    (long receipts scroll instead of stretching the pill); **Talk** is a single
    full-width green gradient capsule ("Talk to Marcus") with an outer glow
    edge; secondary actions (Wake off, Mute, Open, Stop) are a horizontally
    scrollable strip of quiet dark chips so they never truncate; approval row
    unchanged (Approve primary / Cancel quiet). Buttons get a 0.95x / 0.82
    alpha press feedback. The window re-measures and softly re-morphs when
    detail/approval content changes height (refit deferred 400ms after open).
- Wake listening ("Hey Marcus") via SpeechRecognizer partial results inside a
  user-started, visible foreground session. This is **not** always-on hotword
  detection — SpeechRecognizer provides no such guarantee, and the pill shows
  the listening state with the system mic indicator.
- Proactive follow-up: exactly one spoken follow-up after 10s of silence,
  only inside a deliberately started unresolved voice session; quiet hours and
  global mute suppress it; never ambient-triggered.
- Contact calling via `ContactResolver` (ContactsContract + family aliases +
  learned aliases), second-turn disambiguation, `ACTION_CALL` only with
  CALL_PHONE granted, dialer fallback otherwise. Call outcomes never claim a
  confirmed connection.
- Notification intelligence via `NotificationContextEngine` (bounded memory,
  OTP/bank redaction, package allowlist) + keyed RemoteInput replies. Replies
  send the user's exact dictated text only to an unambiguous target;
  "sent" means the PendingIntent was accepted — delivery is never claimed.
- Chief-of-staff "my lord" persona persisted in Android
  (`MarcusPersonaEngine.PERSONALITY_INSTRUCTION`) and injected into the Brain
  system prompt. Brain tests 218/218 pass.
- Settings → Island: live diagnostics (resolution, density, insets, cutout
  bounds, current strategy), calibration slider, wake/proactive/mute controls,
  permission dashboard. `READ_CONTACTS` added to the manifest.
- New Kotlin unit tests cover geometry (cutout centring, fallback, corner
  cutout rejection, calibration clamping, rotation without drift), intent
  routing, redaction, reply targeting, proactive policy and persona lines.

Strategy B (Android 16 Live Updates) is deliberately **not** implemented:
this build compiles/targets SDK 35/34, and Live Updates requires SDK 36.
Nothing fakes it.

### Physical-device verification — still pending

No physical device was available during development; positioning results must
be confirmed on-device via Settings → Island diagnostics (it reports the live
strategy, cutout bounds and pill coordinates). Honest expectation per device:
the overlay window is always **below system critical windows**; on devices
whose OEM honours ALWAYS/SHORT_EDGES cutout modes the capsule draws into the
camera region (strategy A), otherwise it sits flush below the status-bar
inset (strategy C). Calibration offsets within [-24, +64]dp exist precisely
for per-device fine-tuning.

## v3.7.6 redesign — "point → capsule → agent panel"

The island was reworked from a permanently wide pill into a three-shape morphing
overlay (still one `TYPE_APPLICATION_OVERLAY` window):

1. **Resting DOT (default)** — a single 48dp glowing point (≈6–7dp core + soft
   breathing aura, green; red when the last command could not be confirmed),
   centred on the same top anchor as the old capsule. No text, no pill.
2. **CAPSULE** — iPhone/Spotify-nudge proportion: **126×38dp** (was 168×42dp),
   art thumb (24dp) on the left, a short word (Listen / Speak / Think / Muted /
   Marcus), and ONE right-hand control: a **mic** that toggles the global
   microphone mute, which becomes a **stop square** while Marcus is speaking
   (tap = silence). Tap the point / say “Hey Marcus” to form the capsule and
   listen; **5s with nothing said** (or a recognizer no-speech error) folds it
   back to the point.
3. **EXPANDED agent panel** — opened by **swiping down** on the island (or when
   an approval/queued command needs an answer). The old “Talk to Marcus”
   button, hint copy and chip strip are gone: the panel shows only the live
   transcript / answer / receipts (scrollable, capped at 190dp) and the
   Approve/Cancel row when needed, with the aura orb behind the glass. The
   panel pins its top to the capsule's top edge and grows downward. Tapping the
   panel folds it back to the point; 5s of inactivity after the turn ends also
   folds it.

Positioning fixes that address “pill abhi bhi neeche hai”:

- `setFitInsetsTypes(0)` + `setFitInsetsIgnoringVisibility(true)` on API 30+
  plus `FLAG_LAYOUT_IN_SCREEN` — without clearing fit insets, Android 15 starts
  overlay frames **below the status bar**, which is why the old overlay looked
  low no matter what `y` was requested.
- `topOriginOffsetPx` in `DynamicIslandPositionManager` (status-bar inset on
  API < 30) and a runtime `calibrateTopOrigin()` check that measures
  `getLocationOnScreen` vs the requested `y` and folds any residual OEM clamp
  into the offset (bounded by the status-bar height).
- `DynamicIslandPositionManager.DOT_WINDOW_DP = 48f`, `PILL_HEIGHT_DP = 38f`,
  `PILL_MIN_WIDTH_DP = 126f`, `COMPACT_PILL_HORIZONTAL_PADDING_DP = 8f`,
  `WINDOW_VERTICAL_PADDING_DP = 6f`.

Voice honesty is unchanged: `SpeechRecognizer` still has no always-on hotword
detection; wake listening is a visible user-started foreground-service session.
`MarcusVoiceEngine` now exposes a speaking listener (UtteranceProgressListener)
so the capsule/panel can swap mic ⇄ stop and know exactly when speech ends.


## v3.7.7 fixes — mute, silence and wake timing

- **Mute control is reliable.** The capsule's right-hand mic/stop control is now
  a 32dp touch target (was 26dp) and `handleIslandTouch` no longer swallows the
  `ACTION_DOWN` when the press lands on it, so Android delivers the tap to the
  control instead of also treating it as an island tap (old behaviour muted and
  immediately restarted listening on the same tap).
- **Muted state is visible and reachable.** Tapping mute keeps the user's wake
  preference (it pauses listening, it no longer silently turns "Hey Marcus" off),
  renders the capsule label `Muted` with the red-slash mic, and holds that
  capsule for 6s instead of folding to the dot after 1.8s. The settings page's
  Global mute switch now shows the same muted capsule and restores wake
  listening when unmuted.
- **Stop square actually silences.** `stopSpeaking()` and
  `emergencyStopVoiceSession()` clear a stale `SPEAKING` `uiState` and cancel
  the 25s speaking fallback, and the control icon's stop square is driven by
  `MarcusVoiceEngine.isSpeaking()` only — a stopped line can no longer leave the
  stop square (or re-formed STOP chrome) on screen.
- **No sound before the island forms.** The wake acknowledgement ("…") waits
  360ms so it plays only after the 320ms dot→capsule morph has landed, and a
  duplicate wake detection within 1.5s is ignored. The two foreground-service
  notification channels (`jarvis_floating_pill_channel`,
  `jarvis_daemon_channel`) are now explicitly silent (`setSound(null, null)`,
  `enableVibration(false)`, `.setSilent(true)`), and only user-visible high
  importance channels (Marcus Alerts, Reminders) make a sound.


## v3.11.1 — resting dot is silent, touch expands immediately

Two field reports: the resting dot sometimes made a **pop sound by itself**
while sitting on screen, and touching the island did not expand it.

### Why it sounded off on its own (root cause)

Wake listening runs as a visible foreground-service `SpeechRecognizer`
session whenever "Wake listening" is on. The v3.7.6–v3.11.0 flow treated a
phrase-only hit as a conversation start:

- `onPartialResults` matched `IntentRouter.containsWakePhrase` and called
  `handleWakeTranscript(after.ifBlank { "Hey Marcus" })`, so any partial
  transcript containing "marcus" (including ambient noise) fired the wake path.
- `handleWakeTranscript` formed the capsule and, `360 ms` later,
  `wakePromptRunnable` called `MarcusVoiceEngine.speak(… "I am here, my lord.")`.
- `onResults` blank / `onError` / `goDot()` re-armed the recognizer every
  250 ms with `wakeRestartRunnable`, so the loop could repeat.

No ringtone, `SoundPool`, `ToneGenerator` or notification sound exists in the
island code — the pop was TTS from that wake acknowledgement.

### What changed

- **Phrase-only wake is silent.** `handleWakeTranscript` with no command after
  the phrase logs and returns: no capsule, no `WAKE_DETECTED`, no TTS. On the
  dot, wake listening resumes after a short pause (`WAKE_RESUME_AFTER_SPEECH_MS`).
- **Partial results never trigger wake.** Only a final `onResults` transcript
  with a real command after the phrase ("Hey Marcus, call mom") acts.
- **Wake listening never hears Marcus.** It pauses while TTS is speaking
  (`onSpeakingChanged(true)` cancels a `WAKE` listen) and `wakeRestartRunnable`
  refuses to start while `MarcusVoiceEngine.isSpeaking()` or inside the
  post-speech cooldown.
- **Proactive follow-up only for user turns.** `scheduleSilenceFollowUp()` is no
  longer armed by `startWakeRecognizer()`, and `fireSilenceFollowUp()` requires
  `userInitiatedSession` (tap / expand), so passive wake listening can never
  speak "I am still here, my lord.".
- **Touch expands immediately.** `onIslandTapped()` now calls `expandIsland()`
  for both DOT and CAPSULE (single tap, tap slop `14×12 dp`, any press length);
  the mic/stop control stays its own click target, swipe-down still expands and
  swipe-up on the panel still folds to the dot. EXPANDED tap keeps its
  start-turn / stop-speaking behaviour.

Voice honesty is unchanged: `SpeechRecognizer` has no always-on hotword
detection, so wake listening remains a visible foreground-service session; it
just no longer speaks or opens anything unless it hears a command.
