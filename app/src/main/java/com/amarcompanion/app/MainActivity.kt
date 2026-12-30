package com.amarcompanion.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorTitleText: TextView
    private lateinit var errorDetailText: TextView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var nativeTts: TextToSpeech? = null
    @Volatile private var nativeTtsReady: Boolean = false
    @Volatile private var pendingTtsText: String? = null
    @Volatile private var pendingAssistantInvoke: Boolean = false
    private var webPageReady: Boolean = false
    private var currentFrameFailed: Boolean = false

    private fun getActiveCompanionUrl(): String {
        val saved = getSharedPreferences("amar_prefs", Context.MODE_PRIVATE)
            .getString("custom_companion_url", "")?.trim() ?: ""
        if (isValidHttpUrl(saved)) {
            return saved
        }
        return BuildConfig.COMPANION_URL
    }

    private fun isValidHttpUrl(raw: String): Boolean {
        return try {
            val uri = Uri.parse(raw.trim())
            val scheme = uri.scheme?.lowercase() ?: ""
            (scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    private fun isAllowedInAppHost(rawHost: String): Boolean {
        val host = rawHost.lowercase()
        val appHost = (Uri.parse(getActiveCompanionUrl()).host ?: "").lowercase()
        val buildHost = (Uri.parse(BuildConfig.COMPANION_URL).host ?: "").lowercase()
        return host == appHost ||
            host == buildHost ||
            host == "firebaseapp.com" || host.endsWith(".firebaseapp.com") ||
            host == "web.app" || host.endsWith(".web.app") ||
            host == "run.app" || host.endsWith(".run.app") ||
            host == "google.com" || host.endsWith(".google.com") ||
            host == "googleapis.com" || host.endsWith(".googleapis.com") ||
            host == "firebaseio.com" || host.endsWith(".firebaseio.com") ||
            host == "googleusercontent.com" || host.endsWith(".googleusercontent.com") ||
            host == "gstatic.com" || host.endsWith(".gstatic.com")
    }

    private fun showErrorOverlay(title: String, detail: String) {
        runOnUiThread {
            currentFrameFailed = true
            if (::progressBar.isInitialized) progressBar.visibility = View.GONE
            if (::errorTitleText.isInitialized) errorTitleText.text = title
            if (::errorDetailText.isInitialized) errorDetailText.text = detail
            if (::errorOverlay.isInitialized) errorOverlay.visibility = View.VISIBLE
        }
    }

    private fun hideErrorOverlay() {
        runOnUiThread {
            currentFrameFailed = false
            if (::errorOverlay.isInitialized) errorOverlay.visibility = View.GONE
        }
    }

    private fun showChangeServerUrlDialog() {
        runOnUiThread {
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                hint = "https://your-published-app.run.app"
                setText(getActiveCompanionUrl())
                setSingleLine(true)
            }
            val wrap = FrameLayout(this).apply {
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
            }
            AlertDialog.Builder(this)
                .setTitle("অ্যাপ সার্ভার URL সেট করুন")
                .setMessage("আপনার পাবলিশ করা লাইভ অ্যাপের https:// লিংক দিন (ডিফল্ট 404 হলে এটি ঠিক করবে):")
                .setView(wrap)
                .setPositiveButton("সেভ ও লোড") { _, _ ->
                    val candidate = input.text.toString().trim().trimEnd('/')
                    if (isValidHttpUrl(candidate)) {
                        getSharedPreferences("amar_prefs", Context.MODE_PRIVATE)
                            .edit()
                            .putString("custom_companion_url", candidate)
                            .apply()
                        hideErrorOverlay()
                        webView.loadUrl(candidate)
                    } else {
                        Toast.makeText(this, "সঠিক https:// URL দিন", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNeutralButton("ডিফল্ট") { _, _ ->
                    getSharedPreferences("amar_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .remove("custom_companion_url")
                        .apply()
                    hideErrorOverlay()
                    webView.loadUrl(BuildConfig.COMPANION_URL)
                }
                .setNegativeButton("বাতিল", null)
                .show()
        }
    }

    private val bgVoiceFocusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != "com.amarcompanion.BG_VOICE_FOCUS") return
            val paused = intent.getBooleanExtra("paused", false)
            val reason = (intent.getStringExtra("reason") ?: "audio_focus")
                .replace("\\", "")
                .replace("'", "")
            runOnUiThread {
                if (::webView.isInitialized) {
                    webView.evaluateJavascript(
                        "window.dispatchEvent(new CustomEvent('amar-voice-focus', { detail: { paused: $paused, reason: '$reason' } }))",
                        null
                    )
                }
            }
        }
    }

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

        @JavascriptInterface
        fun hasPhonePermissions(): Boolean {
            val required = listOf(
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.SEND_SMS
            )
            return required.all {
                ContextCompat.checkSelfPermission(this@MainActivity, it) == PackageManager.PERMISSION_GRANTED
            }
        }

        @JavascriptInterface
        fun requestPhonePermissions(): Boolean {
            runOnUiThread { requestExtendedPhonePermissions() }
            return true
        }

        @JavascriptInterface
        fun openAppDetailsSettings(): Boolean {
            return try {
                runOnUiThread {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun getServerUrl(): String {
            return getActiveCompanionUrl()
        }

        @JavascriptInterface
        fun setServerUrl(rawUrl: String): Boolean {
            val clean = rawUrl.trim().trimEnd('/')
            if (!isValidHttpUrl(clean)) return false
            getSharedPreferences("amar_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("custom_companion_url", clean)
                .apply()
            runOnUiThread {
                hideErrorOverlay()
                webView.loadUrl(clean)
            }
            return true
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

        private fun normText(raw: String): String {
            return raw.lowercase()
                .replace("য়", "য়")
                .replace("ড়", "ড়")
                .replace("ঢ়", "ঢ়")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        private fun cleanAppQuery(raw: String): String {
            return normText(raw)
                .replace(Regex("^(?:app|অ্যাপ|open|launch|start)[:\\-\\s]+"), "")
                .replace(Regex("(?:\\bopen\\b|\\blaunch\\b|\\bstart\\b|\\bapp\\b|\\bplease\\b|\\bkholo\\b|\\bkhulo\\b|\\bkoro\\b|\\bdao\\b|\\bjao\\b|খোলো|খুলে দাও|খুলে|চালু করো|চালু|চালাও|অ্যাপটি|অ্যাপটা|অ্যাপ|ওপেন করো|ওপেন|যাও)"), " ")
                .replace(Regex("[^a-z0-9\\u0980-\\u09ff\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        private fun isWhatsAppBusinessQuery(raw: String): Boolean {
            val n = normText(raw)
            if (n.contains("whatsapp business") || n.contains("business whatsapp") || n.contains("wa business") || n.contains("wbusiness")) return true
            if (Regex("\\bw4b\\b").containsMatchIn(n)) return true
            if ((n.contains("whatsapp") || n.contains("হোয়াটসঅ্যাপ")) && (n.contains("business") || n.contains("বিজনেস"))) return true
            if (n.contains("হোয়াটসঅ্যাপ বিজনেস") || n.contains("বিজনেস হোয়াটসঅ্যাপ")) return true
            return false
        }

        private fun resolveKnownPackageCandidates(appQuery: String): List<String> {
            val lower = normText(appQuery)
            return when {
                // Specific variants MUST come before generic names
                isWhatsAppBusinessQuery(lower) -> listOf("com.whatsapp.w4b")
                lower.contains("whatsapp") || lower.contains("হোয়াটসঅ্যাপ") || lower.contains("হোয়াটসঅ্যাপ") -> listOf("com.whatsapp", "com.whatsapp.w4b")
                (lower.contains("facebook") || lower.contains("ফেসবুক") || lower.contains("fb")) && (lower.contains("lite") || lower.contains("লাইট")) -> listOf("com.facebook.lite")
                lower.contains("messenger") || lower.contains("মেসেঞ্জার") -> listOf("com.facebook.orca", "com.facebook.mlite")
                lower.contains("facebook") || lower.contains("ফেসবুক") -> listOf("com.facebook.katana", "com.facebook.lite")
                lower.contains("youtube music") || lower.contains("ইউটিউব মিউজিক") -> listOf("com.google.android.apps.youtube.music")
                lower.contains("youtube") || lower.contains("ইউটিউব") -> listOf("com.google.android.youtube")
                lower.contains("instagram") || lower.contains("ইনস্টাগ্রাম") -> listOf("com.instagram.android", "com.instagram.lite")
                lower.contains("tiktok") || lower.contains("টিকটক") -> listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go")
                lower.contains("imo") || lower.contains("ইমো") -> listOf("com.imo.android.imoim", "com.imo.android.imoimbeta", "com.imo.android.imoimlite")
                lower.contains("bkash") || lower.contains("বিকাশ") -> listOf("com.bKash.customerapp")
                lower.contains("nagad") || lower.contains("নগদ") -> listOf("com.konasl.nagad")
                lower.contains("rocket") || lower.contains("রকেট") -> listOf("com.dbbl.mbs.apps.main")
                lower.contains("upay") || lower.contains("উপায়") -> listOf("bd.com.upay.customer")
                lower.contains("daraz") || lower.contains("দারাজ") -> listOf("com.daraz.android")
                lower.contains("pathao") || lower.contains("পাঠাও") -> listOf("com.pathao.user")
                lower.contains("uber") || lower.contains("উবার") -> listOf("com.ubercab")
                lower.contains("foodpanda") || lower.contains("ফুডপান্ডা") -> listOf("com.global.foodpanda.android")
                lower.contains("telegram") || lower.contains("টেলিগ্রাম") -> listOf("org.telegram.messenger", "org.telegram.plus")
                lower.contains("map") || lower.contains("ম্যাপ") -> listOf("com.google.android.apps.maps")
                lower.contains("gmail") || lower.contains("জিমেইল") -> listOf("com.google.android.gm")
                lower.contains("spotify") || lower.contains("স্পটিফাই") -> listOf("com.spotify.music", "com.spotify.lite")
                lower.contains("play store") || lower.contains("প্লে স্টোর") -> listOf("com.android.vending")
                lower.contains("chrome") || lower.contains("ক্রোম") -> listOf("com.android.chrome")
                lower.contains("gallery") || lower.contains("গ্যালারি") || lower.contains("photos") -> listOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery")
                lower.contains("file") || lower.contains("ফাইল") -> listOf("com.google.android.apps.nbu.files", "com.sec.android.app.myfiles", "com.mi.android.globalFileexplorer")
                lower.contains("twitter") || Regex("\\bx\\b").containsMatchIn(lower) -> listOf("com.twitter.android")
                lower.contains("snapchat") || lower.contains("স্ন্যাপচ্যাট") -> listOf("com.snapchat.android")
                lower.contains("linkedin") -> listOf("com.linkedin.android")
                lower.contains("zoom") || lower.contains("জুম") -> listOf("us.zoom.videomeetings")
                lower.contains("google meet") || lower.contains("গুগল মিট") -> listOf("com.google.android.apps.tachyon")
                lower.contains("drive") || lower.contains("ড্রাইভ") -> listOf("com.google.android.apps.docs")
                lower.contains("capcut") || lower.contains("ক্যাপকাট") -> listOf("com.lemon.lvoverseas")
                lower.contains("canva") || lower.contains("ক্যানভা") -> listOf("com.canva.editor")
                lower.contains("chatgpt") -> listOf("com.openai.chatgpt")
                lower.contains("message") || lower.contains("sms app") -> listOf("com.google.android.apps.messaging")
                else -> emptyList()
            }
        }

        private fun findInstalledLaunchIntent(appQuery: String): Pair<String, Intent>? {
            val pm = packageManager
            // 1. Check known package candidates first
            val candidates = resolveKnownPackageCandidates(appQuery)
            for (pkg in candidates) {
                val launch = try { pm.getLaunchIntentForPackage(pkg) } catch (_: Exception) { null }
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    return Pair(pkg, launch)
                }
            }

            // 2. Dynamic label match across ALL installed launcher apps (Android 11+ enabled via <queries> MAIN/LAUNCHER)
            val cleaned = cleanAppQuery(appQuery)
            if (cleaned.length < 2) return null
            val queryTokens = cleaned.split(" ").filter { it.length >= 2 }

            return try {
                val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val resolveInfos = pm.queryIntentActivities(mainIntent, 0)
                var bestScore = 0
                var bestPkg = ""
                var bestClass = ""
                for (info in resolveInfos) {
                    val ai = info.activityInfo ?: continue
                    val pkg = ai.packageName ?: continue
                    if (pkg == packageName) continue
                    val label = normText(info.loadLabel(pm)?.toString() ?: "")
                    if (label.isEmpty()) continue
                    val score = when {
                        label == cleaned -> 100
                        label.startsWith(cleaned) -> 85
                        label.contains(cleaned) -> 70
                        queryTokens.size >= 2 && queryTokens.all { label.contains(it) } -> 65
                        cleaned.length >= 4 && label.length >= 4 && cleaned.contains(label) -> 45
                        else -> 0
                    }
                    if (score > bestScore) {
                        bestScore = score
                        bestPkg = pkg
                        bestClass = ai.name
                    }
                }
                if (bestScore >= 45 && bestPkg.isNotEmpty() && bestClass.isNotEmpty()) {
                    val launch = pm.getLaunchIntentForPackage(bestPkg) ?: Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_LAUNCHER)
                        setClassName(bestPkg, bestClass)
                    }
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    Pair(bestPkg, launch)
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun isPackageInstalled(pkg: String): Boolean {
            return try {
                packageManager.getLaunchIntentForPackage(pkg) != null
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun executeAction(
            actionType: String,
            title: String,
            payloadText: String,
            scheduledTime: String
        ): String {
            var syncStatus = "ইনস্টল করা অ্যাপে অটোমেটিক চালানো হয়েছে: $title"
            // Pre-check open_app synchronously so JS receives honest status if app is missing
            if (actionType == "open_app") {
                val preQuery = payloadText.ifEmpty { title }.trim()
                val preLower = normText(preQuery)
                val isBuiltInSettingOrApp = listOf(
                    "wifi", "wi-fi", "ওয়াইফাই", "bluetooth", "ব্লুটুথ", "hotspot", "হটস্পট",
                    "mobile data", "নেটওয়ার্ক", "display", "brightness", "ডিসপ্লে", "sound",
                    "volume", "সাউন্ড", "battery", "ব্যাটারি", "location", "gps", "জিপিএস",
                    "setting", "সেটিং", "camera", "ক্যামেরা", "dialer", "ডায়ালার", "phone app",
                    "contact", "কন্টাক্ট", "clock", "ঘড়ি", "calculator", "ক্যালকুলেটর",
                    "calendar", "ক্যালেন্ডার", "youtube", "ইউটিউব", "map", "ম্যাপ", "ফাইল"
                ).any { preLower.contains(it) } || Regex("\\bfile(s|\\s+manager)?\\b").containsMatchIn(preLower)
                if (!isBuiltInSettingOrApp) {
                    val foundPre = findInstalledLaunchIntent(preQuery)
                    if (foundPre == null) {
                        val knownPkg = resolveKnownPackageCandidates(preQuery).firstOrNull()
                        syncStatus = if (knownPkg != null) {
                            "ফোনে '$preQuery' অ্যাপটি ইনস্টল পাওয়া যায়নি — Play Store খোলা হচ্ছে।"
                        } else {
                            "ফোনে '$preQuery' নামের কোনো ইনস্টল করা অ্যাপ পাওয়া যায়নি।"
                        }
                    } else {
                        val foundPkg = foundPre.first
                        syncStatus = "অ্যাপ খোলা হয়েছে: $preQuery ($foundPkg)"
                    }
                }
            }

            runOnUiThread {
                try {
                    when (actionType) {
                        "whatsapp" -> {
                            val combinedMeta = "$title $payloadText"
                            val preferBusiness = isWhatsAppBusinessQuery(combinedMeta)
                            val targetPkgs = if (preferBusiness) {
                                listOf("com.whatsapp.w4b", "com.whatsapp")
                            } else {
                                listOf("com.whatsapp", "com.whatsapp.w4b")
                            }
                            val installedPkg = targetPkgs.firstOrNull { isPackageInstalled(it) }

                            val rawDigits = normalizeBdDigits(scheduledTime)
                                .ifEmpty { normalizeBdDigits(combinedMeta) }
                            val digits = rawDigits.ifEmpty {
                                normalizeBdDigits(ContactsBridge().findPhoneByName(scheduledTime.ifEmpty { title }))
                            }
                            val cleanedMsg = payloadText.ifEmpty { title }.trim()
                            val isJustOpeningApp = digits.isEmpty() && Regex("^(?:open\\s+|খোলো\\s*)?(?:whatsapp(?:\\s+business)?|wa\\s*business|w4b|হো(?:য়|য়)াটসঅ্যাপ(?:\\s+বিজনেস)?)(?:\\s+(?:খোলো|চালু\\s*করো|open|kholo|khulo|app|অ্যাপ))?$", RegexOption.IGNORE_CASE).matches(normText(cleanedMsg))

                            if (isJustOpeningApp) {
                                val openPkg = if (preferBusiness) "com.whatsapp.w4b" else (installedPkg ?: "com.whatsapp")
                                val launch = try { packageManager.getLaunchIntentForPackage(openPkg) } catch (_: Exception) { null }
                                if (launch != null) {
                                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    startActivity(launch)
                                } else {
                                    Toast.makeText(
                                        this@MainActivity,
                                        if (preferBusiness) "ফোনে WhatsApp Business ইনস্টল নেই" else "ফোনে WhatsApp ইনস্টল নেই",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$openPkg")))
                                }
                            } else {
                                CompanionWhatsAppAccessibilityService.armAutoSend()
                                if (digits.isNotEmpty()) {
                                    val waUri = Uri.parse("https://wa.me/$digits?text=" + Uri.encode(cleanedMsg))
                                    val intent = Intent(Intent.ACTION_VIEW, waUri).apply {
                                        if (installedPkg != null) setPackage(installedPkg)
                                    }
                                    try {
                                        startActivity(intent)
                                    } catch (_: Exception) {
                                        startActivity(Intent(Intent.ACTION_VIEW, waUri))
                                    }
                                } else {
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, cleanedMsg)
                                        if (installedPkg != null) setPackage(installedPkg)
                                    }
                                    try {
                                        startActivity(sendIntent)
                                    } catch (_: Exception) {
                                        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, cleanedMsg)
                                        }, if (preferBusiness) "WhatsApp Business" else "WhatsApp"))
                                    }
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
                            val lower = normText(query)
                            if (lower.contains("wifi") || lower.contains("wi-fi") || lower.contains("ওয়াইফাই")) {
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
                            } else if (lower.contains("clock") || lower.contains("ঘড়ি")) {
                                startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS))
                            } else if (lower.contains("calculator") || lower.contains("ক্যালকুলেটর")) {
                                startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR))
                            } else if (lower.contains("calendar") || lower.contains("ক্যালেন্ডার")) {
                                startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR))
                            } else if (lower.contains("youtube") || lower.contains("ইউটিউব")) {
                                val cleanQ = query.replace(Regex("youtube|music|ইউটিউব|মিউজিক|খোলো|চালু করো|চালাও|দেখাও|open|play|:", RegexOption.IGNORE_CASE), " ").trim()
                                if (cleanQ.length >= 2) {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com/results?search_query=" + Uri.encode(cleanQ))))
                                } else {
                                    val ytLaunch = findInstalledLaunchIntent(query)?.second
                                    if (ytLaunch != null) startActivity(ytLaunch)
                                    else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com/")))
                                }
                            } else if (lower.contains("map") || lower.contains("ম্যাপ")) {
                                val cleanQ = query.replace(Regex("google|maps?|ম্যাপ|দেখাও|খোলো|open|:", RegexOption.IGNORE_CASE), " ").trim()
                                if (cleanQ.length >= 2) {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(cleanQ))))
                                } else {
                                    val mapsLaunch = findInstalledLaunchIntent("maps")?.second
                                    if (mapsLaunch != null) startActivity(mapsLaunch)
                                    else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/")))
                                }
                            } else if (lower.contains("gallery") || lower.contains("গ্যালারি") || lower.contains("photos")) {
                                val galLaunch = findInstalledLaunchIntent(query)?.second
                                if (galLaunch != null) {
                                    startActivity(galLaunch)
                                } else {
                                    startActivity(Intent(Intent.ACTION_VIEW).apply { type = "image/*" })
                                }
                            } else if (lower.contains("ফাইল") || Regex("\\bfile(s|\\s+manager)?\\b").containsMatchIn(lower)) {
                                val fileLaunch = findInstalledLaunchIntent(query)?.second
                                if (fileLaunch != null) {
                                    startActivity(fileLaunch)
                                } else {
                                    startActivity(Intent(Intent.ACTION_VIEW).apply { type = "resource/folder" })
                                }
                            } else {
                                val found = findInstalledLaunchIntent(query)
                                if (found != null) {
                                    startActivity(found.second)
                                } else {
                                    val knownPkg = resolveKnownPackageCandidates(query).firstOrNull()
                                    if (knownPkg != null) {
                                        Toast.makeText(this@MainActivity, "ফোনে '$query' অ্যাপটি ইনস্টল পাওয়া যায়নি", Toast.LENGTH_SHORT).show()
                                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$knownPkg")))
                                    } else {
                                        Toast.makeText(this@MainActivity, "ফোনে '$query' অ্যাপটি পাওয়া যায়নি", Toast.LENGTH_SHORT).show()
                                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + Uri.encode(cleanAppQuery(query).ifEmpty { query }))))
                                    }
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
                    Toast.makeText(this@MainActivity, "Action failed: $title", Toast.LENGTH_SHORT).show()
                }
            }
            return syncStatus
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val pending = pendingWebPermissionRequest
        if (pending != null) {
            pendingWebPermissionRequest = null
            val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            runOnUiThread {
                try {
                    if (micGranted) {
                        pending.grant(pending.resources)
                    } else {
                        val nonAudio = pending.resources.filter { it != PermissionRequest.RESOURCE_AUDIO_CAPTURE }.toTypedArray()
                        if (nonAudio.isNotEmpty()) pending.grant(nonAudio) else pending.deny()
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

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
        ContextCompat.registerReceiver(
            this,
            bgVoiceFocusReceiver,
            IntentFilter("com.amarcompanion.BG_VOICE_FOCUS"),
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
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            // Remove WebView "; wv" token so Google Sign-In OAuth succeeds smoothly where permitted
            settings.userAgentString = settings.userAgentString.replace("; wv)", ")").replace(" wv", "")

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(AudioBridge(), "AndroidAudioBridge")
            addJavascriptInterface(ActionBridge(), "AndroidActionBridge")
            addJavascriptInterface(NotificationBridge(), "AndroidNotificationBridge")
            addJavascriptInterface(CallBridge(), "AndroidCallBridge")
            addJavascriptInterface(ContactsBridge(), "AndroidContactsBridge")

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    currentFrameFailed = false
                    if (::progressBar.isInitialized) progressBar.visibility = View.VISIBLE
                }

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
                            val parsedIntent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                                addCategory(Intent.CATEGORY_BROWSABLE)
                                component = null
                                selector = null
                            }
                            try {
                                startActivity(parsedIntent)
                            } catch (_: Exception) {
                                val fallbackUrl = parsedIntent.getStringExtra("browser_fallback_url")
                                if (!fallbackUrl.isNullOrBlank()) {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)))
                                }
                            }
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
                    if (isAllowedInAppHost(host)) {
                        return false
                    }
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) {
                    }
                    return true
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        val failedUrl = request.url?.toString() ?: getActiveCompanionUrl()
                        val errDesc = error?.description?.toString() ?: "Connection failed"
                        showErrorOverlay(
                            "অ্যাপ লোড করা যায়নি",
                            "ইন্টারনেট বা সার্ভার সংযোগে সমস্যা হয়েছে ($errDesc)।\nURL: $failedUrl"
                        )
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    val code = errorResponse?.statusCode ?: 0
                    if (request?.isForMainFrame == true && code >= 400) {
                        val failedUrl = request.url?.toString() ?: getActiveCompanionUrl()
                        val detail = if (code == 404) {
                            "এই URL-এ এখনো অ্যাপ পাবলিশ করা হয়নি (HTTP 404)।\n\nসমাধান: আগে AI Studio থেকে অ্যাপটি Publish করুন, অথবা নিচে 'URL পরিবর্তন করুন' চেপে চালু থাকা https:// লিংক দিন।\n\nURL: $failedUrl"
                        } else {
                            "সার্ভার থেকে ত্রুটি পাওয়া গেছে (HTTP $code)।\nURL: $failedUrl"
                        }
                        showErrorOverlay("সার্ভার এরর (HTTP $code)", detail)
                    }
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    handler?.cancel()
                    showErrorOverlay(
                        "নিরাপদ সংযোগ ব্যর্থ (SSL Error)",
                        "সার্ভারের নিরাপত্তা সার্টিফিকেট যাচাই করা যায়নি। ফোনের তারিখ/সময় ঠিক আছে কিনা দেখুন অথবা সঠিক https:// URL ব্যবহার করুন।"
                    )
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    showErrorOverlay(
                        "অ্যাপ ভিউ রিস্টার্ট প্রয়োজন",
                        "মেমোরির কারণে ওয়েব ভিউ বন্ধ হয়ে গিয়েছিল। আবার চেষ্টা করুন বাটনে চাপ দিন।"
                    )
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (::progressBar.isInitialized) progressBar.visibility = View.GONE
                    val pageTitle = (view?.title ?: "").trim()
                    if (pageTitle.equals("Cookie check", ignoreCase = true)) {
                        showErrorOverlay(
                            "ডেভ প্রিভিউ কুকি ব্লক হয়েছে",
                            "এই APK টি প্রাইভেট ডেভ প্রিভিউ URL (ais-dev) লোড করার চেষ্টা করছে, যেখানে AI Studio লগইন ছাড়া প্রবেশ করা যায় না।\n\nসমাধান: অ্যাপটি পাবলিকভাবে Publish করুন এবং নিচে 'URL পরিবর্তন করুন' চেপে লাইভ https:// URL দিন।\n\nURL: ${url ?: getActiveCompanionUrl()}"
                        )
                        return
                    }
                    if (!currentFrameFailed) {
                        hideErrorOverlay()
                    }
                    webPageReady = true
                    if (pendingAssistantInvoke) {
                        pendingAssistantInvoke = false
                        view?.postDelayed({ dispatchAssistantInvoke() }, 450L)
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    super.onProgressChanged(view, newProgress)
                    if (::progressBar.isInitialized) {
                        progressBar.progress = newProgress
                        progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                    }
                }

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
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        settings.userAgentString = settings.userAgentString.replace("; wv)", ")").replace(" wv", "")
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                v: WebView?,
                                req: WebResourceRequest?
                            ): Boolean {
                                val u = req?.url ?: return false
                                val s = u.scheme?.lowercase() ?: ""
                                if (s == "http" || s == "https") return false
                                return true
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onCloseWindow(window: WebView?) {
                                try {
                                    if (popupDialog.isShowing) popupDialog.dismiss()
                                } catch (_: Exception) {
                                }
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
                    val req = request ?: return
                    runOnUiThread {
                        val wantsAudio = req.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                        val hasMic = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (wantsAudio && !hasMic) {
                            pendingWebPermissionRequest = req
                            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                        } else {
                            try {
                                req.grant(req.resources)
                            } catch (_: Exception) {
                            }
                        }
                    }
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
                    return try {
                        fileChooserLauncher.launch(intent)
                        true
                    } catch (_: Exception) {
                        this@MainActivity.filePathCallback = null
                        false
                    }
                }
            }
        }

        val dp = resources.displayMetrics.density
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }

        errorTitleText = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            text = "অ্যাপ লোড করা যায়নি"
        }
        errorDetailText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#D4D4D8"))
            gravity = Gravity.CENTER
            val padTop = (10 * dp).toInt()
            setPadding(0, padTop, 0, (20 * dp).toInt())
        }

        val retryBtn = Button(this).apply {
            text = "আবার চেষ্টা করুন (Retry)"
            setBackgroundColor(Color.parseColor("#B86B35"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                hideErrorOverlay()
                webView.loadUrl(getActiveCompanionUrl())
            }
        }
        val changeUrlBtn = Button(this).apply {
            text = "URL পরিবর্তন করুন"
            setOnClickListener { showChangeServerUrlDialog() }
        }
        val clearCacheBtn = Button(this).apply {
            text = "ক্যাশ ক্লিয়ার ও রিলোড"
            setOnClickListener {
                webView.clearCache(true)
                hideErrorOverlay()
                webView.loadUrl(getActiveCompanionUrl())
            }
        }
        val openBrowserBtn = Button(this).apply {
            text = "Chrome ব্রাউজারে খুলুন"
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getActiveCompanionUrl())))
                } catch (_: Exception) {
                }
            }
        }

        val btnGap = (10 * dp).toInt()
        errorOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#111215"))
            val sidePad = (24 * dp).toInt()
            setPadding(sidePad, sidePad, sidePad, sidePad)
            visibility = View.GONE
            addView(errorTitleText)
            addView(errorDetailText)
            addView(retryBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = btnGap })
            addView(changeUrlBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = btnGap })
            addView(clearCacheBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = btnGap })
            addView(openBrowserBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#111215"))
            addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(progressBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (3 * dp).toInt(), Gravity.TOP))
            addView(errorOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        // Prevent Android 15 (targetSdk 35) edge-to-edge bars from covering app header/input
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(
                left = sysBars.left,
                top = sysBars.top,
                right = sysBars.right,
                bottom = sysBars.bottom
            )
            insets
        }

        setContentView(rootContainer)
        webView.loadUrl(getActiveCompanionUrl())

        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runOnUiThread {
                        if (::webView.isInitialized) {
                            webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
                            webView.evaluateJavascript("window.dispatchEvent(new Event('online'))", null)
                        }
                    }
                }

                override fun onLost(network: Network) {
                    runOnUiThread {
                        if (::webView.isInitialized) {
                            webView.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                            webView.evaluateJavascript("window.dispatchEvent(new Event('offline'))", null)
                        }
                    }
                }
            }
            networkCallback = cb
            cm.registerDefaultNetworkCallback(cb)
        } catch (_: Exception) {
            // Some OEM Android builds restrict default network callbacks; keep app running safely.
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::webView.isInitialized && webView.canGoBack()) {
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
        try {
            unregisterReceiver(bgVoiceFocusReceiver)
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
        // Request only essential permissions on first launch so Android 13-15 sideloaded APKs don't hit batch blocks
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO
        )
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

    private fun requestExtendedPhonePermissions() {
        val perms = mutableListOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
        }
        val needed = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }
}
