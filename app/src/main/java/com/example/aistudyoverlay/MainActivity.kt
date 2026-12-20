package com.example.aistudyoverlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var etGeminiKey: EditText
    private lateinit var spinnerModel: Spinner
    private lateinit var spinnerThinking: Spinner

    private val modelValues = listOf("auto", "gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash")
    private val modelLabels = listOf("Auto nhanh (3.5L → 3.6 → 3.8)", "gemini-3.5-flash-lite (siêu nhanh)", "gemini-3.6-flash", "gemini-3.8-flash (kỹ nhất)")

    private val thinkingValues = listOf("MINIMAL", "LOW", "MEDIUM", "HIGH")
    private val thinkingLabels = listOf("Siêu tốc (1–3s)", "Thấp (2–5s)", "Vừa", "Cao (chậm hơn)")

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            savePrefs()
            val intent = Intent(this, OverlayService::class.java).apply {
                putExtra(OverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(OverlayService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
            tvStatus.text = "Đã bật thanh AI (có Quét ảnh). Bạn có thể thu nhỏ app này."
        } else {
            tvStatus.text = "Chưa cấp quyền chụp màn hình."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        etGeminiKey = findViewById(R.id.etGeminiKey)
        spinnerModel = findViewById(R.id.spinnerModel)
        spinnerThinking = findViewById(R.id.spinnerThinking)

        val btnSaveApi = findViewById<Button>(R.id.btnSaveApi)
        val btnPermission = findViewById<Button>(R.id.btnPermission)
        val btnStartWithScan = findViewById<Button>(R.id.btnStartWithScan)
        val btnStartNoScan = findViewById<Button>(R.id.btnStartNoScan)
        val btnStopOverlay = findViewById<Button>(R.id.btnStopOverlay)

        spinnerModel.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, modelLabels)
        spinnerThinking.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, thinkingLabels)

        loadPrefs()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }

        btnSaveApi.setOnClickListener {
            savePrefs()
            Toast.makeText(this, "Đã lưu Gemini API Key!", Toast.LENGTH_SHORT).show()
            tvStatus.text = "Đã lưu cài đặt Gemini."
        }

        btnPermission.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } else {
                tvStatus.text = "Đã có quyền hiển thị trên ứng dụng khác."
            }
        }

        btnStartWithScan.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                tvStatus.text = "Hãy cấp quyền ở bước 1 trước."
                return@setOnClickListener
            }
            savePrefs()
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
        }

        btnStartNoScan.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                tvStatus.text = "Hãy cấp quyền ở bước 1 trước."
                return@setOnClickListener
            }
            savePrefs()
            ContextCompat.startForegroundService(this, Intent(this, OverlayService::class.java))
            tvStatus.text = "Đã bật thanh AI (chế độ Hỏi AI từ bộ nhớ tạm)."
        }

        btnStopOverlay.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            tvStatus.text = "Đã tắt thanh AI."
        }
    }

    override fun onResume() {
        super.onResume()
        if (!Settings.canDrawOverlays(this)) {
            tvStatus.text = "Chưa cấp quyền hiển thị trên ứng dụng khác (bước 1)."
        }
    }

    private fun loadPrefs() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val model = prefs.getString("gemini_model", "auto") ?: "auto"
        val thinking = prefs.getString("thinking_level", "MINIMAL") ?: "MINIMAL"

        etGeminiKey.setText(prefs.getString("gemini_key", ""))
        spinnerModel.setSelection(modelValues.indexOf(model).coerceAtLeast(0))
        spinnerThinking.setSelection(thinkingValues.indexOf(thinking).coerceAtLeast(0))
    }

    private fun savePrefs() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("gemini_key", etGeminiKey.text.toString().trim())
            .putString("gemini_model", modelValues[spinnerModel.selectedItemPosition])
            .putString("thinking_level", thinkingValues[spinnerThinking.selectedItemPosition])
            .apply()
    }

    companion object {
        const val PREFS_NAME = "ai_overlay_prefs"
    }
}
