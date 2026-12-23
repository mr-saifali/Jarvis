package com.jarvis.agent.capture

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CompletableDeferred

/**
 * DeviceActionExecutor aur PhotoCaptureActivity ka single-flight coordinator.
 * Ek time par sirf ek capture chalta hai; executor final result ka wait karta
 * hai taaki receipt tabhi "done" ho jab file gallery me save ho chuki ho.
 */
object PhotoCapture {

    data class Result(val ok: Boolean, val detail: String)

    private val lock = Any()
    private var pending: CompletableDeferred<Result>? = null

    /**
     * Camera screen start karo. Agar pehle se ek capture chal raha hai to null.
     * Activity background me silently block ho sakti hai — uska pata timeout
     * par chalta hai, isliye yahan sirf start accept hota hai.
     */
    fun start(context: Context, camera: String): CompletableDeferred<Result>? {
        val deferred = synchronized(lock) {
            if (pending?.isActive == true) {
                null
            } else {
                CompletableDeferred<Result>().also { pending = it }
            }
        } ?: return null

        val intent = Intent(context, PhotoCaptureActivity::class.java)
            .putExtra(PhotoCaptureActivity.EXTRA_CAMERA, camera)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            synchronized(lock) { if (pending === deferred) pending = null }
            deferred.complete(
                Result(false, "Android refused to open the camera screen (${e.message}). No photo was taken.")
            )
        }
        return deferred
    }

    /** PhotoCaptureActivity apna final result yahan bhejti hai. */
    fun complete(result: Result) {
        val waiting = synchronized(lock) { pending.also { pending = null } }
        waiting?.complete(result)
    }

    /** Screen kabhi na khuli ho (timeout) to pending state saaf karo. */
    fun abandon(deferred: CompletableDeferred<Result>) {
        synchronized(lock) { if (pending === deferred) pending = null }
        deferred.complete(Result(false, "The camera screen did not respond in time. No photo is confirmed."))
    }
}
