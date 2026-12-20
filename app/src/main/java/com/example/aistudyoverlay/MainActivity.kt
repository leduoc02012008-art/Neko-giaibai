package com.example.aistudyoverlay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val btnPermission = findViewById<Button>(R.id.btnPermission)
        val btnToggleOverlay = findViewById<Button>(R.id.btnToggleOverlay)
        val btnStopOverlay = findViewById<Button>(R.id.btnStopOverlay)
        tvStatus = findViewById(R.id.tvStatus)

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

        btnToggleOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                tvStatus.text = "Hãy cấp quyền ở bước 1 trước."
                return@setOnClickListener
            }
            val intent = Intent(this, OverlayService::class.java)
            ContextCompat.startForegroundService(this, intent)
            tvStatus.text = "Đã bật bong bóng AI. Bạn có thể thu nhỏ app này."
        }

        btnStopOverlay.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            tvStatus.text = "Đã tắt bong bóng AI."
        }
    }

    override fun onResume() {
        super.onResume()
        val hasPerm = Settings.canDrawOverlays(this)
        tvStatus.text = if (hasPerm) {
            "Sẵn sàng: Đã cấp quyền hiển thị trên ứng dụng khác."
        } else {
            "Chưa cấp quyền hiển thị trên ứng dụng khác."
        }
    }
}
