# Wake word ("Hey Marcus") — how it works and how to verify it

The island's resting dot listens passively when **Wake word** is on. This page
describes what the code does, because two things looked like "wake word is
broken" on the phone.

## 1. Why it only beeped

The beep is the platform speech service, not Marcus: Android's recogniser plays
a short sound every time a listening session opens. The service used to restart
the wake session **250 ms** after every result or error, and a session normally
ends after a couple of seconds of silence, so the phone beeped in a loop and
never seemed to react.

Fixed by:

- One wake session stays open for `WAKE_INPUT_SILENCE_MS = 12s`
  (`SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS`), so one session = one beep.
- Every wake restart waits `WAKE_RESTART_MS = 900ms` instead of 250 ms.
- A wake phrase seen in a **partial** result fires immediately, instead of
  waiting for the session to finish and restart.

The system beep cannot be muted by an app without muting the user's audio, so
expect one short beep per ~12 s while the dot is listening. That is the mic
being open; it is not a failure.

## 2. Why the capsule never opened

The phrase test was `(?i)\b(?:hey\s+)?marcus\b`. This phone listens in Hindi, so
the recogniser returns Devanagari — "हे मार्कस" — which that regex can never
match. So the hit never registered and, per the old policy, a phrase-only hit
deliberately opened nothing anyway.

Fixed in `WakePhrase.kt` (single source of truth, used by the service, the
intent router and the persona):

- Accepts `marcus / markus / marcos / markas / markes / markous` and the
  Devanagari forms `मार्कस / मार्कुस / मार्कोस / मार्किस`.
- Accepts filler in front: `hey / hay / hi / hello / ok / o / are / arre`,
  `हे / हाय / हैलो / ओ / अरे`.
- Never fires for `march`, `marks`, `market`, for the name mid-sentence
  ("please call marcus"), or for the name as an object ("मार्कस को call karo").
- A phrase-only hit now **opens the nudge and starts listening**. It still never
  speaks on its own: no TTS until a real command arrives.

## 3. Long sentences are not cut at 10 s anymore

The silence watchdog (`silenceDotRunnable`) now restarts its window on every sign
of activity — start of speech, sound energy, and partial text — and re-arms
instead of folding when the window moved. A slow, long sentence can finish.

## 4. How to verify on the phone

1. Turn **Wake word** on. Open the island, expand it, and look at the `WAKE`
   diagnostic chip: `listening` = mic open, `starting` = session opening,
   `paused` = muted, `no-mic` = permission missing.
2. Say "Hey Marcus". The dot should turn into the pill (nudge) and start
   listening; expand it and the log shows
   `Island: wake heard "…"` followed by `Island: wake phrase heard — opening the nudge`.
   If the log shows a different spelling than you said, add it to
   `WakePhrase.tokens` and the unit test — that is the only place to change.
3. Say "Hey Marcus, gaana chalao" — it should submit the command directly.

## 5. Tests

`android/app/src/test/java/com/jarvis/agent/island/WakePhraseTest.kt` covers
English/Hindi spellings, false positives, phrase-only detection and command
stripping. It runs in CI as part of `testDebugUnitTest`.
