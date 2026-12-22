package com.amarcompanion.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var nativeTts: TextToSpeech? = null
    @Volatile private var nativeTtsReady: Boolean = false
    @Volatile private var pendingTtsText: String? = null
    @Volatile private var pendingAssistantInvoke: Boolean = false
    private var webPageReady: Boolean = false

    private val bgVoiceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != "com.amarcompanion.BG_VOICE_CHANGED") return
            val running = intent.getBooleanExtra("running", false)
            runOnUiThread {
                if (::webView.isInitialized) {
                    webView.evaluateJavascript(
                        "window.dispatchEvent(new CustomEvent('amar-bg-voice-changed', { detail: { running: $running } }))",
                        null
                    )
                }
            }
        }
    }

    private fun isAssistantLaunchIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val act = intent.action ?: ""
        return act == Intent.ACTION_ASSIST ||
            act == Intent.ACTION_VOICE_COMMAND ||
            intent.getBooleanExtra("invoke_assistant", false)
    }

    private fun dispatchAssistantInvoke() {
        if (!::webView.isInitialized || !webPageReady) {
            pendingAssistantInvoke = true
            return
        }
        runOnUiThread {
            webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('amar-assistant-invoke'))",
                null
            )
        }
    }

    private val deviceEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != "com.amarcompanion.DEVICE_EVENT") return
            val json = JSONObject().apply {
                put("kind", intent.getStringExtra("kind") ?: "notification")
                put("appName", intent.getStringExtra("appName") ?: "")
                put("senderName", intent.getStringExtra("senderName") ?: "")
                put("senderNumber", intent.getStringExtra("senderNumber") ?: "")
                put("title", intent.getStringExtra("title") ?: "")
                put("body", intent.getStringExtra("body") ?: "")
                put("source", "android_apk")
            }.toString()
            runOnUiThread {
                if (::webView.isInitialized) {
                    webView.evaluateJavascript(
                        "window.dispatchEvent(new CustomEvent('amar-device-event', { detail: $json }))",
                        null
                    )
                }
            }
        }
    }

    private fun isDeviceOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    inner class NotificationBridge {
        @JavascriptInterface
        fun isNotificationAccessEnabled(): Boolean {
            val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
            val cn = ComponentName(this@MainActivity, CompanionNotificationListenerService::class.java)
            return enabled.contains(cn.flattenToString()) || enabled.contains(packageName)
        }

        @JavascriptInterface
        fun openNotificationAccessSettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        }

        @JavascriptInterface
        fun expandNotificationsPanel(): Boolean {
            return try {
                @SuppressLint("WrongConstant")
                val statusBarService = getSystemService("statusbar") ?: return false
                val statusBarManager = Class.forName("android.app.StatusBarManager")
                val method = statusBarManager.getMethod("expandNotificationsPanel")
                runOnUiThread {
                    try {
                        method.invoke(statusBarService)
                    } catch (_: Exception) {
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun isWhatsAppAutoSendEnabled(): Boolean {
            val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            return enabled.contains(CompanionWhatsAppAccessibilityService::class.java.simpleName)
        }

        @JavascriptInterface
        fun isScreenControlEnabled(): Boolean {
            return CompanionWhatsAppAccessibilityService.instance != null || isWhatsAppAutoSendEnabled()
        }

        @JavascriptInterface
        fun readScreenText(): String {
            return CompanionWhatsAppAccessibilityService.instance?.readVisibleScreenText() ?: ""
        }

        @JavascriptInterface
        fun scrollScreen(direction: String): Boolean {
            return CompanionWhatsAppAccessibilityService.instance?.scrollScreen(direction) ?: false
        }

        @JavascriptInterface
        fun clickByText(target: String): Boolean {
            return CompanionWhatsAppAccessibilityService.instance?.clickByText(target) ?: false
        }

        @JavascriptInterface
        fun performGlobal(action: String): Boolean {
            val handled = CompanionWhatsAppAccessibilityService.instance?.performSystemAction(action) ?: false
            if (handled) return true
            if (action.equals("home", ignoreCase = true)) {
                return try {
                    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_HOME)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    startActivity(homeIntent)
                    true
                } catch (_: Exception) {
                    false
                }
            }
            return false
        }

        @JavascriptInterface
        fun startBackgroundVoice(): Boolean {
            return try {
                val hasMic = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasMic) return false
                getSharedPreferences("amar_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("bg_auto_start", true)
                    .apply()
                val svcIntent = Intent(this@MainActivity, CompanionBackgroundVoiceService::class.java).apply {
                    action = CompanionBackgroundVoiceService.ACTION_START
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(this@MainActivity, svcIntent)
                } else {
                    startService(svcIntent)
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun stopBackgroundVoice(): Boolean {
            return try {
                getSharedPreferences("amar_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("bg_auto_start", false)
                    .apply()
                val svcIntent = Intent(this@MainActivity, CompanionBackgroundVoiceService::class.java).apply {
                    action = CompanionBackgroundVoiceService.ACTION_STOP
                }
                startService(svcIntent)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun isBackgroundVoiceRunning(): Boolean {
            return CompanionBackgroundVoiceService.isRunning
        }

        @JavascriptInterface
        fun openAccessibilitySettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        }

        @JavascriptInterface
        fun speakAloud(rawText: String): Boolean {
            val clean = rawText.trim().take(1200)
            if (clean.isEmpty()) return false
            runOnUiThread {
                try {
                    if (nativeTts == null) {
                        pendingTtsText = clean
                        nativeTts = TextToSpeech(this@MainActivity) { status ->
                            if (status == TextToSpeech.SUCCESS) {
                                nativeTtsReady = true
                                val tts = nativeTts
                                if (tts != null) {
                                    val bd = Locale("bn", "BD")
                                    val resBd = tts.setLanguage(bd)
                                    if (resBd == TextToSpeech.LANG_MISSING_DATA || resBd == TextToSpeech.LANG_NOT_SUPPORTED) {
                                        val resIn = tts.setLanguage(Locale("bn", "IN"))
                                        if (resIn == TextToSpeech.LANG_MISSING_DATA || resIn == TextToSpeech.LANG_NOT_SUPPORTED) {
                                            tts.language = Locale.getDefault()
                                        }
                                    }
                                    val queued = pendingTtsText
                                    pendingTtsText = null
                                    if (!queued.isNullOrBlank()) {
                                        tts.speak(queued, TextToSpeech.QUEUE_FLUSH, null, "amar_tts_" + System.currentTimeMillis())
                                    }
                                }
                            }
                        }
                    } else if (nativeTtsReady) {
                        nativeTts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "amar_tts_" + System.currentTimeMillis())
                    } else {
                        pendingTtsText = clean
                    }
                } catch (_: Exception) {
                }
            }
            return true
        }

        @JavascriptInterface
        fun stopSpeaking() {
            runOnUiThread {
                pendingTtsText = null
                try {
                    nativeTts?.stop()
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun isBatteryOptimizationIgnored(): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.isIgnoringBatteryOptimizations(packageName)
            } else {
                true
            }
        }

        @JavascriptInterface
        fun requestIgnoreBatteryOptimization(): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    runOnUiThread {
                        try {
                            startActivity(intent)
                        } catch (_: Exception) {
                            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    }
                    true
                } else {
                    true
                }
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun openDefaultAssistantSettings(): Boolean {
            return try {
                runOnUiThread {
                    try {
                        startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                    } catch (_: Exception) {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun canDrawOverlayBubble(): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Settings.canDrawOverlays(this@MainActivity)
            } else {
                true
            }
        }

        @JavascriptInterface
        fun openOverlaySettings(): Boolean {
            return try {
                runOnUiThread {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                        startActivity(intent)
                    } else {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun startFloatingBubble(): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@MainActivity)) {
                    return false
                }
                val svcIntent = Intent(this@MainActivity, CompanionBubbleService::class.java).apply {
                    action = CompanionBubbleService.ACTION_SHOW
                }
                startService(svcIntent)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun stopFloatingBubble(): Boolean {
            return try {
                val svcIntent = Intent(this@MainActivity, CompanionBubbleService::class.java).apply {
                    action = CompanionBubbleService.ACTION_HIDE
                }
                startService(svcIntent)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun isFloatingBubbleRunning(): Boolean {
            return CompanionBubbleService.isRunning
        }
    }

    inner class ContactsBridge {
        private fun banglaPhonetic(input: String): String {
            val map = mapOf(
                'অ' to "o", 'আ' to "a", 'ই' to "i", 'ঈ' to "i", 'উ' to "u", 'ঊ' to "u",
                'এ' to "e", 'ঐ' to "oi", 'ও' to "o", 'ঔ' to "ou", 'া' to "a", 'ি' to "i",
                'ী' to "i", 'ু' to "u", 'ূ' to "u", 'ে' to "e", 'ো' to "o",
                'ক' to "k", 'খ' to "kh", 'গ' to "g", 'ঘ' to "gh", 'চ' to "ch", 'ছ' to "ch",
                'জ' to "j", 'ঝ' to "jh", 'ট' to "t", 'ঠ' to "th", 'ড' to "d", 'ঢ' to "dh",
                'ত' to "t", 'থ' to "th", 'দ' to "d", 'ধ' to "dh", 'ন' to "n", 'ণ' to "n",
                'প' to "p", 'ফ' to "f", 'ব' to "b", 'ভ' to "v", 'ম' to "m", 'য' to "j",
                'র' to "r", 'ল' to "l", 'শ' to "s", 'ষ' to "s", 'স' to "s", 'হ' to "h",
                'ড়' to "r", 'য়' to "y", 'ং' to "ng", '্' to ""
            )
            val sb = StringBuilder()
            for (c in input.lowercase()) {
                sb.append(map[c] ?: c.toString())
            }
            return sb.toString()
                .replace("ph", "f").replace("bh", "v").replace("sh", "s")
                .replace(Regex("[aeiou]+"), "a").trim()
        }

        private fun cleanContactQuery(raw: String): String {
            val noPrefix = raw.lowercase()
                .replace(Regex("^(?:whatsapp|কল|call|sms|ফোন|মেসেজ)[:\\-\\s]+"), "")
                .replace(Regex("[:\\-\\?!।,]+"), " ")
                .trim()
            val stopWords = setOf("কল", "ফোন", "দাও", "করো", "দে", "লাগাও", "call", "dial", "phone", "whatsapp", "sms", "message", "পাঠাও", "লেখো")
            val words = noPrefix.split(Regex("\\s+")).filter { it.length >= 2 && !stopWords.contains(it) }
            val picked = words.firstOrNull() ?: noPrefix
            return picked
                .replace(Regex("(?:য়ের|এর|কে|রে|তে)$"), "")
                .trim()
        }

        private fun expandContactAliases(qClean: String): List<String> {
            val groups = listOf(
                listOf("আম্মু", "আম্মা", "মা", "ammu", "amma", "mom", "mother", "maa"),
                listOf("আব্বু", "আব্বা", "বাবা", "abbu", "abba", "dad", "father", "baba", "papa"),
                listOf("ভাইয়া", "ভাইয়া", "ভাই", "vai", "bhai", "vaiya", "bhaiya", "brother", "bro"),
                listOf("আপু", "বোন", "apu", "api", "sis", "sister"),
                listOf("বউ", "স্ত্রী", "wife", "bou")
            )
            val list = mutableListOf(qClean)
            for (g in groups) {
                if (g.any { it == qClean || qClean.contains(it) }) {
                    list.addAll(g)
                }
            }
            return list.distinct()
        }

        @JavascriptInterface
        fun findPhoneByName(query: String): String {
            if (query.isBlank()) return ""
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return ""
            }
            val cleaned = cleanContactQuery(query)
            if (cleaned.isEmpty()) return ""
            val qVariants = expandContactAliases(cleaned)
            val qPhonetics = qVariants.map { banglaPhonetic(it) }.filter { it.length >= 2 }
            var bestNumber = ""
            var bestScore = 0
            try {
                contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    ),
                    null, null, null
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = (cursor.getString(0) ?: "").trim()
                        val num = (cursor.getString(1) ?: "").replace(Regex("[^+\\d]"), "")
                        if (name.isEmpty() || num.length < 7) continue
                        val nameLower = name.lowercase()
                        val namePhonetic = banglaPhonetic(nameLower)
                        var score = 0
                        for (qv in qVariants) {
                            if (nameLower == qv) score = maxOf(score, 100)
                            else if (nameLower.contains(qv) || qv.contains(nameLower)) score = maxOf(score, 75)
                        }
                        if (score < 75 && namePhonetic.length >= 2) {
                            for (qp in qPhonetics) {
                                if (namePhonetic == qp) score = maxOf(score, 68)
                                else if (namePhonetic.contains(qp) || qp.contains(namePhonetic)) score = maxOf(score, 52)
                            }
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestNumber = num
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return if (bestScore >= 52) bestNumber else ""
        }

        @JavascriptInterface
        fun listContactsJson(limit: Int): String {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return "[]"
            }
            val arr = JSONArray()
            val seen = HashSet<String>()
            val safeLimit = limit.coerceIn(1, 150)
            try {
                contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    ),
                    null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
                )?.use { cursor ->
                    while (cursor.moveToNext() && arr.length() < safeLimit) {
                        val name = (cursor.getString(0) ?: "").trim()
                        val num = (cursor.getString(1) ?: "").replace(Regex("[^+\\d]"), "")
                        if (name.isNotEmpty() && num.length >= 7 && seen.add("$name::$num")) {
                            arr.put(JSONObject().apply {
                                put("name", name)
                                put("phone", num)
                            })
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return arr.toString()
        }
    }

    inner class CallBridge {
        @JavascriptInterface
        fun answerCall(): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
                ) {
                    val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                    @Suppress("DEPRECATION")
                    tm.acceptRingingCall()
                    true
                } else {
                    false
                }
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun rejectCall(): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
                ) {
                    val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                    @Suppress("DEPRECATION")
                    tm.endCall()
                } else {
                    false
                }
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun rejectAndSendBusySms(phoneNumber: String, messageText: String): Boolean {
            val ended = rejectCall()
            val cleanNumber = phoneNumber.replace(Regex("[^+\\d]"), "")
            val msg = messageText.trim().ifEmpty { "আমি এখন ব্যস্ত আছি স্যার, একটু পর কল করছি।" }
            if (cleanNumber.isNotEmpty() &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
            ) {
                try {
                    val smsManager: SmsManager? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        getSystemService(SmsManager::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        SmsManager.getDefault()
                    }
                    if (smsManager != null) {
                        val parts = smsManager.divideMessage(msg)
                        smsManager.sendMultipartTextMessage(cleanNumber, null, parts, null, null)
                        return true
                    }
                } catch (_: Exception) {
                }
            }
            if (cleanNumber.isNotEmpty()) {
                runOnUiThread {
                    try {
                        startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$cleanNumber")).apply {
                            putExtra("sms_body", msg)
                        })
                    } catch (_: Exception) {
                    }
                }
            }
            return ended
        }
    }

    inner class AudioBridge {
        @JavascriptInterface
        fun setBluetoothSco(enabled: Boolean) {
            runOnUiThread {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                try {
                    if (enabled) {
                        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            val btDev = audioManager.availableCommunicationDevices.firstOrNull {
                                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                            }
                            if (btDev != null) {
                                audioManager.setCommunicationDevice(btDev)
                            }
                        } else {
                            @Suppress("DEPRECATION")
                            audioManager.startBluetoothSco()
                            @Suppress("DEPRECATION")
                            audioManager.isBluetoothScoOn = true
                        }
                    } else {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                            @Suppress("DEPRECATION")
                            audioManager.isBluetoothScoOn = false
                            @Suppress("DEPRECATION")
                            audioManager.stopBluetoothSco()
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun setAudioMode(mode: String) {
            runOnUiThread {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                if (mode == "bluetooth") {
                    setBluetoothSco(true)
                } else if (mode == "earpiece") {
                    setBluetoothSco(false)
                    audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val earpiece = audioManager.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                        }
                        if (earpiece != null) {
                            audioManager.setCommunicationDevice(earpiece)
                        } else {
                            audioManager.clearCommunicationDevice()
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        audioManager.isSpeakerphoneOn = false
                    }
                } else if (mode == "loudspeaker") {
                    setBluetoothSco(false)
                    // Use full-power media loudspeaker (MODE_NORMAL + built-in speaker if BT headset connected) so Loudspeaker isn't throttled by call-AEC volume caps
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val hasExternalOutput = audioManager.availableCommunicationDevices.any {
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        }
                        if (hasExternalOutput) {
                            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                            val speaker = audioManager.availableCommunicationDevices.firstOrNull {
                                it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                            }
                            if (speaker != null) {
                                audioManager.setCommunicationDevice(speaker)
                            }
                        } else {
                            audioManager.clearCommunicationDevice()
                            audioManager.mode = AudioManager.MODE_NORMAL
                        }
                    } else {
                        audioManager.mode = AudioManager.MODE_NORMAL
                        @Suppress("DEPRECATION")
                        audioManager.isSpeakerphoneOn = true
                    }
                } else {
                    // Instant switch back to clean normal mode
                    setBluetoothSco(false)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        audioManager.clearCommunicationDevice()
                    } else {
                        @Suppress("DEPRECATION")
                        audioManager.isSpeakerphoneOn = false
                    }
                    audioManager.mode = AudioManager.MODE_NORMAL
                }
            }
        }

        @JavascriptInterface
        fun setSpeakerphone(enabled: Boolean) {
            setAudioMode(if (enabled) "loudspeaker" else "earpiece")
        }
    }

    inner class ActionBridge {
        private fun bnToEnDigits(raw: String): String {
            val map = mapOf('০' to '0', '১' to '1', '২' to '2', '৩' to '3', '৪' to '4', '৫' to '5', '৬' to '6', '৭' to '7', '৮' to '8', '৯' to '9')
            return raw.map { map[it] ?: it }.joinToString("")
        }

        private fun normalizeBdDigits(raw: String): String {
            val en = bnToEnDigits(raw)
            val phoneMatch = Regex("(\\+?\\d[\\d\\s\\-()]{6,18}\\d)").find(en) ?: return ""
            var digits = phoneMatch.groupValues[1].replace(Regex("[^\\d]"), "")
            if (digits.startsWith("00")) digits = digits.substring(2)
            if (digits.startsWith("01") && digits.length == 11) {
                digits = "88$digits"
            }
            return digits
        }

        private fun resolveKnownPackage(appQuery: String): String? {
            val lower = appQuery.lowercase()
            return when {
                lower.contains("whatsapp") || lower.contains("হোয়াটসঅ্যাপ") -> "com.whatsapp"
                lower.contains("youtube") || lower.contains("ইউটিউব") -> "com.google.android.youtube"
                lower.contains("facebook") || lower.contains("ফেসবুক") -> "com.facebook.katana"
                lower.contains("messenger") || lower.contains("মেসেঞ্জার") -> "com.facebook.orca"
                lower.contains("instagram") || lower.contains("ইনস্টাগ্রাম") -> "com.instagram.android"
                lower.contains("map") || lower.contains("ম্যাপ") -> "com.google.android.apps.maps"
                lower.contains("gmail") || lower.contains("mail") || lower.contains("জিমেইল") -> "com.google.android.gm"
                lower.contains("spotify") || lower.contains("স্পটিফাই") -> "com.spotify.music"
                lower.contains("telegram") || lower.contains("টেলিগ্রাম") -> "org.telegram.messenger"
                lower.contains("play store") || lower.contains("প্লে স্টোর") -> "com.android.vending"
                lower.contains("chrome") || lower.contains("ক্রোম") -> "com.android.chrome"
                lower.contains("gallery") || lower.contains("গ্যালারি") || lower.contains("photos") -> "com.google.android.apps.photos"
                else -> null
            }
        }

        @JavascriptInterface
        fun executeAction(
            actionType: String,
            title: String,
            payloadText: String,
            scheduledTime: String
        ): String {
            runOnUiThread {
                try {
                    when (actionType) {
                        "whatsapp" -> {
                            val rawDigits = normalizeBdDigits(scheduledTime)
                                .ifEmpty { normalizeBdDigits("$title $payloadText") }
                            val digits = rawDigits.ifEmpty {
                                normalizeBdDigits(ContactsBridge().findPhoneByName(scheduledTime.ifEmpty { title }))
                            }
                            val msg = payloadText.ifEmpty { title }.trim()
                            CompanionWhatsAppAccessibilityService.armAutoSend()
                            if (digits.isNotEmpty()) {
                                val waUri = Uri.parse("https://wa.me/$digits?text=" + Uri.encode(msg))
                                val intent = Intent(Intent.ACTION_VIEW, waUri).apply {
                                    setPackage("com.whatsapp")
                                }
                                try {
                                    startActivity(intent)
                                } catch (_: Exception) {
                                    startActivity(Intent(Intent.ACTION_VIEW, waUri))
                                }
                            } else {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, msg)
                                    setPackage("com.whatsapp")
                                }
                                try {
                                    startActivity(sendIntent)
                                } catch (_: Exception) {
                                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, msg)
                                    }, "WhatsApp"))
                                }
                            }
                        }
                        "call_phone" -> {
                            val rawDigits = normalizeBdDigits(scheduledTime)
                                .ifEmpty { normalizeBdDigits("$title $payloadText") }
                            val digits = rawDigits.ifEmpty {
                                normalizeBdDigits(ContactsBridge().findPhoneByName(scheduledTime.ifEmpty { title }))
                            }
                            val uri = if (digits.isNotEmpty()) Uri.parse("tel:+$digits") else Uri.parse("tel:")
                            try {
                                val canDirectCall = digits.isNotEmpty() &&
                                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                                val action = if (canDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
                                startActivity(Intent(action, uri))
                            } catch (_: Exception) {
                                try {
                                    startActivity(Intent(Intent.ACTION_DIAL, uri))
                                } catch (_: Exception) {
                                    Toast.makeText(this@MainActivity, "এই ডিভাইসে ফোন ডায়ালার পাওয়া যায়নি", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        "send_sms" -> {
                            val rawDigits = normalizeBdDigits(scheduledTime)
                                .ifEmpty { normalizeBdDigits("$title $payloadText") }
                            val digits = rawDigits.ifEmpty {
                                normalizeBdDigits(ContactsBridge().findPhoneByName(scheduledTime.ifEmpty { title }))
                            }
                            val msg = payloadText.ifEmpty { title }.trim()
                            try {
                                if (digits.isNotEmpty()) {
                                    val smsIntent = Intent(Intent.ACTION_SENDTO).apply {
                                        data = Uri.parse("smsto:+$digits")
                                        putExtra("sms_body", msg)
                                    }
                                    startActivity(smsIntent)
                                } else {
                                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                        type = "vnd.android-dir/mms-sms"
                                        putExtra("sms_body", msg)
                                    }
                                    startActivity(viewIntent)
                                }
                            } catch (_: Exception) {
                                val fallback = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, msg)
                                }
                                startActivity(Intent.createChooser(fallback, "SMS পাঠাও"))
                            }
                        }
                        "open_app" -> {
                            val query = payloadText.ifEmpty { title }.trim()
                            val lower = query.lowercase()
                            if (lower.contains("wifi") || lower.contains("wi-fi") || lower.contains("ওয়াইফাই") || lower.contains("ওয়াইফাই")) {
                                startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                            } else if (lower.contains("bluetooth") || lower.contains("ব্লুটুথ")) {
                                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                            } else if (lower.contains("hotspot") || lower.contains("হটস্পট") || lower.contains("mobile data") || lower.contains("নেটওয়ার্ক")) {
                                startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                            } else if (lower.contains("display") || lower.contains("brightness") || lower.contains("ডিসপ্লে")) {
                                startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS))
                            } else if (lower.contains("sound") || lower.contains("volume") || lower.contains("সাউন্ড")) {
                                startActivity(Intent(Settings.ACTION_SOUND_SETTINGS))
                            } else if (lower.contains("battery") || lower.contains("ব্যাটারি")) {
                                startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
                            } else if (lower.contains("location") || lower.contains("gps") || lower.contains("জিপিএস")) {
                                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                            } else if (lower.contains("setting") || lower.contains("সেটিং")) {
                                startActivity(Intent(Settings.ACTION_SETTINGS))
                            } else if (lower.contains("camera") || lower.contains("ক্যামেরা")) {
                                startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
                            } else if (lower.contains("dialer") || lower.contains("ডায়ালার") || lower.contains("phone app")) {
                                startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:")))
                            } else if (lower.contains("contact") || lower.contains("কন্টাক্ট")) {
                                startActivity(Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI))
                            } else if (lower.contains("clock") || lower.contains("ঘড়ি") || lower.contains("ঘড়ি")) {
                                startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS))
                            } else if (lower.contains("calculator") || lower.contains("ক্যালকুলেটর")) {
                                startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR))
                            } else if (lower.contains("calendar") || lower.contains("ক্যালেন্ডার")) {
                                startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR))
                            } else if (lower.contains("youtube") || lower.contains("ইউটিউব")) {
                                val cleanQ = query.replace(Regex("youtube|ইউটিউব|খোলো|চালাও|দেখাও|:", RegexOption.IGNORE_CASE), " ").trim()
                                val ytUrl = if (cleanQ.length >= 2) {
                                    "https://m.youtube.com/results?search_query=" + Uri.encode(cleanQ)
                                } else {
                                    "https://m.youtube.com/"
                                }
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ytUrl)))
                            } else if (lower.contains("map") || lower.contains("ম্যাপ")) {
                                val cleanQ = query.replace(Regex("google|maps?|ম্যাপ|দেখাও|খোলো|:", RegexOption.IGNORE_CASE), " ").trim()
                                val geoUri = if (cleanQ.length >= 2) Uri.parse("geo:0,0?q=" + Uri.encode(cleanQ)) else Uri.parse("https://maps.google.com/")
                                startActivity(Intent(Intent.ACTION_VIEW, geoUri))
                            } else {
                                val pkg = resolveKnownPackage(query)
                                val launch = if (pkg != null) packageManager.getLaunchIntentForPackage(pkg) else null
                                if (launch != null) {
                                    startActivity(launch)
                                } else {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))
                                }
                            }
                        }
                        "alarm" -> {
                            val combinedBn = bnToEnDigits("$scheduledTime $title").lowercase()
                            val match = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?", RegexOption.IGNORE_CASE)
                                .find(combinedBn)
                            var hour = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 7
                            var minute = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                            if (minute == 0 && (combinedBn.contains("সাড়ে") || combinedBn.contains("সাড়ে") || combinedBn.contains("half"))) {
                                minute = 30
                            }
                            val mer = match?.groupValues?.getOrNull(3)?.lowercase() ?: ""
                            if ((mer == "pm" || combinedBn.contains("বিকাল") || combinedBn.contains("বিকেল") || combinedBn.contains("সন্ধ্যা") || combinedBn.contains("রাত")) && hour in 1..11) {
                                hour += 12
                            }
                            if ((mer == "am" || combinedBn.contains("সকাল") || combinedBn.contains("ভোর")) && hour == 12) {
                                hour = 0
                            }
                            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                                putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                                putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                                putExtra(AlarmClock.EXTRA_MESSAGE, title)
                                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                            }
                            startActivity(intent)
                        }
                        "timer" -> {
                            val combinedBn = bnToEnDigits("$scheduledTime $title").lowercase()
                            val numVal = Regex("(\\d+)").find(combinedBn)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                            val totalSecs = when {
                                combinedBn.contains("sec") || combinedBn.contains("সেকেন্ড") -> numVal
                                combinedBn.contains("hour") || combinedBn.contains("hr") || combinedBn.contains("ঘণ্টা") || combinedBn.contains("ঘন্টা") -> numVal * 3600
                                else -> numVal * 60
                            }
                            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                                putExtra(AlarmClock.EXTRA_LENGTH, totalSecs.coerceAtLeast(10))
                                putExtra(AlarmClock.EXTRA_MESSAGE, title)
                                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                            }
                            startActivity(intent)
                        }
                        "reminder" -> {
                            val intent = Intent(Intent.ACTION_INSERT).apply {
                                data = CalendarContract.Events.CONTENT_URI
                                putExtra(CalendarContract.Events.TITLE, title)
                                putExtra(CalendarContract.Events.DESCRIPTION, payloadText)
                            }
                            startActivity(intent)
                        }
                        "message_draft" -> {
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, title)
                                putExtra(Intent.EXTRA_TEXT, payloadText.ifEmpty { title })
                            }
                            startActivity(Intent.createChooser(intent, title))
                        }
                        "open_url" -> {
                            val raw = payloadText.ifEmpty { title }.trim()
                            val url = if (raw.startsWith("http://") || raw.startsWith("https://") || raw.startsWith("geo:")) {
                                raw
                            } else {
                                "https://www.google.com/search?q=" + Uri.encode(raw)
                            }
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                        else -> {
                            Toast.makeText(this@MainActivity, "Companion Action: $title", Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Action queued: $title", Toast.LENGTH_SHORT).show()
                }
            }
            return "ইনস্টল করা অ্যাপে অটোমেটিক চালানো হয়েছে: $title"
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val results = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        filePathCallback?.onReceiveValue(results)
        filePathCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNeededPermissions()
        if (isAssistantLaunchIntent(intent)) {
            pendingAssistantInvoke = true
        }
        ContextCompat.registerReceiver(
            this,
            deviceEventReceiver,
            IntentFilter("com.amarcompanion.DEVICE_EVENT"),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this,
            bgVoiceReceiver,
            IntentFilter("com.amarcompanion.BG_VOICE_CHANGED"),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.cacheMode = if (isDeviceOnline()) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = true
            // Remove WebView "; wv" token so Google Sign-In OAuth succeeds smoothly
            settings.userAgentString = settings.userAgentString.replace("; wv)", ")").replace(" wv", "")

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(AudioBridge(), "AndroidAudioBridge")
            addJavascriptInterface(ActionBridge(), "AndroidActionBridge")
            addJavascriptInterface(NotificationBridge(), "AndroidNotificationBridge")
            addJavascriptInterface(CallBridge(), "AndroidCallBridge")
            addJavascriptInterface(ContactsBridge(), "AndroidContactsBridge")

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase() ?: ""
                    val host = uri.host?.lowercase() ?: ""
                    if (scheme == "tel" || scheme == "sms" || scheme == "smsto" || scheme == "whatsapp" || scheme == "mailto") {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, uri))
                        } catch (_: Exception) {
                        }
                        return true
                    }
                    if (scheme == "intent") {
                        try {
                            val intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
                            startActivity(intent)
                        } catch (_: Exception) {
                        }
                        return true
                    }
                    if (host == "wa.me" || host == "api.whatsapp.com") {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, uri))
                        } catch (_: Exception) {
                        }
                        return true
                    }
                    val appHost = Uri.parse(BuildConfig.COMPANION_URL).host ?: ""
                    if (
                        host == appHost ||
                        host.endsWith("firebaseapp.com") ||
                        host.endsWith("google.com") ||
                        host.endsWith("googleusercontent.com") ||
                        host.endsWith("gstatic.com")
                    ) {
                        return false
                    }
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) {
                    }
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    webPageReady = true
                    if (pendingAssistantInvoke) {
                        pendingAssistantInvoke = false
                        view?.postDelayed({ dispatchAssistantInvoke() }, 450L)
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean {
                    val popupDialog = Dialog(this@MainActivity, android.R.style.Theme_DeviceDefault_NoActionBar)
                    val popupWebView = WebView(this@MainActivity).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.userAgentString = settings.userAgentString.replace("; wv)", ")").replace(" wv", "")
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {}
                        webChromeClient = object : WebChromeClient() {
                            override fun onCloseWindow(window: WebView?) {
                                popupDialog.dismiss()
                            }
                        }
                    }
                    popupDialog.setContentView(
                        popupWebView,
                        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    )
                    popupDialog.show()
                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                    transport?.webView = popupWebView
                    resultMsg?.sendToTarget()
                    return true
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    runOnUiThread { request?.let { it.grant(it.resources) } }
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    callback?.invoke(origin, true, false)
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    val intent = fileChooserParams?.createIntent() ?: return false
                    fileChooserLauncher.launch(intent)
                    return true
                }
            }
        }

        setContentView(webView)
        webView.loadUrl(BuildConfig.COMPANION_URL)

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread {
                    webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
                    webView.evaluateJavascript("window.dispatchEvent(new Event('online'))", null)
                }
            }

            override fun onLost(network: Network) {
                runOnUiThread {
                    webView.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                    webView.evaluateJavascript("window.dispatchEvent(new Event('offline'))", null)
                }
            }
        }
        networkCallback = cb
        cm.registerDefaultNetworkCallback(cb)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else if (CompanionBackgroundVoiceService.isRunning) {
                    moveTaskToBack(true)
                } else {
                    finish()
                }
            }
        })
    }

    override fun onPause() {
        super.onPause()
        if (CompanionBackgroundVoiceService.isRunning && ::webView.isInitialized) {
            // Keep WebView JS & WebRTC/WebAudio microphone active while background voice service runs
            webView.onResume()
            webView.resumeTimers()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isAssistantLaunchIntent(intent)) {
            dispatchAssistantInvoke()
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(deviceEventReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(bgVoiceReceiver)
        } catch (_: Exception) {
        }
        networkCallback?.let { cb ->
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        try {
            nativeTts?.stop()
            nativeTts?.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        val needed = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }
}
