package com.jarvis.agent.browser

import android.content.Context
import com.jarvis.agent.data.MarcusLogStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Voice/chat/Brain → multi-screen workspace bridge (in-app, 0 Brain tokens). */
object MultiScreenBridge {
    private val _request = MutableSharedFlow<MultiWindowLogic.Command>(extraBufferCapacity = 8)
    val request: SharedFlow<MultiWindowLogic.Command> = _request.asSharedFlow()

    fun emit(command: MultiWindowLogic.Command): Boolean = _request.tryEmit(command)

    /** Single deterministic state write: update on-device store, then signal the open workspace. */
    fun dispatch(context: Context, command: MultiWindowLogic.Command): String {
        val (next, msg) = MultiWindowLogic.apply(MultiWindowStore.load(context), command)
        MultiWindowStore.save(context, next)
        MarcusLogStore.append("Multi-screen: $msg")
        emit(command)
        return msg
    }
}
