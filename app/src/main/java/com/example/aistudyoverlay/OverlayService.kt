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
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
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
    private lateinit var toolbarView: LinearLayout
    private lateinit var loadingPill: TextView
    private lateinit var answerCard: LinearLayout
    private lateinit var answerScroll: ScrollView
    private lateinit var tvAnswerTitle: TextView
    private lateinit var tvAnswer: TextView
    private lateinit var chipModel: TextView
    private lateinit var chipThinking: TextView
    private lateinit var btnResize: TextView
    private lateinit var btnMinimize: TextView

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
    private var isExpandedSize = false
    private var isMinimized = false

    private val channelId = "ai_study_overlay_channel"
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
            showAnswer("Lỗi khởi tạo", "Không khởi tạo được Quét ảnh: ${e.message}")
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
        val text = if (hasScan) "Thanh AI nổi sẵn sàng (Quét ảnh + Dán & Giải)" else "Thanh AI nổi sẵn sàng (Dán & Giải)"
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("AI Study Overlay v3.0")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_help)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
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
            x = 16
            y = 220
        }

        bubbleView = overlayView.findViewById(R.id.bubbleView)
        toolbarView = overlayView.findViewById(R.id.toolbarView)
        loadingPill = overlayView.findViewById(R.id.loadingPill)
        answerCard = overlayView.findViewById(R.id.answerCard)
        answerScroll = overlayView.findViewById(R.id.answerScroll)
        tvAnswerTitle = overlayView.findViewById(R.id.tvAnswerTitle)
        tvAnswer = overlayView.findViewById(R.id.tvAnswer)

        val dragHandle = overlayView.findViewById<TextView>(R.id.dragHandle)
        val answerHeader = overlayView.findViewById<LinearLayout>(R.id.answerHeader)
        val btnScanScreen = overlayView.findViewById<TextView>(R.id.btnScanScreen)
        val btnPasteSolve = overlayView.findViewById<TextView>(R.id.btnPasteSolve)
        val btnTuckBubble = overlayView.findViewById<TextView>(R.id.btnTuckBubble)
        val btnCloseAnswer = overlayView.findViewById<TextView>(R.id.btnCloseAnswer)

        chipModel = overlayView.findViewById(R.id.chipModel)
        chipThinking = overlayView.findViewById(R.id.chipThinking)
        btnResize = overlayView.findViewById(R.id.btnResize)
        btnMinimize = overlayView.findViewById(R.id.btnMinimize)

        updateChips()

        // Make dragHandle and answerHeader smoothly draggable
        attachDragListener(dragHandle)
        attachDragListener(answerHeader)

        // Bubble drag or tap to expand toolbar back
        var bInitX = 0
        var bInitY = 0
        var bTouchX = 0f
        var bTouchY = 0f
        bubbleView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    bInitX = params.x
                    bInitY = params.y
                    bTouchX = event.rawX
                    bTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = bInitX + (event.rawX - bTouchX).toInt()
                    params.y = bInitY + (event.rawY - bTouchY).toInt()
                    windowManager.updateViewLayout(overlayView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (abs(event.rawX - bTouchX) < 12 && abs(event.rawY - bTouchY) < 12) {
                        bubbleView.visibility = View.GONE
                        toolbarView.visibility = View.VISIBLE
                    }
                    true
                }
                else -> false
            }
        }

        btnTuckBubble.setOnClickListener {
            toolbarView.visibility = View.GONE
            answerCard.visibility = View.GONE
            bubbleView.visibility = View.VISIBLE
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

        btnResize.setOnClickListener {
            isExpandedSize = !isExpandedSize
            val heightDp = if (isExpandedSize) 320 else 170
            val widthDp = if (isExpandedSize) 336 else 300
            answerScroll.layoutParams = answerScroll.layoutParams.apply {
                height = dp(heightDp)
            }
            answerCard.layoutParams = answerCard.layoutParams.apply {
                width = dp(widthDp)
            }
            btnResize.text = if (isExpandedSize) "⤡" else "⤢"
        }

        btnMinimize.setOnClickListener {
            isMinimized = !isMinimized
            answerScroll.visibility = if (isMinimized) View.GONE else View.VISIBLE
            btnMinimize.text = if (isMinimized) "+" else "−"
        }

        btnCloseAnswer.setOnClickListener {
            answerCard.visibility = View.GONE
        }

        btnScanScreen.setOnClickListener { captureAndSolveScreen() }

        btnPasteSolve.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: ""
            if (clipText.isEmpty()) {
                showAnswer("Trống", "Bộ nhớ tạm đang trống. Copy câu hỏi trước rồi bấm 'Dán & Giải'.")
                return@setOnClickListener
            }
            solveTextQuestion(clipText)
        }

        windowManager.addView(overlayView, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(target: View) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        target.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(overlayView, params)
                    true
                }
                else -> false
            }
        }
    }

    private fun updateChips() {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val model = prefs.getString("gemini_model", "auto") ?: "auto"
        val thinking = prefs.getString("thinking_level", "LOW") ?: "LOW"

        chipModel.text = when (model) {
            "auto" -> "Auto"
            "gemini-3.8-flash" -> "3.8"
            "gemini-3.6-flash" -> "3.6"
            "gemini-3.5-flash-lite" -> "3.5L"
            else -> model
        }
        chipThinking.text = when (thinking) {
            "HIGH" -> "Cao"
            "MEDIUM" -> "Vừa"
            else -> "Thấp"
        }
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
        startLoadingPill()
        executor.execute {
            val result = ApiClient.askText(question, cfg)
            mainHandler.post {
                stopLoadingPill()
                val title = if (result.ok) "Đáp án (${result.usedLabel})" else "Lỗi"
                showAnswer(title, result.text)
            }
        }
    }

    private fun captureAndSolveScreen() {
        val reader = imageReader
        if (mediaProjection == null || reader == null) {
            showAnswer(
                "Cần quyền",
                "Mở app AI Study Overlay → bấm '2. Bật bong bóng AI (có Quét ảnh)' để cấp quyền chụp màn hình."
            )
            return
        }

        // Briefly hide overlay for ~220ms so buttons/card don't cover the question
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
                    scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
                    jpegBytes = out.toByteArray()
                    scaled.recycle()
                } else {
                    captureErr = "Không lấy được khung hình. Hãy bấm 'Quét ảnh' lại."
                }
            } catch (e: Exception) {
                captureErr = "Lỗi chụp màn hình: ${e.message}"
            } finally {
                overlayView.visibility = View.VISIBLE
            }

            if (jpegBytes == null) {
                showAnswer("Lỗi chụp", captureErr ?: "Không chụp được màn hình.")
                return@postDelayed
            }

            val cfg = readConfig()
            startLoadingPill()
            executor.execute {
                val result = ApiClient.askImage(jpegBytes, cfg)
                mainHandler.post {
                    stopLoadingPill()
                    val title = if (result.ok) "Đáp án (${result.usedLabel})" else "Lỗi"
                    showAnswer(title, result.text)
                }
            }
        }, 220)
    }

    private fun startLoadingPill() {
        stopLoadingPill()
        loadingStartMs = System.currentTimeMillis()
        answerCard.visibility = View.GONE
        loadingPill.visibility = View.VISIBLE
        val r = object : Runnable {
            override fun run() {
                val sec = ((System.currentTimeMillis() - loadingStartMs) / 1000).toInt()
                val dots = ".".repeat((sec % 3) + 1)
                loadingPill.text = "$dots ${sec}s"
                mainHandler.postDelayed(this, 450)
            }
        }
        loadingRunnable = r
        mainHandler.post(r)
    }

    private fun stopLoadingPill() {
        loadingRunnable?.let { mainHandler.removeCallbacks(it) }
        loadingRunnable = null
        loadingPill.visibility = View.GONE
    }

    private fun showAnswer(title: String, body: String) {
        tvAnswerTitle.text = title
        tvAnswer.text = body
        isMinimized = false
        answerScroll.visibility = View.VISIBLE
        btnMinimize.text = "−"
        answerCard.visibility = View.VISIBLE
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopLoadingPill()
        releaseMediaProjection()
        executor.shutdownNow()
        if (::overlayView.isInitialized && overlayView.isAttachedToWindow) {
            windowManager.removeView(overlayView)
        }
    }

    companion object {
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
    }
}
