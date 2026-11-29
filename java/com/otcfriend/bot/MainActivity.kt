package com.otcfriend.bot

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class TradingState(
    val trades: Int,
    val wins: Int,
    val losses: Int,
    val baseStake: Double,
    val currentStake: Double,
    val isLocked: Boolean,
    val lockReason: String
)

class RuleEngine(context: Context) {
    private val prefs = context.getSharedPreferences("otc_friend_prefs", Context.MODE_PRIVATE)

    companion object {
        const val MAX_TRADES = 3
        const val MAX_LOSSES = 2
    }

    private fun todayString(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }

    private fun ensureToday() {
        val today = todayString()
        val savedDate = prefs.getString("session_date", "")
        if (savedDate != today) {
            val base = getBaseStake()
            prefs.edit()
                .putString("session_date", today)
                .putInt("trades", 0)
                .putInt("wins", 0)
                .putInt("losses", 0)
                .putFloat("current_stake", base.toFloat())
                .putBoolean("is_locked", false)
                .putString("lock_reason", "")
                .apply()
        }
    }

    fun saveSettings(apiKey: String, model: String, baseStake: Double) {
        val cleanBase = if (baseStake < 1.0) 1.0 else baseStake
        prefs.edit()
            .putString("api_key", apiKey.trim())
            .putString("model", model.trim().ifEmpty { "gemini-3.8-flash" })
            .putFloat("base_stake", cleanBase.toFloat())
            .apply()
        ensureToday()
        if (getState().losses == 0 && getState().trades == 0) {
            prefs.edit().putFloat("current_stake", cleanBase.toFloat()).apply()
        }
    }

    fun getApiKey(): String = prefs.getString("api_key", "") ?: ""
    fun getModel(): String = prefs.getString("model", "gemini-3.8-flash") ?: "gemini-3.8-flash"
    fun getBaseStake(): Double = prefs.getFloat("base_stake", 10f).toDouble()

    fun getState(): TradingState {
        ensureToday()
        return TradingState(
            trades = prefs.getInt("trades", 0),
            wins = prefs.getInt("wins", 0),
            losses = prefs.getInt("losses", 0),
            baseStake = getBaseStake(),
            currentStake = prefs.getFloat("current_stake", getBaseStake().toFloat()).toDouble(),
            isLocked = prefs.getBoolean("is_locked", false),
            lockReason = prefs.getString("lock_reason", "") ?: ""
        )
    }

    fun recordWin(): Pair<TradingState, String> {
        ensureToday()
        val s = getState()
        if (s.isLocked) return s to s.lockReason

        val newTrades = s.trades + 1
        val newWins = s.wins + 1
        val base = s.baseStake
        var locked = false
        var reason = ""
        var voiceMsg = "দারুণ দোস্ত! উইন হইছে। পরেরটার জন্য তৈরি হও!"

        if (newWins >= MAX_TRADES || newTrades >= MAX_TRADES) {
            locked = true
            reason = if (newWins >= MAX_TRADES) {
                "৩টা ট্রেডই প্রফিট! আজকের টার্গেট পূরণ।"
            } else {
                "আজকের ৩টা ট্রেড শেষ! নিয়ম মেনে এখন ক্লোজ কর।"
            }
            voiceMsg = "সাব্বাস দোস্ত! $reason আজকের মতো ট্রেডিং বন্ধ কর!"
        }

        prefs.edit()
            .putInt("trades", newTrades)
            .putInt("wins", newWins)
            .putFloat("current_stake", base.toFloat())
            .putBoolean("is_locked", locked)
            .putString("lock_reason", reason)
            .apply()

        return getState() to voiceMsg
    }

