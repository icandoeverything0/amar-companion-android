package com.amarcompanion.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class CompanionWhatsAppAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        private var armedUntilMs: Long = 0L

        @Volatile
        var instance: CompanionWhatsAppAccessibilityService? = null

        fun armAutoSend() {
            armedUntilMs = System.currentTimeMillis() + 10_000L
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (System.currentTimeMillis() > armedUntilMs) return
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return

        val root = rootInActiveWindow ?: return
        val sendNodes = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        for (node in sendNodes) {
            if (clickNodeOrParent(node)) {
                armedUntilMs = 0L
                return
            }
        }
        val labels = listOf("Send", "পাঠান", "সেন্ড")
        for (lbl in labels) {
            val byText = root.findAccessibilityNodeInfosByText(lbl)
            for (node in byText) {
                if (clickNodeOrParent(node)) {
                    armedUntilMs = 0L
                    return
                }
            }
        }
    }

    fun readVisibleScreenText(maxItems: Int = 45): String {
        val root = rootInActiveWindow ?: return ""
        val seen = LinkedHashSet<String>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || seen.size >= maxItems) return
            val txt = node.text?.toString()?.trim()
            if (!txt.isNullOrEmpty() && txt.length >= 2) {
                seen.add(txt.take(120))
            } else {
                val desc = node.contentDescription?.toString()?.trim()
                if (!desc.isNullOrEmpty() && desc.length >= 2) {
                    seen.add(desc.take(120))
                }
            }
            for (i in 0 until node.childCount) {
                if (seen.size >= maxItems) break
                walk(node.getChild(i), depth + 1)
            }
        }
        walk(root, 0)
        return seen.joinToString("\n")
    }

    private fun findScrollableNode(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isScrollable) return root
        for (i in 0 until root.childCount) {
            val found = findScrollableNode(root.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun dispatchSwipe(direction: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.5f
        val path = Path()
        when (direction.lowercase()) {
            "up", "top" -> {
                path.moveTo(cx, dm.heightPixels * 0.28f)
                path.lineTo(cx, dm.heightPixels * 0.78f)
            }
            "left" -> {
                path.moveTo(dm.widthPixels * 0.2f, cy)
                path.lineTo(dm.widthPixels * 0.8f, cy)
            }
            "right" -> {
                path.moveTo(dm.widthPixels * 0.8f, cy)
                path.lineTo(dm.widthPixels * 0.2f, cy)
            }
            else -> {
                path.moveTo(cx, dm.heightPixels * 0.78f)
                path.lineTo(cx, dm.heightPixels * 0.28f)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun scrollScreen(direction: String): Boolean {
        val dir = direction.lowercase()
        val scrollable = findScrollableNode(rootInActiveWindow)
        if (scrollable != null) {
            val action = if (dir == "up" || dir == "top" || dir == "left") {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            }
            if (scrollable.performAction(action)) return true
        }
        return dispatchSwipe(dir)
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var curr = node
        var hops = 0
        while (curr != null && hops < 4) {
            if (curr.isClickable && curr.isEnabled) {
                return curr.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            curr = curr.parent
            hops += 1
        }
        return false
    }

    private fun dispatchTapAtBounds(node: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return try {
            val rect = android.graphics.Rect()
            node.getBoundsInScreen(rect)
            if (rect.isEmpty || rect.width() <= 0 || rect.height() <= 0) return false
            val path = Path().apply {
                moveTo(rect.exactCenterX(), rect.exactCenterY())
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (_: Exception) {
            false
        }
    }

    fun clickByText(rawTarget: String): Boolean {
        val target = rawTarget.trim()
        if (target.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(target)
        for (node in matches) {
            if (clickNodeOrParent(node)) return true
        }
        for (node in matches) {
            if (dispatchTapAtBounds(node)) return true
        }
        val low = target.lowercase()
        var fallbackNode: AccessibilityNodeInfo? = null
        fun walkDesc(node: AccessibilityNodeInfo?, depth: Int): Boolean {
            if (node == null || depth > 14) return false
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            val txt = node.text?.toString()?.lowercase() ?: ""
            if (desc.contains(low) || txt.contains(low)) {
                if (clickNodeOrParent(node)) return true
                if (fallbackNode == null) fallbackNode = node
            }
            for (i in 0 until node.childCount) {
                if (walkDesc(node.getChild(i), depth + 1)) return true
            }
            return false
        }
        if (walkDesc(root, 0)) return true
        return fallbackNode?.let { dispatchTapAtBounds(it) } ?: false
    }

    fun performSystemAction(action: String): Boolean {
        return when (action.lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            else -> false
        }
    }

    override fun onInterrupt() {
    }
}
