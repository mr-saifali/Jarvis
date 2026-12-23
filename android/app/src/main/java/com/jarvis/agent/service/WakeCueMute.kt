package com.jarvis.agent.service

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.jarvis.agent.data.MarcusLogStore

/**
 * The platform speech recogniser plays an audible cue ("beep") whenever a
 * listening session opens or closes. That cue is played by the speech service
 * itself — no public API can disable it — so the only way to keep 24/7 wake
 * listening silent is to mute the streams the cue rides on for the short
 * window in which it fires.
 *
 * Safety rules:
 * - Only streams whose volume is above 0 are muted, so streams the user
 *   already silenced are never touched or unmuted by us.
 * - Every mute arms a hard unmute backstop, and a persisted flag lets the
 *   next service start restore streams if the process died mid-mute.
 * - Only output is muted (microphone input is unaffected), and each window
 *   is well under a second per session.
 */
internal object WakeCueMute {

    // The cue has been reported on media (modern Google), system and
    // notification streams across OEM builds; mute all three for the window.
    private val CUE_STREAMS = intArrayOf(
        AudioManager.STREAM_MUSIC,
        AudioManager.STREAM_SYSTEM,
        AudioManager.STREAM_NOTIFICATION
    )
    private const val PREFS = "marcus_wake_cue"
    private const val KEY_MUTED = "cue_mute_active"
    private const val UNMUTE_DELAY_MS = 350L
    private const val BACKSTOP_MS = 6_000L

    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val weMuted = LinkedHashSet<Int>()
    private var appContext: Context? = null

    private val unmuteRunnable = Runnable { unmuteNow() }

    /** Restore streams if a previous run died while a cue mute was active. */
    fun recover(context: Context) {
        appContext = context.applicationContext
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_MUTED, false)) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        for (stream in CUE_STREAMS) {
            runCatching { am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
        }
        prefs.edit().putBoolean(KEY_MUTED, false).apply()
        MarcusLogStore.append("Island: restored audio streams after an interrupted cue mute")
    }

    /** Mute the cue streams now — call right before startListening and on end of speech. */
    fun mute(context: Context) {
        appContext = context.applicationContext
        handler.removeCallbacks(unmuteRunnable)
        synchronized(lock) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            var mutedAny = false
            for (stream in CUE_STREAMS) {
                runCatching {
                    if (am.getStreamVolume(stream) > 0) {
                        am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                        weMuted.add(stream)
                        mutedAny = true
                    }
                }
            }
            if (mutedAny) {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_MUTED, true).apply()
            }
            // Hard backstop: no code path may leave the phone without sound.
            handler.postDelayed(unmuteRunnable, BACKSTOP_MS)
        }
    }

    /** Restore after the cue has finished playing (short delayed unmute). */
    fun unmuteSoon(delayMs: Long = UNMUTE_DELAY_MS) {
        handler.removeCallbacks(unmuteRunnable)
        handler.postDelayed(unmuteRunnable, delayMs)
    }

    /** Restore immediately — before speaking, and when the service dies. */
    fun unmute() {
        handler.removeCallbacks(unmuteRunnable)
        unmuteNow()
    }

    private fun unmuteNow() {
        val context = appContext ?: return
        synchronized(lock) {
            if (weMuted.isEmpty()) return
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            for (stream in weMuted) {
                runCatching { am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
            }
            weMuted.clear()
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_MUTED, false).apply()
        }
    }
}