    fun recordLoss(): Pair<TradingState, String> {
        ensureToday()
        val s = getState()
        if (s.isLocked) return s to s.lockReason

        val newTrades = s.trades + 1
        val newLosses = s.losses + 1
        var nextStake = s.currentStake * 2.0
        var locked = false
        var reason = ""
        var voiceMsg: String

        if (newLosses >= MAX_LOSSES) {
            locked = true
            nextStake = s.baseStake
            reason = "আজকে ২টা লস হয়ে গেছে! হার্ড-লক চালু।"
            voiceMsg = "দোস্ত, ২টা লস হইছে! নিয়ম অনুযায়ী আজকের মতো সব বন্ধ। আর একটাও ট্রেড নিবি না!"
        } else if (newTrades >= MAX_TRADES) {
            locked = true
            nextStake = s.baseStake
            reason = "আজকের ৩টা ট্রেড শেষ! আর ট্রেড না।"
            voiceMsg = "দোস্ত, আজকের ৩টা ট্রেড হয়ে গেছে। এখন মার্কেট থেকে বের হয়ে যা!"
        } else {
            val stakeInt = if (nextStake % 1.0 == 0.0) nextStake.toInt().toString() else String.format(Locale.US, "%.1f", nextStake)
            voiceMsg = "কোনো চিন্তা নাই দোস্ত, একটা লস হইছে। পরের ট্রেডে ডাবল, মানে $stakeInt ডলার নিলে রিকভার হবে। একদম কনফার্ম সেটআপ ছাড়া নিস না!"
        }

        prefs.edit()
            .putInt("trades", newTrades)
            .putInt("losses", newLosses)
            .putFloat("current_stake", nextStake.toFloat())
            .putBoolean("is_locked", locked)
            .putString("lock_reason", reason)
            .apply()

        return getState() to voiceMsg
    }

    fun forceResetForDemo() {
        val base = getBaseStake()
        prefs.edit()
            .putString("session_date", todayString())
            .putInt("trades", 0)
            .putInt("wins", 0)
            .putInt("losses", 0)
            .putFloat("current_stake", base.toFloat())
            .putBoolean("is_locked", false)
            .putString("lock_reason", "")
            .apply()
    }
}

object GeminiClient {

    fun analyzeChart(
        apiKey: String,
        model: String,
        imageBase64: String,
        userQuestion: String,
        state: TradingState
    ): String {
        if (apiKey.isBlank()) {
            return "দোস্ত, আগে মূল অ্যাপে গিয়ে তোর Gemini API Key-টা বসা!"
        }

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
            connectTimeout = 15000
            readTimeout = 25000
            doOutput = true
        }

        val systemText = """
            তুমি ব্যবহারকারীর সবচেয়ে কাছের বাংলাভাষী ট্রেডিং বন্ধু ('দোস্ত')। তুমি সবসময় বন্ধুর মতো সহজ বাংলা/বাংলিশে কথা বলো।
            তোমার কাজ হলো স্ক্রিনশটে দেখানো Quotex OTC লাইভ চার্ট বিশ্লেষণ করা:
            1. মার্কেট ট্রেন্ড (Uptrend / Downtrend / Sideways)।
            2. শেষ ক্যান্ডেলগুলোর বডি সাইজ, ওপর-নিচের উইক (Wick Rejection) এবং বায়ার বা সেলার প্রেশার।
            3. সাপোর্ট/রেজিস্ট্যান্স লেভেল ও চার্টে থাকা ইন্ডিকেটর (যদি দেখা যায়)।
            4. মনে রাখবে OTC মার্কেট অ্যালগরিদম দ্বারা নিয়ন্ত্রিত—কোনো ট্রেডই ১০০% নিশ্চিত নয়। তাই চার্ট অস্পষ্ট, ডোজি বা সাইডওয়েজ মনে হলে অবশ্যই সরাসরি নিষেধ করবে ('না দোস্ত, রিস্কি, স্কিপ কর বা অ্যামাউন্ট কমা')।
            5. উত্তর হবে মাত্র ২ থেকে ৪ লাইনের মধ্যে, যাতে ভয়েসে শুনতে সুবিধা হয়। শুরুতে [BUY], [SELL] অথবা [WAIT] ট্যাগ লিখবে।
        """.trimIndent()

