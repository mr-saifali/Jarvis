package com.jarvis.agent.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvis.agent.data.MarcusLogStore
import kotlinx.coroutines.delay
import java.util.ArrayDeque

class MarcusAccessibilityService : AccessibilityService() {

    companion object {
        private const val MAX_CAPTURE_NODES = 160
        private const val MAX_CAPTURE_DEPTH = 12
        private const val MAX_TEXT_PER_NODE = 240

        @Volatile
        var instance: MarcusAccessibilityService? = null
            private set

        @Volatile
        var lastForegroundPackage: String = ""
            private set

        fun isReady(): Boolean = instance != null

        /** Explicit-tap, local-only capture. No screenshot, vision request, or network payload. */
        internal fun captureLocalScreenText(
            maxItems: Int = 10,
            maxChars: Int = 480
        ): ScreenTextCaptureResult {
            val service = instance ?: return ScreenTextCaptureResult(
                status = ScreenTextStatus.UNAVAILABLE,
                message = screenTextFailureMessage(ScreenTextStatus.UNAVAILABLE)
            )
            return service.captureVisibleText(maxItems, maxChars)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        MarcusLogStore.append("Accessibility Service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrBlank() && pkg != packageName) {
            lastForegroundPackage = pkg
        }
    }

    override fun onInterrupt() {
        MarcusLogStore.append("Accessibility Service interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
    }

    private fun captureVisibleText(maxItems: Int, maxChars: Int): ScreenTextCaptureResult {
        if (maxItems <= 0 || maxChars <= 0) {
            return ScreenTextCaptureResult(
                status = ScreenTextStatus.ERROR,
                message = "Capture bounds must be positive. No screen text was read."
            )
        }
        val root = try {
            findNonMarcusCaptureRoot()
        } catch (e: Exception) {
            MarcusLogStore.append("Screen text root unavailable: ${e.javaClass.simpleName}")
            return ScreenTextCaptureResult(
                status = ScreenTextStatus.ERROR,
                message = screenTextFailureMessage(ScreenTextStatus.ERROR)
            )
        } ?: return ScreenTextCaptureResult(
            status = ScreenTextStatus.UNAVAILABLE,
            message = "No other app window is available. Open the app you want to read and try again; no text was read."
        )

        val packageName = root.packageName?.toString().orEmpty()
        val values = mutableListOf<String>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        var hitLimit = false
        try {
            queue.add(root to 0)
            var visited = 0
            while (queue.isNotEmpty()) {
                if (visited >= MAX_CAPTURE_NODES) {
                    hitLimit = true
                    break
                }
                val (node, depth) = queue.removeFirst()
                visited += 1
                try {
                    val excluded = shouldExcludeScreenTextNode(
                        isPassword = node.isPassword,
                        isEditable = node.isEditable,
                        viewIdResourceName = node.viewIdResourceName
                    )
                    if (excluded) continue

                    node.text?.toString()?.take(MAX_TEXT_PER_NODE)?.let(values::add)
                    node.contentDescription?.toString()?.take(MAX_TEXT_PER_NODE)?.let(values::add)
                    if (depth >= MAX_CAPTURE_DEPTH) {
                        if (node.childCount > 0) hitLimit = true
                        continue
                    }
                    for (index in 0 until node.childCount) {
                        if (visited + queue.size >= MAX_CAPTURE_NODES) {
                            hitLimit = true
                            break
                        }
                        val child = node.getChild(index) ?: continue
                        queue.add(child to depth + 1)
                    }
                } finally {
                    node.recycle()
                }
            }

            val base = summarizeScreenTexts(values, maxItems = maxItems, maxChars = maxChars)
            if (base.text.isBlank()) {
                return ScreenTextCaptureResult(
                    status = ScreenTextStatus.EMPTY,
                    packageName = packageName,
                    message = screenTextFailureMessage(ScreenTextStatus.EMPTY)
                )
            }
            val summary = base.copy(truncated = base.truncated || hitLimit)
            return ScreenTextCaptureResult(
                status = ScreenTextStatus.SUCCESS,
                packageName = packageName,
                summary = summary,
                message = buildString {
                    append("Local accessibility text only; no screenshot, vision analysis, or network request. ")
                    append("Password and editable fields were excluded. ")
                    if (summary.truncated) append("Partial capture; safety limits were reached.")
                }
            )
        } catch (e: Exception) {
            MarcusLogStore.append("Screen text capture failed: ${e.javaClass.simpleName}")
            return ScreenTextCaptureResult(
                status = ScreenTextStatus.ERROR,
                packageName = packageName,
                message = screenTextFailureMessage(ScreenTextStatus.ERROR)
            )
        } finally {
            while (queue.isNotEmpty()) {
                runCatching { queue.removeFirst().first.recycle() }
            }
        }
    }

    /** Avoid reading Marcus's own card when the overlay has accessibility focus. */
    private fun findNonMarcusCaptureRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null) {
            if (active.packageName?.toString() != packageName) return active
            active.recycle()
        }
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Int>>()
        windows.orEmpty().forEach { window ->
            val root = window.root ?: return@forEach
            if (root.packageName?.toString() == packageName) {
                root.recycle()
            } else {
                candidates.add(root to window.layer)
            }
        }
        val selected = candidates.maxByOrNull { it.second }?.first
        candidates.forEach { candidate ->
            if (candidate.first !== selected) candidate.first.recycle()
        }
        return selected
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun openNotificationsShade(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    fun openQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    fun lockScreen(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }
    }

    fun takeScreenshotAction(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else {
            false
        }
    }

    fun scroll(down: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findScrollableNode(root) ?: return false
        val action = if (down) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return scrollable.performAction(action)
    }

    fun clickNodeByText(targetText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(targetText)
        for (node in matches) {
            if (clickSelfOrParent(node)) return true
        }
        val byDesc = findNodeByDescription(root, targetText)
        if (byDesc != null && clickSelfOrParent(byDesc)) return true
        return false
    }

    fun typeTextIntoFocusedOrEditable(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findEditableNode(root) ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    suspend fun sendWhatsAppMessage(recipient: String, message: String): Boolean {
        delay(900)
        var openedChat = false
        if (recipient.isNotBlank()) {
            // Try clicking visible contact first
            openedChat = clickNodeByText(recipient)
            if (!openedChat) {
                // Tap WhatsApp Search icon / bar and search for recipient
                val tappedSearch = clickNodeByText("Search") ||
                    clickNodeByText("Ask Meta AI or Search") ||
                    typeTextIntoFocusedOrEditable(recipient)
                if (tappedSearch) {
                    delay(500)
                    typeTextIntoFocusedOrEditable(recipient)
                    delay(900)
                    // Click the matching contact row (skip the first match if it's the search box itself)
                    openedChat = clickNonEditableNodeByText(recipient) || clickNodeByText(recipient)
                }
            }
            if (openedChat) delay(700)
        }

        val typed = typeTextIntoFocusedOrEditable(message)
        if (!typed) return false
        delay(450)
        return clickNodeByText("Send")
    }

    private fun clickNonEditableNodeByText(targetText: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(targetText)
        for (node in matches) {
            if (!node.isEditable && clickSelfOrParent(node)) return true
        }
        return false
    }

    private fun clickSelfOrParent(node: AccessibilityNodeInfo?): Boolean {
        var current = node
        while (current != null) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return false
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val found = findScrollableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findNodeByDescription(node: AccessibilityNodeInfo?, query: String): AccessibilityNodeInfo? {
        if (node == null) return null
        val desc = node.contentDescription?.toString().orEmpty()
        if (desc.contains(query, ignoreCase = true)) return node
        for (i in 0 until node.childCount) {
            val found = findNodeByDescription(node.getChild(i), query)
            if (found != null) return found
        }
        return null
    }
}
