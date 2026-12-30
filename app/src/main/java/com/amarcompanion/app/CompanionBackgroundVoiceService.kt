package com.amarcompanion.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class CompanionBackgroundVoiceService : Service() {
    companion object {
        const val CHANNEL_ID = "amar_bg_voice_channel"
        const val NOTIF_ID = 4107
        const val ACTION_START = "com.amarcompanion.BG_VOICE_START"
        const val ACTION_STOP = "com.amarcompanion.BG_VOICE_STOP"

        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var isPausedForFocus: Boolean = false
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var callReceiverRegistered: Boolean = false
    private var pausedByCall: Boolean = false
    private var pausedByAudioFocus: Boolean = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                pausedByAudioFocus = true
                updateFocusState("audio_focus")
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                pausedByAudioFocus = false
                updateFocusState("audio_focus_regained")
            }
        }
    }

    private val callStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != "com.amarcompanion.CALL_STATE_CHANGED") return
            when (intent.getStringExtra("state")) {
                "ringing", "offhook" -> {
                    pausedByCall = true
                    updateFocusState("phone_call")
                }
                "idle" -> {
                    pausedByCall = false
                    requestVoiceAudioFocus()
                    updateFocusState("call_ended")
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        createChannel()
        registerCallStateListener()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }
        if (!startForegroundSafely()) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        requestVoiceAudioFocus()
        isRunning = true
        broadcastState(true)
        return START_STICKY
    }

    private fun registerCallStateListener() {
        if (callReceiverRegistered) return
        try {
            ContextCompat.registerReceiver(
                this,
                callStateReceiver,
                IntentFilter("com.amarcompanion.CALL_STATE_CHANGED"),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            callReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterCallStateListener() {
        if (!callReceiverRegistered) return
        try {
            unregisterReceiver(callStateReceiver)
        } catch (_: Exception) {
        }
        callReceiverRegistered = false
    }

    private fun requestVoiceAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(audioFocusListener)
                    .build()
                focusRequest = req
                val result = am.requestAudioFocus(req)
                if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    pausedByAudioFocus = false
                }
            } else {
                @Suppress("DEPRECATION")
                val result = am.requestAudioFocus(
                    audioFocusListener,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    pausedByAudioFocus = false
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun abandonVoiceAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(audioFocusListener)
            }
        } catch (_: Exception) {
        }
    }

    private fun updateFocusState(reason: String) {
        val nowPaused = pausedByCall || pausedByAudioFocus
        isPausedForFocus = nowPaused
        try {
            sendBroadcast(Intent("com.amarcompanion.BG_VOICE_FOCUS").apply {
                setPackage(packageName)
                putExtra("paused", nowPaused)
                putExtra("reason", reason)
            })
        } catch (_: Exception) {
        }
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    private fun broadcastState(running: Boolean) {
        try {
            sendBroadcast(Intent("com.amarcompanion.BG_VOICE_CHANGED").apply {
                setPackage(packageName)
                putExtra("running", running)
            })
        } catch (_: Exception) {
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Background Voice Assistant",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps live voice listening active in the background"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("invoke_assistant", true)
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, CompanionBackgroundVoiceService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val statusText = when {
            pausedByCall -> "Paused during phone call — resumes automatically"
            pausedByAudioFocus -> "Paused for another audio app"
            else -> "Background mode ON — tap to talk anytime"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Amar Companion Ready")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_btn_speak_now, "Talk Now", openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundSafely(): Boolean {
        return try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "AmarCompanion::BackgroundVoiceWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun stopSelfCleanly() {
        isRunning = false
        isPausedForFocus = false
        pausedByCall = false
        pausedByAudioFocus = false
        abandonVoiceAudioFocus()
        unregisterCallStateListener()
        broadcastState(false)
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        isPausedForFocus = false
        pausedByCall = false
        pausedByAudioFocus = false
        abandonVoiceAudioFocus()
        unregisterCallStateListener()
        broadcastState(false)
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