        val stakeStr = if (state.currentStake % 1.0 == 0.0) {
            state.currentStake.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", state.currentStake)
        }

        val promptText = """
            আজকের হিসাব: ট্রেড=${state.trades}/3, উইন=${state.wins}, লস=${state.losses}/2। বর্তমান নিয়ম অনুযায়ী পরের ট্রেডের স্টেক: $$stakeStr।
            বন্ধুর প্রশ্ন: $userQuestion
            লাইভ চার্টটি দেখে বন্ধুকে স্পষ্ট ও সৎ পরামর্শ দাও।
        """.trimIndent()

        val genConfig = JSONObject().apply {
            put("maxOutputTokens", 1200)
            if (model.contains("3.8") || model.contains("3.6") || model.contains("4-")) {
                put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
            }
        }

        val body = JSONObject().apply {
            put("system_instruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemText)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", promptText))
                    put(JSONObject().apply {
                        put("inline_data", JSONObject().apply {
                            put("mime_type", "image/jpeg")
                            put("data", imageBase64)
                        })
                    })
                })
            }))
            put("generationConfig", genConfig)
        }

        return try {
            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
            val code = conn.responseCode
            val stream = (if (code in 200..299) conn.inputStream else conn.errorStream) ?: conn.inputStream
            val respText = BufferedReader(InputStreamReader(stream)).use { it.readText() }

            if (code !in 200..299) {
                val errMsg = try {
                    JSONObject(respText).getJSONObject("error").getString("message")
                } catch (_: Exception) {
                    "HTTP $code"
                }
                return "দোস্ত, API-তে সমস্যা হইছে: $errMsg"
            }

            val root = JSONObject(respText)
            val candidates = root.optJSONArray("candidates") ?: return "দোস্ত, উত্তর পাওয়া যায়নি, আবার চেষ্টা কর।"
            val parts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (!p.optBoolean("thought", false) && p.has("text")) {
                    sb.append(p.getString("text"))
                }
            }
            sb.toString().trim().ifEmpty { "দোস্ত, চার্টটা পরিষ্কার বোঝা যায়নি, আরেকবার স্ক্যান দে।" }
        } catch (e: Exception) {
            "নেটওয়ার্ক সমস্যা দোস্ত: ${e.message}"
        } finally {
            conn.disconnect()
        }
    }
}

class OverlayBotService : Service(), TextToSpeech.OnInitListener {

    private lateinit var windowManager: WindowManager
    private lateinit var ruleEngine: RuleEngine
    private var overlayView: View? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val bitmapLock = Any()
    private var lastBitmap: Bitmap? = null
    private var lastFrameSaveMs = 0L

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechRecognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private val isBusy = AtomicBoolean(false)
    private var autoWatchEnabled = false
    private var isMinimized = false

    private lateinit var statusText: TextView
    private lateinit var statsText: TextView
    private lateinit var messageText: TextView
    private lateinit var bodyContainer: LinearLayout
    private lateinit var autoBtn: Button
    private lateinit var talkBtn: Button
    private lateinit var scanBtn: Button
    private lateinit var winBtn: Button
    private lateinit var lossBtn: Button
    private lateinit var minBtn: Button

