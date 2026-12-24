package com.jarvis.agent.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One-shot bridge from spoken/typed Jarvis commands to the embedded browser
 * route. The command processor posts a query here; the app root consumes it.
 */
object JarvisBrowserBridge {
    private val _request = MutableStateFlow<String?>(null)
    val request: StateFlow<String?> = _request.asStateFlow()

    fun open(query: String) {
        _request.value = query
    }

    fun consume() {
        _request.value = null
    }
}
