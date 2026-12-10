package com.xradiuzz.chessai

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.provider.Settings
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var fenInput: EditText
    private val captureRequestCode = 4101
    private val overlayRequestCode = 4102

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
        else registerReceiver(captureReceiver, filter)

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
            text = "Готов к работе офлайн"
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 16)
        }
        root.addView(status, matchWrap())
        root.addView(Button(this).apply {
            text = "Открыть Chess.com с оверлеем"
            setOnClickListener { startChessExperience() }
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "Сделать снимок экрана"
            setOnClickListener { requestScreenCapture() }
        }, matchWrap())

        fenInput = EditText(this).apply {
            setText("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF9EADBA.toInt())
            hint = "FEN позиции"
            textSize = 13f
            setSingleLine(false)
        }
        root.addView(fenInput, matchWrap())
        root.addView(Button(this).apply {
            text = "Анализировать позицию локально"
            setOnClickListener { analyzePosition() }
        }, matchWrap())

        details = TextView(this).apply {
            text = "Снимки сохраняются во внутреннем хранилище приложения. Stockfish будет работать локально, без интернет-запросов."
            textSize = 13f
            setTextColor(0xFF9EADBA.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 22, 0, 18)
        }
        root.addView(details, matchWrap())
        root.addView(TextView(this).apply {
            text = "Этапы обработки:\\n1. Захват кадра после системного разрешения.\\n2. Определение границ доски и 64 клеток.\\n3. Распознавание фигур и построение FEN.\\n4. Анализ FEN локальным Stockfish."
            textSize = 14f
            setTextColor(0xFFD4DCE5.toInt())
            setPadding(0, 10, 0, 0)
        }, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
        if (Settings.canDrawOverlays(this)) {
            status.post { startChessExperience() }
        } else {
            status.text = "Для плавающего окна разреши отображение поверх других приложений."
        }
    }

    private fun startChessExperience() {
        if (!Settings.canDrawOverlays(this)) {
            val permissionIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(permissionIntent, overlayRequestCode)
            status.text = "Разреши Chess AI показываться поверх других приложений."
            return
        }
        try {
            startService(Intent(this, ChessOverlayService::class.java))
            val chessIntent = packageManager.getLaunchIntentForPackage("com.chess")
                ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://www.chess.com/play/online"))
            chessIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(chessIntent)
            status.text = "Chess.com открыт. Плавающая панель запущена."
        } catch (error: Exception) {
            status.text = "Не удалось открыть Chess.com: " + (error.message ?: "ошибка")
        }
    }

    private fun analyzePosition() {
        val fen = fenInput.text.toString().trim()
        if (!FenValidator.isValid(fen)) {
            status.text = "Некорректный FEN. Проверь 8 рядов доски и поля FEN."
            return
        }
        status.text = "Stockfish анализирует позицию на устройстве…"
        Thread {
            val result = try {
                StockfishEngine(this).analyze(fen, 16)
            } catch (error: Exception) {
                "Ошибка движка: " + (error.message ?: "неизвестно")
            }
            runOnUiThread {
                details.text = result
                status.text = "Локальный анализ завершён."
            }
        }.start()
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun requestScreenCapture() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), captureRequestCode)
    }

    @Deprecated("Compatibility callback for the initial project.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == overlayRequestCode) {
            if (Settings.canDrawOverlays(this)) startChessExperience()
            else status.text = "Разрешение на плавающее окно не выдано."
            return
        }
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
        else startService(serviceIntent)
    }

    override fun onDestroy() {
        try { unregisterReceiver(captureReceiver) } catch (_: IllegalArgumentException) { }
        super.onDestroy()
    }
}