    companion object {
        const val CHANNEL_ID = "otc_friend_channel"
        const val NOTIF_ID = 101
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        ruleEngine = RuleEngine(this)
        tts = TextToSpeech(this, this)
        createNotificationChannel()
        setupOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notif = buildNotification()
        val hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val fgsType = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            startForeground(NOTIF_ID, notif, fgsType)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val resultCode = intent?.getIntExtra("resultCode", -1) ?: -1
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("data", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("data")
        }

        if (resultCode != -1 && data != null && mediaProjection == null) {
            startProjection(resultCode, data)
        }
        refreshUI()
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mgr.getMediaProjection(resultCode, data) ?: return
        mediaProjection = projection

        captureThread = HandlerThread("ScreenCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post {
                    updateMessage("স্ক্রিন শেয়ার বন্ধ হয়েছে। আবার শুরু কর দোস্ত!")
                }
                stopSelf()
            }
        }, captureHandler)

        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            var image: Image? = null
            try {
                image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                val now = System.currentTimeMillis()
                if (now - lastFrameSaveMs >= 900) {
                    lastFrameSaveMs = now
                    val bmp = imageToScaledBitmap(image)
                    synchronized(bitmapLock) {
                        lastBitmap = bmp
                    }
                }
            } catch (_: Exception) {
            } finally {
                image?.close()
            }
        }, captureHandler)

        virtualDisplay = projection.createVirtualDisplay(
            "OtcFriendDisplay",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            captureHandler
        )
    }

    private fun imageToScaledBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        buffer.rewind()
        val pixelStride = maxOf(plane.pixelStride, 1)
        val rowStride = plane.rowStride
        val rowPadding = maxOf(rowStride - pixelStride * image.width, 0)

        val fullBmp = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        fullBmp.copyPixelsFromBuffer(buffer)
        val cropped = Bitmap.createBitmap(fullBmp, 0, 0, image.width, image.height)
        if (fullBmp != cropped) fullBmp.recycle()

        val maxSide = 900f
        val scale = minOf(maxSide / cropped.width, maxSide / cropped.height, 1f)
        return if (scale < 1f) {
            val w = maxOf((cropped.width * scale).toInt(), 1)
            val h = maxOf((cropped.height * scale).toInt(), 1)
            val scaled = Bitmap.createScaledBitmap(cropped, w, h, true)
            cropped.recycle()
            scaled
        } else {
            cropped
        }
    }

    private fun captureLiveBase64(): String? {
        val bmpCopy = synchronized(bitmapLock) {
            val b = lastBitmap ?: return null
            if (b.isRecycled) return null
            b.copy(Bitmap.Config.ARGB_8888, false)
        } ?: return null

        return try {
            val baos = ByteArrayOutputStream()
            bmpCopy.compress(Bitmap.CompressFormat.JPEG, 75, baos)
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } finally {
            bmpCopy.recycle()
        }
    }

    private fun setupOverlay() {
        val params = WindowManager.LayoutParams(
            dp(265),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 30
            y = 140
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6121622"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#3B82F6"))
            }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        statusText = TextView(this).apply {
            text = "🤖 দোস্ত LIVE"
            setTextColor(Color.parseColor("#60A5FA"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        minBtn = smallBtn("—", "#334155") {
            isMinimized = !isMinimized
            bodyContainer.visibility = if (isMinimized) View.GONE else View.VISIBLE
            minBtn.text = if (isMinimized) "+" else "—"
            params.width = if (isMinimized) dp(155) else dp(265)
            overlayView?.let { windowManager.updateViewLayout(it, params) }
        }

        val closeBtn = smallBtn("✕", "#7F1D1D") {
            stopSelf()
        }

        header.addView(statusText)
        header.addView(minBtn)
        header.addView(closeBtn)

        var dX = 0f
        var dY = 0f
        var startX = 0
        var startY = 0
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    dX = event.rawX
                    dY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - dX).toInt()
                    params.y = startY + (event.rawY - dY).toInt()
                    overlayView?.let { windowManager.updateViewLayout(it, params) }
                    true
                }
                else -> false
            }
        }

        bodyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }

        statsText = TextView(this).apply {
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
        }

        messageText = TextView(this).apply {
            text = "Quotex চার্ট খোল দোস্ত! তারপর Scan বা বলো বাটনে চাপ দে।"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(0, dp(6), 0, dp(8))
        }

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scanBtn = actionBtn("🔍 Scan", "#2563EB") {
            runAnalysis("এই মুহূর্তের লাইভ চার্ট দেখে বলো ক্যান্ডেল কী বলছে—BUY, SELL না WAIT?")
        }
        talkBtn = actionBtn("🎙️ বলো", "#7C3AED") {
            startVoiceListening()
        }
        autoBtn = actionBtn("👁️ Auto", "#374151") {
            toggleAutoWatch()
        }
        row1.addView(scanBtn)
        row1.addView(talkBtn)
        row1.addView(autoBtn)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        winBtn = actionBtn("✅ WIN", "#15803D") {
            val (_, msg) = ruleEngine.recordWin()
            refreshUI()
            updateMessage(msg)
            speak(msg)
        }
        lossBtn = actionBtn("❌ LOSS", "#B91C1C") {
            val (_, msg) = ruleEngine.recordLoss()
            refreshUI()
            updateMessage(msg)
            speak(msg)
        }
        row2.addView(winBtn)
        row2.addView(lossBtn)

        bodyContainer.addView(statsText)
        bodyContainer.addView(messageText)
        bodyContainer.addView(row1)
        bodyContainer.addView(row2)

        root.addView(header)
        root.addView(bodyContainer)

        overlayView = root
        try {
            windowManager.addView(root, params)
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun refreshUI() {
        val s = ruleEngine.getState()
        val stakeStr = if (s.currentStake % 1.0 == 0.0) s.currentStake.toInt().toString() else String.format(Locale.US, "%.1f", s.currentStake)
        if (s.isLocked) {
            statusText.text = "🔒 আজ লকড"
            statusText.setTextColor(Color.parseColor("#F87171"))
            statsText.text = "ট্রেড: ${s.trades}/3 | উইন: ${s.wins} | লস: ${s.losses}/2"
            updateMessage(s.lockReason)
            autoWatchEnabled = false
            autoBtn.setBackgroundColor(Color.parseColor("#374151"))
            scanBtn.isEnabled = false
            talkBtn.isEnabled = false
            winBtn.isEnabled = false
            lossBtn.isEnabled = false
        } else {
            statusText.text = "🤖 দোস্ত LIVE"
            statusText.setTextColor(Color.parseColor("#60A5FA"))
            statsText.text = "ট্রেড: ${s.trades}/3 | লস: ${s.losses}/2 | স্টেক: $$stakeStr"
            scanBtn.isEnabled = true
            talkBtn.isEnabled = true
            winBtn.isEnabled = true
            lossBtn.isEnabled = true
        }
    }

    private fun runAnalysis(question: String) {
        val state = ruleEngine.getState()
        if (state.isLocked) {
            speak(state.lockReason)
            updateMessage(state.lockReason)
            return
        }
        if (!isBusy.compareAndSet(false, true)) return

        val b64 = captureLiveBase64()
        if (b64 == null) {
            isBusy.set(false)
            updateMessage("স্ক্রিন ফ্রেম রেডি হচ্ছে, ১ সেকেন্ড পর আবার চাপ দে!")
            return
        }

        updateMessage("⏳ দোস্ত চার্ট দেখছে...")
        executor.execute {
            val reply = GeminiClient.analyzeChart(
                apiKey = ruleEngine.getApiKey(),
                model = ruleEngine.getModel(),
                imageBase64 = b64,
                userQuestion = question,
                state = state
            )
            mainHandler.post {
                isBusy.set(false)
                updateMessage(reply)
                speak(reply.replace("[", "").replace("]", ""))
            }
        }
    }

    private fun startVoiceListening() {
        val state = ruleEngine.getState()
        if (state.isLocked) {
            speak(state.lockReason)
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            updateMessage("মাইক্রোফোন পারমিশন নাই দোস্ত! মূল অ্যাপ থেকে পারমিশন দে।")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateMessage("ফোনে Google Voice Recognition চালু নেই! Scan বাটন ব্যবহার কর।")
            return
        }

        mainHandler.post {
            try {
                tts?.stop()
                speechRecognizer?.destroy()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        updateMessage("🎙️ শুনছি দোস্ত, বল...")
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        updateMessage("⏳ বুঝতেছি...")
                    }
                    override fun onError(error: Int) {
                        updateMessage("কথা বুঝতে পারিনি দোস্ত, আরেকবার বল!")
                    }
                    override fun onResults(results: Bundle?) {
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val spoken = list?.firstOrNull() ?: ""
                        if (spoken.isNotBlank()) {
                            updateMessage("তুই বললি: \"$spoken\"\n⏳ চার্ট দেখছি...")
                            runAnalysis(spoken)
                        } else {
                            updateMessage("কিছু শোনা যায়নি দোস্ত!")
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                speechRecognizer?.startListening(intent)
            } catch (e: Exception) {
                updateMessage("ভয়েস চালু হয়নি: ${e.message}")
            }
        }
    }

    private val autoRunnable = object : Runnable {
        override fun run() {
            if (!autoWatchEnabled) return
            if (!ruleEngine.getState().isLocked && !isBusy.get()) {
                runAnalysis("লাইভ অটো চেক: এখন কি স্ট্রং কোনো এন্ট্রি আছে নাকি মার্কেট রিস্কি? সংক্ষেপে বলো।")
            }
            mainHandler.postDelayed(this, 16000)
        }
    }

    private fun toggleAutoWatch() {
        autoWatchEnabled = !autoWatchEnabled
        mainHandler.removeCallbacks(autoRunnable)
        if (autoWatchEnabled) {
            autoBtn.setBackgroundColor(Color.parseColor("#0D9488"))
            updateMessage("👁️ অটো-ওয়াচ চালু! প্রতি ১৬ সেকেন্ড পরপর লাইভ চার্ট দেখবো।")
            mainHandler.postDelayed(autoRunnable, 1500)
        } else {
            autoBtn.setBackgroundColor(Color.parseColor("#374151"))
            updateMessage("অটো-ওয়াচ বন্ধ করা হয়েছে।")
        }
    }

    private fun updateMessage(msg: String) {
        mainHandler.post { messageText.text = msg }
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        val clean = text.replace("*", "").replace("#", "")
        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "otc_utt_${System.currentTimeMillis()}")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("bn", "BD"))
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale("bn", "IN"))
            }
            ttsReady = true
        }
    }

    private fun smallBtn(label: String, hex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(dp(8), 0, dp(8), 0)
            setBackgroundColor(Color.parseColor(hex))
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(28)).apply {
                setMargins(dp(4), 0, 0, 0)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun actionBtn(label: String, hex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setBackgroundColor(Color.parseColor(hex))
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL_ID, "OTC Friend Bot Live", NotificationManager.IMPORTANCE_LOW)
        nm?.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("OTC Friend Bot চালু আছে")
            .setContentText("লাইভ চার্ট ও ট্রেডিং নিয়ম দেখা হচ্ছে")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(pi)
            .build()
    }

    override fun onDestroy() {
        autoWatchEnabled = false
        mainHandler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { mediaProjection?.stop() } catch (_: Exception) {}
        try { captureThread?.quitSafely() } catch (_: Exception) {}
        overlayView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        executor.shutdownNow()
        super.onDestroy()
    }
}

