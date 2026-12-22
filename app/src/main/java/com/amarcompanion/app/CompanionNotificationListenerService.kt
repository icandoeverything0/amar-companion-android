package com.amarcompanion.app

import android.app.Notification
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class CompanionNotificationListenerService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName || sbn.packageName == "android") return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notif.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val body = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: ""
        if (title.isEmpty() && body.isEmpty()) return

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
