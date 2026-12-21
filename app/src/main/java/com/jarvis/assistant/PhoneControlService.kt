package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityEvent
import android.view.WindowManager
import android.util.DisplayMetrics

/** Reads visible accessibility labels only on demand; no screen text is persisted here. */
class PhoneControlService : AccessibilityService() {
    override fun onServiceConnected() { super.onServiceConnected(); active = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onDestroy() { if (active === this) active = null; super.onDestroy() }

    private fun collect(node: AccessibilityNodeInfo?, out: MutableList<String>, max: Int) {
        if (node == null || out.sumOf { it.length } >= max) return
        if (node.isVisibleToUser && !node.isPassword) {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.isNotBlank() && t.length < 500) out.add(t)
            if (d.isNotBlank() && d.length < 250 && d != t) out.add(d)
        }
        for (i in 0 until node.childCount) {
            if (out.sumOf { it.length } >= max) break
            val child = node.getChild(i); collect(child, out, max); child?.recycle()
        }
    }

    private fun clickMatching(node: AccessibilityNodeInfo?, query: String): Boolean {
        if (node == null) return false
        val q = query.trim().lowercase()
        if (node.isVisibleToUser && !node.isPassword) {
            val t = node.text?.toString().orEmpty().lowercase()
            val d = node.contentDescription?.toString().orEmpty().lowercase()
            if (q.isNotBlank() && (t == q || d == q || t.contains(q) || d.contains(q))) {
                if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                val p = node.parent
                val ok = p?.isClickable == true && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                p?.recycle()
                if (ok) return true
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i); val hit = clickMatching(child, query); child?.recycle()
            if (hit) return true
        }
        return false
    }

    private fun editable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && node.isEditable && !node.isPassword) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i); val found = editable(child)
            if (found != null) return found
            child?.recycle()
        }
        return null
    }

    private fun scrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i); val found = scrollable(child)
            if (found != null) return found
            child?.recycle()
        }
        return null
    }

    companion object {
        @Volatile private var active: PhoneControlService? = null
        fun isEnabled() = active != null
        fun goBack() = active?.performGlobalAction(GLOBAL_ACTION_BACK) ?: false
        fun goHome() = active?.performGlobalAction(GLOBAL_ACTION_HOME) ?: false
        fun openRecents() = active?.performGlobalAction(GLOBAL_ACTION_RECENTS) ?: false
        fun readScreenText(maxChars: Int = 5000): String {
            val s = active ?: return "Accessibility service is not enabled."
            val root = s.rootInActiveWindow ?: return "Current screen is not readable."
            val parts = mutableListOf<String>(); s.collect(root, parts, maxChars)
            return parts.distinct().joinToString("\n").take(maxChars).ifBlank { "No readable screen text." }
        }
        fun tapText(label: String): Boolean {
            val s = active ?: return false; val root = s.rootInActiveWindow ?: return false
            return s.clickMatching(root, label)
        }
        fun typeText(value: String): Boolean {
            val s = active ?: return false; val root = s.rootInActiveWindow ?: return false
            var target = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (target == null || !target.isEditable || target.isPassword) target = s.editable(root)
            val n = target ?: return false
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
            val ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args); n.recycle(); return ok
        }
        fun scroll(direction: String): Boolean {
            val s = active ?: return false; val root = s.rootInActiveWindow ?: return false
            val n = s.scrollable(root)
            if (n != null) {
                val a = if (direction.equals("up", true) || direction.equals("backward", true))
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                val ok = n.performAction(a); n.recycle(); if (ok) return true
            }
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            (s.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getMetrics(dm)
            val x = dm.widthPixels * .5f
            val startY = if (direction.equals("up", true)) dm.heightPixels * .25f else dm.heightPixels * .75f
            val endY = if (direction.equals("up", true)) dm.heightPixels * .75f else dm.heightPixels * .25f
            val path = Path().apply { moveTo(x, startY); lineTo(x, endY) }
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 350)).build()
            return s.dispatchGesture(gesture, null, null)
        }
    }
}