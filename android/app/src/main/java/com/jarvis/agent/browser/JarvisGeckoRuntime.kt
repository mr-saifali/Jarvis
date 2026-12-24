package com.jarvis.agent.browser

import android.content.Context
import org.mozilla.geckoview.GeckoRuntime

/**
 * GeckoView allows only one GeckoRuntime per Android process. Keep a single
 * process-lifetime runtime shared by every Jarvis browser tab (and never shut
 * it down when the browser UI closes).
 */
object JarvisGeckoRuntime {
    @Volatile
    private var instance: GeckoRuntime? = null

    fun get(context: Context): GeckoRuntime = synchronized(this) {
        instance ?: GeckoRuntime.getDefault(context.applicationContext).also { instance = it }
    }
}
