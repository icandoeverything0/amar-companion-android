package com.amarcompanion.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

class CallStateReceiver : BroadcastReceiver() {
    companion object {
        @Volatile private var lastRingNumber: String = ""
        @Volatile private var lastRingAtMs: Long = 0L
    }

    private fun lookupCallerName(context: Context, number: String): String {
        if (number.isBlank()) return ""
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ""
        }
        return try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) ?: "" else ""
            } ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return

        val callPhase = when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> "ringing"
            TelephonyManager.EXTRA_STATE_OFFHOOK -> "offhook"
            TelephonyManager.EXTRA_STATE_IDLE -> "idle"
            else -> return
        }

        // Always notify the background voice service & WebView about call phase transitions
        // so live voice sessions pause cleanly during phone calls and resume afterward.
        try {
            context.sendBroadcast(Intent("com.amarcompanion.CALL_STATE_CHANGED").apply {
                setPackage(context.packageName)
                putExtra("state", callPhase)
            })
        } catch (_: Exception) {
        }

        if (state != TelephonyManager.EXTRA_STATE_RINGING) return

        @Suppress("DEPRECATION")
        val rawNumber = (intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: "").trim()
        val now = System.currentTimeMillis()
        // Android 9+ may emit two RINGING broadcasts (one empty, one with number). Debounce cleanly.
        if (rawNumber.isEmpty() && now - lastRingAtMs < 2500L) return
        if (rawNumber.isNotEmpty() && rawNumber == lastRingNumber && now - lastRingAtMs < 4000L) return
        lastRingNumber = rawNumber
        lastRingAtMs = now

        val callerName = lookupCallerName(context, rawNumber)

        val broadcast = Intent("com.amarcompanion.DEVICE_EVENT").apply {
            setPackage(context.packageName)
            putExtra("kind", "incoming_call")
            putExtra("appName", "Phone Call")
            putExtra("senderName", callerName.ifEmpty { rawNumber.ifEmpty { "Unknown Caller" } })
            putExtra("senderNumber", rawNumber)
            putExtra("title", if (callerName.isNotEmpty()) "$callerName কল দিচ্ছে" else "ইনকামিং কল")
            putExtra("body", rawNumber)
        }
        context.sendBroadcast(broadcast)
    }
}