class MainActivity : Activity() {

    private lateinit var ruleEngine: RuleEngine
    private lateinit var apiKeyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var stakeInput: EditText
    private lateinit var statusView: TextView

    companion object {
        private const val REQ_PERMISSIONS = 200
        private const val REQ_OVERLAY = 201
        private const val REQ_PROJECTION = 202
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ruleEngine = RuleEngine(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
        }

        val title = TextView(this).apply {
            text = "🤖 OTC Friend Bot"
            setTextColor(Color.parseColor("#60A5FA"))
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
        }

        val subtitle = TextView(this).apply {
            text = "নিয়ম: দিনে সর্বোচ্চ ৩ ট্রেড | ২ লসেই হার্ড-লক | ১ম লসে ডাবল ($) রিকভারি।\nপ্রথমে সবসময় Quotex Demo-তে টেস্ট করবে!"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            setPadding(0, 12, 0, 32)
        }

        root.addView(title)
        root.addView(subtitle)

        apiKeyInput = labeledInput("Gemini API Key (AI Studio থেকে ফ্রি নিন):", ruleEngine.getApiKey(), false, root)
        modelInput = labeledInput("Gemini Model ID:", ruleEngine.getModel(), false, root)
        stakeInput = labeledInput("শুরুর Base Stake ($):", ruleEngine.getBaseStake().toInt().toString(), true, root)

        val saveBtn = styledButton("💾 সেটিংস সেভ করুন", "#2563EB") {
            saveInputs()
            Toast.makeText(this, "সেভ হয়েছে!", Toast.LENGTH_SHORT).show()
            updateStatusText()
        }

        val startBtn = styledButton("🚀 দোস্তকে চালু করুন (Live Screen + Floating)", "#16A34A") {
            saveInputs()
            if (ruleEngine.getApiKey().isBlank()) {
                Toast.makeText(this, "আগে Gemini API Key দিন!", Toast.LENGTH_LONG).show()
                return@styledButton
            }
            checkPermissionsAndStart()
        }

        val resetBtn = styledButton("🔄 আজকের ডেমো লক রিসেট করুন (শুধু টেস্টের জন্য)", "#475569") {
            ruleEngine.forceResetForDemo()
            updateStatusText()
            Toast.makeText(this, "সেশন রিসেট করা হয়েছে!", Toast.LENGTH_SHORT).show()
        }

        statusView = TextView(this).apply {
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 14f
            setPadding(0, 32, 0, 16)
        }

        root.addView(saveBtn)
        root.addView(startBtn)
        root.addView(resetBtn)
        root.addView(statusView)

        scroll.addView(root)
        setContentView(scroll)
        updateStatusText()
    }

