package com.example.aistudyoverlay

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.abs

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: View
    private lateinit var params: WindowManager.LayoutParams

    private lateinit var bubbleView: TextView
    private lateinit var panelView: LinearLayout
    private lateinit var apiPanel: LinearLayout
    private lateinit var webPanel: LinearLayout
    private lateinit var webView: WebView

    private lateinit var btnTabApi: Button
    private lateinit var btnTabWeb: Button
    private lateinit var chipModel: TextView
    private lateinit var chipThinking: TextView
    private lateinit var etQuestion: EditText
    private lateinit var tvOverlayStatus: TextView
    private lateinit var tvAnswer: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0

    private var loadingRunnable: Runnable? = null
    private var loadingStartMs = 0L

    private val channelId = "ai_study_overlay_channel"
    private val geminiUrl = "https://gemini.google.com"
    private val chatGptUrl = "https://chatgpt.com"

    private val modelCycle = listOf("auto", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite")
    private val thinkingCycle = listOf("LOW", "MEDIUM", "HIGH")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        setupOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        val hasProjection = resultCode == Activity.RESULT_OK && resultData != null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fgsType = if (hasProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            startForeground(1, buildNotification(hasProjection), fgsType)
        } else {
            startForeground(1, buildNotification(hasProjection))
        }

        if (hasProjection && resultData != null) {
            initMediaProjection(resultCode, resultData)
        }

        return START_NOT_STICKY
    }

    private fun initMediaProjection(resultCode: Int, data: Intent) {
        try {
            releaseMediaProjection()
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, data) ?: return
            mediaProjection = projection

            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    releaseMediaProjection()
                }
            }, mainHandler)

            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
            screenDensity = metrics.densityDpi

            imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
            virtualDisplay = projection.createVirtualDisplay(
                "AIStudyOverlayCapture",
                screenWidth,
                screenHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                mainHandler
            )
        } catch (e: Exception) {
            tvAnswer.text = "Không khởi tạo được Quét màn hình: ${e.message}"
        }
    }

    private fun releaseMediaProjection() {
        try {
            virtualDisplay?.release()
            virtualDisplay = null
            imageReader?.close()
            imageReader = null
            mediaProjection?.stop()
            mediaProjection = null
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "AI Study Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(hasScan: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE)
        val statusText = if (hasScan) {
            "Chạm bong bóng AI để Quét ảnh hoặc Dán & Giải."
        } else {
            "Chạm bong bóng AI để Dán & Giải hoặc mở Web AI."
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("AI Study Overlay đang chạy")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_menu_help)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    @SuppressLint("InflateParams", "SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = LayoutInflater.from(this).inflate(R.layout.overlay_layout, null)

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 260
        }

        bubbleView = overlayView.findViewById(R.id.bubbleView)
        panelView = overlayView.findViewById(R.id.panelView)
        apiPanel = overlayView.findViewById(R.id.apiPanel)
        webPanel = overlayView.findViewById(R.id.webPanel)
        webView = overlayView.findViewById(R.id.webView)

        val headerBar = overlayView.findViewById<LinearLayout>(R.id.headerBar)
        btnTabApi = overlayView.findViewById(R.id.btnTabApi)
        btnTabWeb = overlayView.findViewById(R.id.btnTabWeb)
        val btnMinimize = overlayView.findViewById<TextView>(R.id.btnMinimize)
        val btnClose = overlayView.findViewById<TextView>(R.id.btnClose)

        val btnScanScreen = overlayView.findViewById<Button>(R.id.btnScanScreen)
        val btnPasteSolve = overlayView.findViewById<Button>(R.id.btnPasteSolve)
        val btnSolveText = overlayView.findViewById<Button>(R.id.btnSolveText)
        chipModel = overlayView.findViewById(R.id.chipModel)
        chipThinking = overlayView.findViewById(R.id.chipThinking)
        etQuestion = overlayView.findViewById(R.id.etQuestion)
        tvOverlayStatus = overlayView.findViewById(R.id.tvOverlayStatus)
        tvAnswer = overlayView.findViewById(R.id.tvAnswer)

        val btnGeminiWeb = overlayView.findViewById<Button>(R.id.btnGeminiWeb)
        val btnChatGptWeb = overlayView.findViewById<Button>(R.id.btnChatGptWeb)

        updateChips()

        // Configure WebView for fallback Web tab
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgentString.replace("; wv", "")
        }
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.loadUrl(geminiUrl)

        // Bubble drag or tap
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        bubbleView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(overlayView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = abs(event.rawX - initialTouchX)
                    val dy = abs(event.rawY - initialTouchY)
                    if (dx < 12 && dy < 12) {
                        expandPanel()
                    }
                    true
                }
                else -> false
            }
        }

        // Header bar drag
        headerBar.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(overlayView, params)
                    true
                }
                else -> false
            }
        }

        btnTabApi.setOnClickListener { switchTab(showApi = true) }
        btnTabWeb.setOnClickListener { switchTab(showApi = false) }
        btnMinimize.setOnClickListener { collapseToBubble() }
        btnClose.setOnClickListener { stopSelf() }

        btnGeminiWeb.setOnClickListener {
            if (webView.url?.contains("gemini.google.com") != true) webView.loadUrl(geminiUrl)
        }
        btnChatGptWeb.setOnClickListener {
            if (webView.url?.contains("chatgpt.com") != true) webView.loadUrl(chatGptUrl)
        }

        chipModel.setOnClickListener {
            val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getString("gemini_model", "auto") ?: "auto"
            val next = modelCycle[(modelCycle.indexOf(current) + 1) % modelCycle.size]
            prefs.edit().putString("gemini_model", next).apply()
            updateChips()
        }

        chipThinking.setOnClickListener {
            val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getString("thinking_level", "LOW") ?: "LOW"
            val next = thinkingCycle[(thinkingCycle.indexOf(current) + 1) % thinkingCycle.size]
            prefs.edit().putString("thinking_level", next).apply()
            updateChips()
        }

        btnScanScreen.setOnClickListener { captureAndSolveScreen() }

        btnPasteSolve.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: ""
            if (clipText.isEmpty()) {
                tvAnswer.text = "Bộ nhớ tạm đang trống. Hãy sao chép câu hỏi trước rồi bấm 'Dán & Giải'."
                return@setOnClickListener
            }
            etQuestion.setText(clipText)
            solveTextQuestion(clipText)
        }

        btnSolveText.setOnClickListener {
            val q = etQuestion.text.toString().trim()
            if (q.isEmpty()) {
                tvAnswer.text = "Hãy nhập hoặc dán câu hỏi trước."
                return@setOnClickListener
            }
            solveTextQuestion(q)
        }

        windowManager.addView(overlayView, params)
    }

    private fun switchTab(showApi: Boolean) {
        apiPanel.visibility = if (showApi) View.VISIBLE else View.GONE
        webPanel.visibility = if (showApi) View.GONE else View.VISIBLE
        btnTabApi.setBackgroundColor(Color.parseColor(if (showApi) "#1D4ED8" else "#3B82F6"))
        btnTabWeb.setBackgroundColor(Color.parseColor(if (showApi) "#3B82F6" else "#1D4ED8"))
    }

    private fun updateChips() {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val model = prefs.getString("gemini_model", "auto") ?: "auto"
        val thinking = prefs.getString("thinking_level", "LOW") ?: "LOW"

        val modelShort = when (model) {
            "auto" -> "Auto"
            "gemini-3.8-flash" -> "3.8"
            "gemini-3.6-flash" -> "3.6"
            "gemini-3.5-flash-lite" -> "3.5L"
            else -> model
        }
        val thinkShort = when (thinking) {
            "HIGH" -> "Cao"
            "MEDIUM" -> "Vừa"
            else -> "Thấp"
        }
        chipModel.text = "Model: $modelShort"
        chipThinking.text = "Suy luận: $thinkShort"
    }

    private fun readConfig(): ApiConfig {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        return ApiConfig(
            provider = prefs.getString("provider", "gemini") ?: "gemini",
            geminiKey = prefs.getString("gemini_key", "") ?: "",
            groqKey = prefs.getString("groq_key", "") ?: "",
            openRouterKey = prefs.getString("openrouter_key", "") ?: "",
            mistralKey = prefs.getString("mistral_key", "") ?: "",
            geminiModel = prefs.getString("gemini_model", "auto") ?: "auto",
            thinkingLevel = prefs.getString("thinking_level", "LOW") ?: "LOW"
        )
    }

    private fun solveTextQuestion(question: String) {
        val cfg = readConfig()
        startLoading("Đang giải")
        executor.execute {
            val result = ApiClient.askText(question, cfg)
            mainHandler.post {
                stopLoading()
                if (result.ok) {
                    showStatusDone("Xong (${result.usedLabel})")
                    tvAnswer.text = result.text
                } else {
                    showStatusDone("Lỗi")
                    tvAnswer.text = result.text
                }
            }
        }
    }

    private fun captureAndSolveScreen() {
        val reader = imageReader
        if (mediaProjection == null || reader == null) {
            tvAnswer.text = "Chưa bật quyền Quét màn hình. Mở app AI Study Overlay và bấm nút '2. Bật bong bóng AI (có Quét ảnh)'."
            return
        }

        // Temporarily hide overlay so it doesn't cover the question during capture
        overlayView.visibility = View.INVISIBLE
        mainHandler.postDelayed({
            var jpegBytes: ByteArray? = null
            var captureErr: String? = null
            try {
                val image = reader.acquireLatestImage()
                if (image != null) {
                    val planes = image.planes
                    val buffer = planes[0].buffer
                    val pixelStride = planes[0].pixelStride
                    val rowStride = planes[0].rowStride
                    val rowPadding = rowStride - pixelStride * image.width

                    val fullBitmap = Bitmap.createBitmap(
                        image.width + rowPadding / pixelStride,
                        image.height,
                        Bitmap.Config.ARGB_8888
                    )
                    fullBitmap.copyPixelsFromBuffer(buffer)
                    image.close()

                    val cropped = Bitmap.createBitmap(fullBitmap, 0, 0, image.width, image.height)
                    if (cropped != fullBitmap) fullBitmap.recycle()

                    val maxW = 1280
                    val scaled = if (cropped.width > maxW) {
                        val newH = (cropped.height.toFloat() * maxW / cropped.width).toInt()
                        Bitmap.createScaledBitmap(cropped, maxW, newH, true).also {
                            if (it != cropped) cropped.recycle()
                        }
                    } else {
                        cropped
                    }

                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 72, out)
                    jpegBytes = out.toByteArray()
                    scaled.recycle()
                } else {
                    captureErr = "Không lấy được khung hình. Hãy thử bấm 'Quét ảnh' lại sau 1 giây."
                }
            } catch (e: Exception) {
                captureErr = "Lỗi chụp màn hình: ${e.message}"
            } finally {
                overlayView.visibility = View.VISIBLE
            }

            if (jpegBytes == null) {
                tvAnswer.text = captureErr ?: "Không chụp được màn hình."
                return@postDelayed
            }

            val cfg = readConfig()
            startLoading("Đang quét ảnh")
            executor.execute {
                val result = ApiClient.askImage(jpegBytes, cfg)
                mainHandler.post {
                    stopLoading()
                    if (result.ok) {
                        showStatusDone("Xong (${result.usedLabel})")
                        tvAnswer.text = result.text
                    } else {
                        showStatusDone("Lỗi")
                        tvAnswer.text = result.text
                    }
                }
            }
        }, 240)
    }

    private fun startLoading(prefix: String) {
        stopLoading()
        loadingStartMs = System.currentTimeMillis()
        tvOverlayStatus.visibility = View.VISIBLE
        val r = object : Runnable {
            override fun run() {
                val sec = ((System.currentTimeMillis() - loadingStartMs) / 1000).toInt()
                val dots = ".".repeat((sec % 3) + 1)
                tvOverlayStatus.text = "$prefix$dots (${sec}s)"
                mainHandler.postDelayed(this, 500)
            }
        }
        loadingRunnable = r
        mainHandler.post(r)
    }

    private fun stopLoading() {
        loadingRunnable?.let { mainHandler.removeCallbacks(it) }
        loadingRunnable = null
    }

    private fun showStatusDone(msg: String) {
        tvOverlayStatus.visibility = View.VISIBLE
        tvOverlayStatus.text = msg
    }

    private fun expandPanel() {
        updateChips()
        bubbleView.visibility = View.GONE
        panelView.visibility = View.VISIBLE
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        windowManager.updateViewLayout(overlayView, params)
    }

    private fun collapseToBubble() {
        panelView.visibility = View.GONE
        bubbleView.visibility = View.VISIBLE
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        windowManager.updateViewLayout(overlayView, params)
    }

    override fun onDestroy() {
        super.onDestroy()
        stopLoading()
        releaseMediaProjection()
        executor.shutdownNow()
        if (::overlayView.isInitialized && overlayView.isAttachedToWindow) {
            windowManager.removeView(overlayView)
        }
        if (::webView.isInitialized) {
            webView.destroy()
        }
    }

    companion object {
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
    }
}
