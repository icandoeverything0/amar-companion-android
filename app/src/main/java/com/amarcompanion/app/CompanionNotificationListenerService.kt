package com.amarcompanion.app

import android.app.Notification
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class CompanionNotificationListenerService : NotificationListenerService() {
    companion object {
        @Volatile private var lastSig: String = ""
        @Volatile private var lastAtMs: Long = 0L
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName || sbn.packageName == "android") return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notif.extras
        var title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim()
            ?: ""
        var body = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: ""

        // Fallback for Android MessagingStyle bundles (WhatsApp, Messenger, Telegram grouped chats)
        if (body.isEmpty() && extras != null) {
            try {
                @Suppress("DEPRECATION")
                val rawMsgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
                if (rawMsgs != null && rawMsgs.isNotEmpty()) {
                    val last = rawMsgs[rawMsgs.size - 1] as? android.os.Bundle
                    val msgText = last?.getCharSequence("text")?.toString()?.trim() ?: ""
                    val sender = last?.getCharSequence("sender")?.toString()?.trim() ?: ""
                    if (msgText.isNotEmpty()) body = msgText
                    if (title.isEmpty() && sender.isNotEmpty()) title = sender
                }
            } catch (_: Exception) {
            }
        }

        if (title.isEmpty() && body.isEmpty()) return

        val now = System.currentTimeMillis()
        val sig = sbn.packageName + "|" + title + "|" + body
        if (sig == lastSig && now - lastAtMs < 2500L) return
        lastSig = sig
        lastAtMs = now

        val appName = try {
            val ai = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(ai).toString()
        } catch (_: Exception) {
            sbn.packageName
        }

        val intent = Intent("com.amarcompanion.DEVICE_EVENT").apply {
            setPackage(packageName)
            putExtra("kind", "notification")
            putExtra("appName", appName)
            putExtra("senderName", title)
            putExtra("senderNumber", "")
            putExtra("title", title)
            putExtra("body", body)
        }
        sendBroadcast(intent)
    }
}
