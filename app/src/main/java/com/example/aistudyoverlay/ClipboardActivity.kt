package com.example.aistudyoverlay

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * Tiny transparent activity that briefly gains window focus so Android 10-15
 * permits reading ClipboardManager.primaryClip reliably when user taps "Hỏi AI".
 */
class ClipboardActivity : Activity() {

    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Zero layout needed; stays fully transparent and finishes right after focus
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !handled) {
            handled = true
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = try {
                cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: ""
            } catch (_: Exception) {
                ""
            }
            val intent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_SOLVE_CLIPBOARD
                putExtra(OverlayService.EXTRA_CLIPBOARD_TEXT, text)
            }
            startService(intent)
            finish()
            overridePendingTransition(0, 0)
        }
    }
}
