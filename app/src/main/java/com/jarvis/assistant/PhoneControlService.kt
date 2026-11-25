package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * User-enabled navigation bridge. It performs only explicit global navigation
 * requests initiated from Jarvis; it does not inspect screen text or enter data.
 */
class PhoneControlService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No screen content is collected or transmitted.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var active: PhoneControlService? = null
        fun isEnabled(): Boolean = active != null
        fun goBack(): Boolean = active?.performGlobalAction(GLOBAL_ACTION_BACK) ?: false
        fun goHome(): Boolean = active?.performGlobalAction(GLOBAL_ACTION_HOME) ?: false
        fun openRecents(): Boolean = active?.performGlobalAction(GLOBAL_ACTION_RECENTS) ?: false
    }
}
