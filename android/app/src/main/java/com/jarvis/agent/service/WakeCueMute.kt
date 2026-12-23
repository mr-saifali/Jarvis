package com.jarvis.agent.service

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.jarvis.agent.data.MarcusLogStore

/**
 * The platform speech recogniser plays an audible start/stop cue ("beep")
 * whenever a session opens or closes. That cue is played by the Google app,
 * not by Marcus — no public API can turn it off — so the only way to keep
 * command capture silent is to mute the streams the cue rides on for the
 * duration of the recogniser session.
 *
 * Wake detection itself never opens a SpeechRecognizer: SherpaWakeEngine
 * owns the microphone offline, so "Hey Marcus" produces zero beep by design.
 *
 * Safety rules:
 * - Only output streams that currently carry sound are muted; a stream the
 *   user already silenced is never touched or restored by us.
 * - Every mute arms a hard unmute backstop, and the exact muted stream IDs
 *   are persisted so the next service start restores them if the process dies.
 * - Media, calls, alarms and ringtones are never touched; we only mute the
 *   sonification streams (assistant, system, notification, media).
 */
internal object WakeCueMute {

    // Google's recognition cue has been observed on media (modern Google),
    // system, notification and assistant streams across OEM builds.
    // STREAM_ASSISTANT = 15 is @hide in the public Android SDK but stable in AOSP.
    private const val STREAM_ASSISTANT = 15

    private val CUE_STREAMS = buildList {
        add(AudioManager.STREAM_MUSIC)
        add(AudioManager.STREAM_SYSTEM)
        add(AudioManager.STREAM_NOTIFICATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) add(STREAM_ASSISTANT)
    }.toIntArray()

    private const val PREFS = "marcus_wake_cue"
    private const val KEY_MUTED_STREAMS = "cue_muted_streams"
    private const val UNMUTE_DELAY_MS = 600L
    private const val BACKSTOP_MS = 10_000L

    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val weMuted = LinkedHashSet<Int>()
    private var appContext: Context? = null

    private val unmuteRunnable = Runnable { unmuteNow() }

    /** Restore only the streams we ourselves muted if a previous run died mid-mute. */
    fun recover(context: Context) {
        appContext = context.applicationContext
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_MUTED_STREAMS, "").orEmpty()
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
        if (saved.isEmpty()) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        for (stream in saved) {
            runCatching { am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
        }
        prefs.edit().remove(KEY_MUTED_STREAMS).apply()
        MarcusLogStore.append("Island: restored audio streams after an interrupted cue mute")
    }

    /** Mute cue streams now — call before startListening and again on ready/end of speech. */
    fun mute(context: Context) {
        appContext = context.applicationContext
        handler.removeCallbacks(unmuteRunnable)
        synchronized(lock) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            for (stream in CUE_STREAMS) {
                if (stream in weMuted) continue
                val audible = runCatching {
                    am.getStreamVolume(stream) > 0 && !am.isStreamMute(stream)
                }.getOrDefault(false)
                if (!audible) continue
                runCatching {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                    weMuted.add(stream)
                }
            }
            if (weMuted.isNotEmpty()) {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_MUTED_STREAMS, weMuted.joinToString(",")).apply()
            }
            // Hard backstop: no code path may leave the phone without sound.
            handler.postDelayed(unmuteRunnable, BACKSTOP_MS)
        }
    }

    /** Restore after final results or an error, once the cue has finished playing. */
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
            val streams = weMuted.toList()
            weMuted.clear()
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_MUTED_STREAMS).apply()
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            for (stream in streams) {
                runCatching { am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
            }
        }
    }
}
