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
    private lateinit var spinnerProvider: Spinner
    private lateinit var spinnerModel: Spinner
    private lateinit var spinnerThinking: Spinner
    private lateinit var etGeminiKey: EditText
    private lateinit var etOpenRouterKey: EditText
    private lateinit var etGroqKey: EditText
    private lateinit var etMistralKey: EditText

    private val providerValues = listOf("gemini", "openrouter", "groq", "mistral")
    private val providerLabels = listOf("Gemini", "OpenRouter", "Groq", "Mistral")

    private val modelValues = listOf("auto", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite")
    private val modelLabels = listOf("Auto (3.8 -> 3.6 -> 3.5L)", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite")

    private val thinkingValues = listOf("LOW", "MEDIUM", "HIGH")
    private val thinkingLabels = listOf("Thấp (nhanh)", "Vừa", "Cao (kỹ)")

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
            tvStatus.text = "Đã bật bong bóng AI (có hỗ trợ Quét ảnh)."
        } else {
            tvStatus.text = "Bạn chưa cấp quyền chụp màn hình. Vẫn có thể dùng nút 'Bật (chỉ Dán/Web)'."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        spinnerProvider = findViewById(R.id.spinnerProvider)
        spinnerModel = findViewById(R.id.spinnerModel)
        spinnerThinking = findViewById(R.id.spinnerThinking)
        etGeminiKey = findViewById(R.id.etGeminiKey)
        etOpenRouterKey = findViewById(R.id.etOpenRouterKey)
        etGroqKey = findViewById(R.id.etGroqKey)
        etMistralKey = findViewById(R.id.etMistralKey)

        val btnPermission = findViewById<Button>(R.id.btnPermission)
        val btnStartWithScan = findViewById<Button>(R.id.btnStartWithScan)
        val btnStartNoScan = findViewById<Button>(R.id.btnStartNoScan)
        val btnStopOverlay = findViewById<Button>(R.id.btnStopOverlay)
        val btnSaveApi = findViewById<Button>(R.id.btnSaveApi)

        spinnerProvider.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, providerLabels)
        spinnerModel.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, modelLabels)
        spinnerThinking.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, thinkingLabels)

        loadPrefs()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }

        btnPermission.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                tvStatus.text = "Đã có quyền hiển thị trên ứng dụng khác."
            }
        }

        btnSaveApi.setOnClickListener {
            savePrefs()
            Toast.makeText(this, "Đã lưu cài đặt API!", Toast.LENGTH_SHORT).show()
            tvStatus.text = "Đã lưu cài đặt API."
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
            val intent = Intent(this, OverlayService::class.java)
            ContextCompat.startForegroundService(this, intent)
            tvStatus.text = "Đã bật bong bóng AI (chế độ Dán & Giải / Web)."
        }

        btnStopOverlay.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            tvStatus.text = "Đã tắt bong bóng AI."
        }
    }

    override fun onResume() {
        super.onResume()
        val hasPerm = Settings.canDrawOverlays(this)
        if (!hasPerm) {
            tvStatus.text = "Chưa cấp quyền hiển thị trên ứng dụng khác (bước 1)."
        }
    }

    private fun loadPrefs() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val provider = prefs.getString("provider", "gemini") ?: "gemini"
        val model = prefs.getString("gemini_model", "auto") ?: "auto"
        val thinking = prefs.getString("thinking_level", "LOW") ?: "LOW"

        spinnerProvider.setSelection(providerValues.indexOf(provider).coerceAtLeast(0))
        spinnerModel.setSelection(modelValues.indexOf(model).coerceAtLeast(0))
        spinnerThinking.setSelection(thinkingValues.indexOf(thinking).coerceAtLeast(0))

        etGeminiKey.setText(prefs.getString("gemini_key", ""))
        etOpenRouterKey.setText(prefs.getString("openrouter_key", ""))
        etGroqKey.setText(prefs.getString("groq_key", ""))
        etMistralKey.setText(prefs.getString("mistral_key", ""))
    }

    private fun savePrefs() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("provider", providerValues[spinnerProvider.selectedItemPosition])
            .putString("gemini_model", modelValues[spinnerModel.selectedItemPosition])
            .putString("thinking_level", thinkingValues[spinnerThinking.selectedItemPosition])
            .putString("gemini_key", etGeminiKey.text.toString().trim())
            .putString("openrouter_key", etOpenRouterKey.text.toString().trim())
            .putString("groq_key", etGroqKey.text.toString().trim())
            .putString("mistral_key", etMistralKey.text.toString().trim())
            .apply()
    }

    companion object {
        const val PREFS_NAME = "ai_overlay_prefs"
    }
}
