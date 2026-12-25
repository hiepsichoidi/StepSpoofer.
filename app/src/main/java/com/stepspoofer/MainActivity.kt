package com.stepspoofer

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        const val PREFS_NAME = "step_prefs"
        const val KEY_MIN_DELAY_MS = "min_delay_ms"
        const val KEY_MAX_DELAY_MS = "max_delay_ms"
        const val DEFAULT_MIN_DELAY_MS = 360L
        const val DEFAULT_MAX_DELAY_MS = 425L
    }

    private fun openPrefs(): SharedPreferences {
        return try {
            @Suppress("DEPRECATION")
            getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
        } catch (_: SecurityException) {
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = openPrefs()
        val currentMin = prefs.getLong(KEY_MIN_DELAY_MS, DEFAULT_MIN_DELAY_MS)
        val currentMax = prefs.getLong(KEY_MAX_DELAY_MS, DEFAULT_MAX_DELAY_MS)

        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(this).apply {
            text = "StepSpoofer Settings"
            textSize = 20f
        }

        val hint = TextView(this).apply {
            text = "Thời gian giữa mỗi bước (ms). Số càng nhỏ chạy càng nhanh:\n" +
                "• ~340 ms ≈ pace 5:17\n" +
                "• ~360–425 ms ≈ pace 6:00–8:00\n" +
                "• ~460 ms ≈ pace 9:20"
            textSize = 14f
            setPadding(0, pad / 2, 0, pad)
        }

        val minLabel = TextView(this).apply { text = "Min delay (ms/bước):" }
        val minInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentMin.toString())
        }

        val maxLabel = TextView(this).apply {
            text = "Max delay (ms/bước):"
            setPadding(0, pad / 2, 0, 0)
        }
        val maxInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentMax.toString())
        }

        val statusText = TextView(this).apply {
            setPadding(0, pad / 2, 0, pad / 2)
        }

        fun updateStatus(minMs: Long, maxMs: Long) {
            val minSpm = (60_000.0 / maxMs).toInt()
            val maxSpm = (60_000.0 / minMs).toInt()
            statusText.text = "Nhịp bước hiện tại: $minSpm – $maxSpm bước/phút"
        }
        updateStatus(currentMin, currentMax)

        val saveBtn = Button(this).apply {
            text = "Lưu cấu hình"
            setOnClickListener {
                val minVal = minInput.text.toString().toLongOrNull()
                val maxVal = maxInput.text.toString().toLongOrNull()
                if (minVal == null || maxVal == null || minVal < 100L || maxVal < minVal) {
                    Toast.makeText(
                        this@MainActivity,
                        "Nhập số hợp lệ (Min >= 100 và Max >= Min)",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                prefs.edit()
                    .putLong(KEY_MIN_DELAY_MS, minVal)
                    .putLong(KEY_MAX_DELAY_MS, maxVal)
                    .apply()
                updateStatus(minVal, maxVal)
                Toast.makeText(
                    this@MainActivity,
                    "Đã lưu ($minVal - $maxVal ms). Có hiệu lực ngay!",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val resetBtn = Button(this).apply {
            text = "Mặc định (360 - 425 ms)"
            setOnClickListener {
                minInput.setText(DEFAULT_MIN_DELAY_MS.toString())
                maxInput.setText(DEFAULT_MAX_DELAY_MS.toString())
                prefs.edit()
                    .putLong(KEY_MIN_DELAY_MS, DEFAULT_MIN_DELAY_MS)
                    .putLong(KEY_MAX_DELAY_MS, DEFAULT_MAX_DELAY_MS)
                    .apply()
                updateStatus(DEFAULT_MIN_DELAY_MS, DEFAULT_MAX_DELAY_MS)
                Toast.makeText(this@MainActivity, "Đã đặt lại mặc định", Toast.LENGTH_SHORT).show()
            }
        }

        root.addView(title)
        root.addView(hint)
        root.addView(minLabel)
        root.addView(minInput)
        root.addView(maxLabel)
        root.addView(maxInput)
        root.addView(statusText)
        root.addView(saveBtn)
        root.addView(resetBtn)

        setContentView(root)
    }
}