    override fun onResume() {
        super.onResume()
        updateStatusText()
    }

    private fun saveInputs() {
        val stake = stakeInput.text.toString().toDoubleOrNull() ?: 10.0
        ruleEngine.saveSettings(
            apiKey = apiKeyInput.text.toString(),
            model = modelInput.text.toString(),
            baseStake = stake
        )
    }

    private fun updateStatusText() {
        val s = ruleEngine.getState()
        val lockTxt = if (s.isLocked) "🔒 LOCKED (${s.lockReason})" else "✅ ACTIVE"
        statusView.text = "আজকের অবস্থা: $lockTxt\nট্রেড: ${s.trades}/3 | উইন: ${s.wins} | লস: ${s.losses}/2\nপরবর্তী স্টেক: $${s.currentStake.toInt()}"
    }

    private fun checkPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "অন্য অ্যাপের ওপর ভাসার পারমিশন (Display over other apps) অন করুন!", Toast.LENGTH_LONG).show()
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(i, REQ_OVERLAY)
            return
        }
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_PROJECTION)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) {
            checkPermissionsAndStart()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_OVERLAY -> if (Settings.canDrawOverlays(this)) checkPermissionsAndStart()
            REQ_PROJECTION -> {
                if (resultCode == RESULT_OK && data != null) {
                    val svc = Intent(this, OverlayBotService::class.java).apply {
                        putExtra("resultCode", resultCode)
                        putExtra("data", data)
                    }
                    startForegroundService(svc)
                    Toast.makeText(this, "দোস্ত চালু হয়েছে! এবার Quotex অ্যাপ খোলো।", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "স্ক্রিন শেয়ার পারমিশন ছাড়া চার্ট দেখা যাবে না!", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun labeledInput(label: String, defaultVal: String, numeric: Boolean, parent: LinearLayout): EditText {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 24)
        }
        val tv = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
        }
        val et = EditText(this).apply {
            setText(defaultVal)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(24, 20, 24, 20)
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(tv)
        box.addView(et)
        parent.addView(box)
        return et
    }

    private fun styledButton(label: String, hex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(hex))
            setPadding(24, 28, 24, 28)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 14, 0, 0) }
            setOnClickListener { onClick() }
        }
    }
}
