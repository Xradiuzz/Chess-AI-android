package com.xradiuzz.chessai

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var details: TextView
    private val captureRequestCode = 4101

    private val captureReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            status.text = intent?.getStringExtra(ScreenCaptureService.EXTRA_MESSAGE) ?: return
            val path = intent.getStringExtra(ScreenCaptureService.EXTRA_PATH)
            if (path != null) details.text = "Снимок сохранён локально:\\n" + path
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val filter = IntentFilter(ScreenCaptureService.ACTION_CAPTURE_RESULT)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(captureReceiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(captureReceiver, filter)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 36, 24, 24)
            setBackgroundColor(0xFF101820.toInt())
        }
        root.addView(TextView(this).apply {
            text = "CHESS AI"
            textSize = 30f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "Автономный шахматный анализатор"
            textSize = 16f
            setTextColor(0xFFB8C7D9.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 22)
        }, matchWrap())

        status = TextView(this).apply {
            text = "Готов к захвату экрана"
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 16)
        }
        root.addView(status, matchWrap())
        root.addView(Button(this).apply {
            text = "Сделать снимок экрана"
            setOnClickListener { requestScreenCapture() }
        }, matchWrap())

        details = TextView(this).apply {
            text = "Снимки сохраняются только во внутреннем хранилище приложения. Интернет для этой операции не требуется."
            textSize = 13f
            setTextColor(0xFF9EADBA.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 22, 0, 18)
        }
        root.addView(details, matchWrap())
        root.addView(TextView(this).apply {
            text = "Этапы локальной обработки\\n1. Захват кадра после системного разрешения.\\n2. Определение границ доски и 64 клеток.\\n3. Распознавание фигур и построение FEN.\\n4. Анализ FEN локальным Stockfish.\\n\\nПодсказки предназначены для обучения и анализа после партии."
            textSize = 14f
            setTextColor(0xFFD4DCE5.toInt())
            setPadding(0, 10, 0, 0)
        }, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun requestScreenCapture() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), captureRequestCode)
    }

    @Deprecated("Compatibility callback for the initial project.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != captureRequestCode) return
        if (resultCode != RESULT_OK || data == null) {
            status.text = "Разрешение на захват не предоставлено."
            return
        }
        status.text = "Разрешение получено. Создаю снимок…"
        val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent) else startService(serviceIntent)
    }

    override fun onDestroy() {
        try { unregisterReceiver(captureReceiver) } catch (_: IllegalArgumentException) { }
        super.onDestroy()
    }
}