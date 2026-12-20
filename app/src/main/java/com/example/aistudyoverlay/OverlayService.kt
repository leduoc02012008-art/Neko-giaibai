package com.example.aistudyoverlay

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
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

    // Two independent overlay windows: compact pills on right edge + separate answer box
    private lateinit var toolbarView: View
    private lateinit var toolbarParams: WindowManager.LayoutParams

    private lateinit var answerView: View
    private lateinit var answerParams: WindowManager.LayoutParams
    private var answerAttached = false

    private lateinit var chipModel: TextView
    private lateinit var chipThinking: TextView
    private lateinit var btnScanScreen: TextView
    private lateinit var btnAskAi: TextView

    private lateinit var loadingPill: TextView
    private lateinit var answerCard: LinearLayout
    private lateinit var answerScroll: ScrollView
    private lateinit var tvAnswerTitle: TextView
    private lateinit var tvAnswer: TextView
    private lateinit var btnResize: TextView
    private lateinit var btnMinimize: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    // Dedicated background thread & lock for race-free ImageReader capture
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val captureLock = Any()
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    @Volatile
    private var isCapturingForScan = false
    @Volatile
    private var latestCleanJpeg: ByteArray? = null

    private var loadingRunnable: Runnable? = null
    private var loadingStartMs = 0L
    private var isExpandedSize = false
    private var isMinimized = false

    private val channelId = "ai_study_overlay_channel"
    private val modelCycle = listOf("auto", "gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash")
    private val thinkingCycle = listOf("MINIMAL", "LOW", "MEDIUM", "HIGH")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val ct = HandlerThread("OverlayCaptureThread").apply { start() }
        captureThread = ct
        captureHandler = Handler(ct.looper)
        setupWindows()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Handle clipboard result coming back from transparent ClipboardActivity
        if (intent?.action == ACTION_SOLVE_CLIPBOARD) {
            val text = intent.getStringExtra(EXTRA_CLIPBOARD_TEXT)?.trim() ?: ""
            if (text.isEmpty()) {
                showAnswer(
                    "Chưa copy câu hỏi",
                    "Hãy bôi đen câu hỏi → bấm 'Sao chép' rồi chạm 'Hỏi AI' (hoặc bấm 'Quét ảnh' để giải luôn)."
                )
            } else {
                solveTextQuestion(text)
            }
            return START_NOT_STICKY
        }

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
        synchronized(captureLock) {
            try {
                releaseMediaProjectionLocked()
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val projection = mpm.getMediaProjection(resultCode, data) ?: return
                mediaProjection = projection

                projection.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        synchronized(captureLock) {
                            releaseMediaProjectionLocked()
                        }
                    }
                }, mainHandler)

                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(metrics)
                val w = metrics.widthPixels
                val h = metrics.heightPixels
                val density = metrics.densityDpi

                val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
                reader.setOnImageAvailableListener({ r ->
                    // Safe single-threaded frame consumer: NEVER double-closes Image
                    var img: Image? = null
                    try {
                        img = r.acquireLatestImage()
                        if (img != null && isCapturingForScan) {
                            latestCleanJpeg = encodeImageToJpeg(img)
                        }
                    } catch (_: Exception) {
                    } finally {
                        try {
                            img?.close()
                        } catch (_: Exception) {
                        }
                    }
                }, captureHandler)

                imageReader = reader
                virtualDisplay = projection.createVirtualDisplay(
                    "AIStudyOverlayCapture",
                    w,
                    h,
                    density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    captureHandler
                )
            } catch (e: Exception) {
                mainHandler.post {
                    showAnswer("Lỗi khởi tạo", "Không bật được Quét ảnh: ${e.message}")
                }
            }
        }
    }

    private fun encodeImageToJpeg(image: Image): ByteArray? {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width

        val fullBitmap = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        fullBitmap.copyPixelsFromBuffer(buffer)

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
        scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
        scaled.recycle()
        return out.toByteArray()
    }

    private fun releaseMediaProjectionLocked() {
        try {
            virtualDisplay?.release()
            virtualDisplay = null
            imageReader?.setOnImageAvailableListener(null, null)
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
        val text = if (hasScan) "Nút AI sẵn sàng (Quét ảnh + Hỏi AI)" else "Nút AI sẵn sàng (Hỏi AI)"
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("AI Study Overlay v5.0")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_help)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun setupWindows() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val touchThroughFlags =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

        // 1) Compact vertical pills on the right edge (identical to extension v3.7/v3.8)
        toolbarView = LayoutInflater.from(this).inflate(R.layout.overlay_toolbar, null)
        toolbarParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            touchThroughFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = dp(10)
            y = dp(130)
        }

        chipModel = toolbarView.findViewById(R.id.chipModel)
        chipThinking = toolbarView.findViewById(R.id.chipThinking)
        btnScanScreen = toolbarView.findViewById(R.id.btnScanScreen)
        btnAskAi = toolbarView.findViewById(R.id.btnAskAi)

        updateChips()

        // Every pill supports both TAP (action) and DRAG (move stack vertically/horizontally)
        attachTapAndDrag(chipModel) {
            val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getString("gemini_model", "auto") ?: "auto"
            val next = modelCycle[(modelCycle.indexOf(current) + 1) % modelCycle.size]
            prefs.edit().putString("gemini_model", next).apply()
            updateChips()
        }

        attachTapAndDrag(chipThinking) {
            val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getString("thinking_level", "LOW") ?: "LOW"
            val next = thinkingCycle[(thinkingCycle.indexOf(current) + 1) % thinkingCycle.size]
            prefs.edit().putString("thinking_level", next).apply()
            updateChips()
        }

        attachTapAndDrag(btnScanScreen) {
            captureAndSolveScreen()
        }

        attachTapAndDrag(btnAskAi) {
            // Use transparent ClipboardActivity so Android 10-15 allows reading clipboard cleanly
            val intent = Intent(this, ClipboardActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            startActivity(intent)
        }

        windowManager.addView(toolbarView, toolbarParams)

        // 2) Separate Answer/Loading Window
        answerView = LayoutInflater.from(this).inflate(R.layout.overlay_answer, null)
        answerParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            touchThroughFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(90)
        }

        loadingPill = answerView.findViewById(R.id.loadingPill)
        answerCard = answerView.findViewById(R.id.answerCard)
        answerScroll = answerView.findViewById(R.id.answerScroll)
        tvAnswerTitle = answerView.findViewById(R.id.tvAnswerTitle)
        tvAnswer = answerView.findViewById(R.id.tvAnswer)
        btnResize = answerView.findViewById(R.id.btnResize)
        btnMinimize = answerView.findViewById(R.id.btnMinimize)
        val answerHeader = answerView.findViewById<LinearLayout>(R.id.answerHeader)
        val btnCloseAnswer = answerView.findViewById<TextView>(R.id.btnCloseAnswer)

        attachHeaderDrag(answerHeader, answerView, answerParams)

        btnResize.setOnClickListener {
            isExpandedSize = !isExpandedSize
            answerScroll.layoutParams = answerScroll.layoutParams.apply {
                height = dp(if (isExpandedSize) 320 else 160)
            }
            answerCard.layoutParams = answerCard.layoutParams.apply {
                width = dp(if (isExpandedSize) 330 else 290)
            }
            btnResize.text = if (isExpandedSize) "⤡" else "⤢"
        }

        btnMinimize.setOnClickListener {
            isMinimized = !isMinimized
            answerScroll.visibility = if (isMinimized) View.GONE else View.VISIBLE
            btnMinimize.text = if (isMinimized) "+" else "−"
        }

        btnCloseAnswer.setOnClickListener {
            detachAnswerWindow()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTapAndDrag(target: View, onTap: () -> Unit) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        target.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = toolbarParams.x
                    initY = toolbarParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    if (moved) {
                        // Gravity is BOTTOM|END, so moving left increases x and moving up increases y
                        toolbarParams.x = (initX - dx).toInt().coerceAtLeast(0)
                        toolbarParams.y = (initY - dy).toInt().coerceAtLeast(0)
                        windowManager.updateViewLayout(toolbarView, toolbarParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onTap()
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachHeaderDrag(target: View, windowView: View, lp: WindowManager.LayoutParams) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        target.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = lp.x
                    initY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = initX + (event.rawX - touchX).toInt()
                    lp.y = initY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(windowView, lp)
                    true
                }
                else -> false
            }
        }
    }

    private fun attachAnswerWindow() {
        if (!answerAttached) {
            windowManager.addView(answerView, answerParams)
            answerAttached = true
        }
    }

    private fun detachAnswerWindow() {
        stopLoadingTimer()
        if (answerAttached) {
            try {
                windowManager.removeView(answerView)
            } catch (_: Exception) {
            }
            answerAttached = false
        }
        loadingPill.visibility = View.GONE
        answerCard.visibility = View.GONE
    }

    private fun updateChips() {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val model = prefs.getString("gemini_model", "auto") ?: "auto"
        val thinking = prefs.getString("thinking_level", "MINIMAL") ?: "MINIMAL"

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
            "LOW" -> "Thấp"
            else -> "Tốc độ"
        }
    }

    private fun readConfig(): GeminiConfig {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        return GeminiConfig(
            apiKey = prefs.getString("gemini_key", "") ?: "",
            model = prefs.getString("gemini_model", "auto") ?: "auto",
            thinkingLevel = prefs.getString("thinking_level", "MINIMAL") ?: "MINIMAL"
        )
    }

    private fun solveTextQuestion(question: String) {
        val cfg = readConfig()
        showLoadingPill()
        executor.execute {
            val result = ApiClient.askText(question, cfg)
            mainHandler.post {
                val title = if (result.ok) "Đáp án (${result.usedLabel})" else "Lỗi"
                showAnswer(title, result.text)
            }
        }
    }

    private fun captureAndSolveScreen() {
        if (mediaProjection == null || imageReader == null) {
            showAnswer(
                "Cần quyền Quét ảnh",
                "Mở app AI Study Overlay → bấm '2. Bật thanh AI (có Quét ảnh)' để cấp quyền chụp màn hình."
            )
            return
        }
        if (isCapturingForScan) return

        // Hide BOTH overlay windows completely so the captured screen is 100% clean underneath
        latestCleanJpeg = null
        toolbarView.visibility = View.INVISIBLE
        if (answerAttached) {
            answerView.visibility = View.INVISIBLE
        }

        // Start accepting the next fresh clean frame right after overlay hides
        mainHandler.postDelayed({
            isCapturingForScan = true
            waitForFreshFrame(attemptsLeft = 12)
        }, 90)
    }

    private fun waitForFreshFrame(attemptsLeft: Int) {
        val captured = latestCleanJpeg
        if (captured != null || attemptsLeft <= 0) {
            isCapturingForScan = false
            toolbarView.visibility = View.VISIBLE
            if (answerAttached) {
                answerView.visibility = View.VISIBLE
            }

            if (captured == null) {
                showAnswer(
                    "Lỗi chụp",
                    "Chưa nhận được khung hình mới. Hãy cuộn nhẹ màn hình rồi bấm 'Quét ảnh' lại."
                )
                return
            }

            val cfg = readConfig()
            showLoadingPill()
            executor.execute {
                val result = ApiClient.askImage(captured, cfg)
                mainHandler.post {
                    val title = if (result.ok) "Đáp án (${result.usedLabel})" else "Lỗi"
                    showAnswer(title, result.text)
                }
            }
        } else {
            mainHandler.postDelayed({
                waitForFreshFrame(attemptsLeft - 1)
            }, 35)
        }
    }

    private fun showLoadingPill() {
        stopLoadingTimer()
        attachAnswerWindow()
        answerCard.visibility = View.GONE
        loadingPill.visibility = View.VISIBLE
        loadingStartMs = System.currentTimeMillis()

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

    private fun stopLoadingTimer() {
        loadingRunnable?.let { mainHandler.removeCallbacks(it) }
        loadingRunnable = null
    }

    private fun showAnswer(title: String, body: String) {
        stopLoadingTimer()
        attachAnswerWindow()
        loadingPill.visibility = View.GONE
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
        detachAnswerWindow()
        synchronized(captureLock) {
            releaseMediaProjectionLocked()
        }
        captureThread?.quitSafely()
        executor.shutdownNow()
        if (::toolbarView.isInitialized && toolbarView.isAttachedToWindow) {
            windowManager.removeView(toolbarView)
        }
    }

    companion object {
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val ACTION_SOLVE_CLIPBOARD = "com.example.aistudyoverlay.ACTION_SOLVE_CLIPBOARD"
        const val EXTRA_CLIPBOARD_TEXT = "extra_clipboard_text"
    }
}
