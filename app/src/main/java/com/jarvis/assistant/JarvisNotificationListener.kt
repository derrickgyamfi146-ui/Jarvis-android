package com.jarvis.assistant

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray

/**
 * Privacy-minimised notification listener.
 * Stores only package name and event time; never reads notification title or body.
 */
class JarvisNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
    }

    override fun onListenerDisconnected() {
        connected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        val prefs = getSharedPreferences("jarvis_local", MODE_PRIVATE)
        val existing = try { JSONArray(prefs.getString("notification_events", "[]") ?: "[]") }
            catch (_: Exception) { JSONArray() }
        val record = org.json.JSONObject()
            .put("package", item.packageName)
            .put("time", item.postTime)
        existing.put(record)
        while (existing.length() > 25) {
            val trimmed = JSONArray()
            for (i in 1 until existing.length()) trimmed.put(existing.get(i))
            prefs.edit().putString("notification_events", trimmed.toString()).apply()
            return
        }
        prefs.edit().putString("notification_events", existing.toString()).apply()
    }

    companion object {
        @Volatile var connected: Boolean = false
            private set
    }
}
