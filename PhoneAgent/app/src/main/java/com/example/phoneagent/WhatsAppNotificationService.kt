package com.example.phoneagent

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.app.RemoteInput
import android.util.Log

class WhatsAppNotificationService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Diag.log("notification listener connected")
    }

    override fun onListenerDisconnected() {
        instance = null
        Diag.log("notification listener disconnected")
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var instance: WhatsAppNotificationService? = null

        fun hasAccess(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            val component = ComponentName(context, WhatsAppNotificationService::class.java).flattenToString()
            return enabled.split(':').any { it.equals(component, ignoreCase = true) }
        }

        fun reply(context: Context, app: String, contact: String, message: String): String {
            if (!hasAccess(context)) return "ERROR: Notification access is disabled. Enable Phone Agent under Android Settings > Notification access, then retry."
            val listener = instance ?: return "ERROR: Notification access is enabled but Android has not connected the listener yet. Reopen Phone Agent and retry."
            val packageName = when (app.lowercase()) {
                "business", "whatsapp business", "wa business" -> "com.whatsapp.w4b"
                else -> "com.whatsapp"
            }
            fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()
            val wanted = norm(contact)
            if (wanted.isEmpty()) return "NO_MATCH: use the contact name exactly as saved."
            val candidates = try {
                listener.activeNotifications.orEmpty().filter { sbn ->
                    if (sbn.packageName != packageName || sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return@filter false
                    val extras = sbn.notification.extras
                    val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString().orEmpty()
                        .ifBlank { extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty() }
                    " ${norm(title)} ".contains(" $wanted ")
                }
            } catch (e: SecurityException) {
                return "ERROR: Android denied access to active notifications: ${e.message ?: "permission unavailable"}"
            } catch (e: Exception) {
                return "ERROR: Could not read WhatsApp notifications: ${e.javaClass.simpleName}"
            }
            val matches = candidates.filter { norm((it.notification.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: it.notification.extras.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty()) == wanted }
            if (matches.isEmpty() && candidates.isNotEmpty()) return "AMBIGUOUS: only similar names found: " + candidates.joinToString { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString() } + ". Ask the user for the full name."
            if (matches.isEmpty()) return "NO_MATCH: No active WhatsApp notification was found for '$contact'. Android only exposes chats that currently have a notification; the chat may be muted, already dismissed, or have no unread message."
            if (matches.size > 1) return "AMBIGUOUS: More than one active notification matched '$contact'. Open WhatsApp and select the correct chat manually."

            val notification = matches.single().notification
            val actions = notification.actions.orEmpty()
            val action = actions.firstOrNull { it.remoteInputs?.isNotEmpty() == true &&
                (it.title?.toString()?.contains("reply", true) == true || it.remoteInputs?.any { ri -> ri.resultKey.isNotBlank() } == true) }
                ?: return "NO_REPLY_ACTION: The notification for '$contact' has no inline reply action. Open WhatsApp and reply in the chat."
            val remoteInputs = action.remoteInputs ?: return "NO_REPLY_ACTION: The notification has no RemoteInput reply field."
            val input = remoteInputs.firstOrNull { it.allowFreeFormInput } ?: remoteInputs.firstOrNull()
                ?: return "NO_REPLY_ACTION: The notification has no usable reply field."
            return try {
                val fillIn = Intent()
                val results = Bundle().apply { putCharSequence(input.resultKey, message) }
                RemoteInput.addResultsToIntent(remoteInputs, fillIn, results)
                action.actionIntent.send(listener, 0, fillIn)
                Diag.log("WhatsApp notification reply accepted")
                "Android accepted the WhatsApp notification reply action for '$contact'. Delivery is not independently confirmed."
            } catch (e: PendingIntent.CanceledException) {
                "ERROR: WhatsApp's reply action expired. Open the chat and try again."
            } catch (e: SecurityException) {
                "ERROR: Android blocked the notification reply action: ${e.message ?: "permission denied"}"
            } catch (e: Exception) {
                "ERROR: Notification reply failed: ${e.javaClass.simpleName}"
            }
        }
    }
}
