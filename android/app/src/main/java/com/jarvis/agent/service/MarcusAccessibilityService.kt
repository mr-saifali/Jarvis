package com.jarvis.agent.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvis.agent.data.MarcusLogStore
import kotlinx.coroutines.delay

class MarcusAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: MarcusAccessibilityService? = null
            private set

        @Volatile
        var lastForegroundPackage: String = ""
            private set

        fun isReady(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        MarcusLogStore.append("Accessibility Service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only window-state transitions change the foreground app; content and
        // click events fire constantly and must not churn this volatile field.
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank()) lastForegroundPackage = pkg
        }
        // Screen Recall (opt-in, on-device). Throttled inside ScreenRecall.
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            val pkg = event.packageName?.toString().orEmpty()
            if (pkg.isNotBlank() && com.jarvis.agent.agentic.ScreenRecall.enabled(this)) {
                runCatching { com.jarvis.agent.agentic.ScreenRecall.maybeCapture(this, pkg, rootInActiveWindow) }
            }
        }
    }

    override fun onInterrupt() {
        MarcusLogStore.append("Accessibility Service interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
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

    // ---------------- Screen agent: numbered snapshot + act by index ----------------

    private val snapshotNodes = mutableListOf<AccessibilityNodeInfo>()

    /** Numbered list of useful on-screen elements; indices stay valid until the next snapshot. */
    fun screenSnapshot(maxNodes: Int = 140): String {
        snapshotNodes.clear()
        val root = rootInActiveWindow ?: return "(screen not readable)"
        val lines = mutableListOf<String>()
        val screen = Rect()
        root.getBoundsInScreen(screen)
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || snapshotNodes.size >= maxNodes) return
            if (!node.isVisibleToUser) return
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString()?.trim().orEmpty() else ""
            val useful = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable ||
                text.isNotEmpty() || desc.isNotEmpty()
            if (useful) {
                val label = listOf(text, desc, hint).filter { it.isNotEmpty() }.distinct().joinToString(" · ").take(90)
                if (label.isNotEmpty() || node.isEditable || node.isScrollable) {
                    val kind = node.className?.toString()?.substringAfterLast('.')?.take(20) ?: "View"
                    val flags = buildList {
                        if (node.isClickable) add("clickable")
                        if (node.isEditable) add("editable")
                        if (node.isScrollable) add("scrollable")
                        if (node.isCheckable) add(if (node.isChecked) "checked" else "unchecked")
                        if (!node.isEnabled) add("disabled")
                        if (node.isPassword) add("password")
                    }.joinToString(",")
                    val idx = snapshotNodes.size
                    snapshotNodes.add(node)
                    lines.add("[$idx] $kind \"${label.replace('\n', ' ')}\" $flags".trim())
                }
            }
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        visit(root, 0)
        return if (lines.isEmpty()) "(no readable elements)" else lines.joinToString("\n")
    }

    /** Plain visible text of the current screen, skipping password fields. */
    fun screenText(max: Int = 6000): String {
        val root = rootInActiveWindow ?: return ""
        val parts = mutableListOf<String>()
        fun visit(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40) return
            if (n.isPassword) return
            if (n.isVisibleToUser) {
                val t = n.text?.toString()?.trim().orEmpty().ifEmpty { n.contentDescription?.toString()?.trim().orEmpty() }
                if (t.isNotEmpty()) parts.add(t)
            }
            for (i in 0 until n.childCount) visit(n.getChild(i), depth + 1)
        }
        visit(root, 0)
        return parts.distinct().joinToString("\n").take(max)
    }

    fun snapshotLine(index: Int): String {
        val node = snapshotNodes.getOrNull(index) ?: return ""
        return listOfNotNull(node.text?.toString(), node.contentDescription?.toString()).joinToString(" ")
    }

    fun isPasswordAt(index: Int): Boolean = snapshotNodes.getOrNull(index)?.isPassword == true

    fun tapIndex(index: Int): Boolean {
        val node = snapshotNodes.getOrNull(index) ?: return false
        if (clickSelfOrParent(node)) return true
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.isEmpty) return false
        return tapAt(r.exactCenterX(), r.exactCenterY())
    }

    fun typeAtIndex(index: Int, text: String): Boolean {
        val node = snapshotNodes.getOrNull(index)?.takeIf { it.isEditable && !it.isPassword }
            ?: return typeTextIntoFocusedOrEditable(text)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scrollIndex(index: Int, down: Boolean): Boolean {
        var node = snapshotNodes.getOrNull(index)
        while (node != null && !node.isScrollable) node = node.parent
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (node != null && node.performAction(action)) return true
        if (scroll(down)) return true
        // Fallback swipe across the middle of the screen.
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val (from, to) = if (down) dm.heightPixels * 0.72f to dm.heightPixels * 0.30f else dm.heightPixels * 0.30f to dm.heightPixels * 0.72f
        return swipe(x, from, x, to)
    }

    private fun tapAt(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < 24) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        if (Build.VERSION.SDK_INT < 24) return false
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 320))
            .build()
        return dispatchGesture(gesture, null, null)
    }
}
