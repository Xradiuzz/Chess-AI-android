package com.xradiuzz.chessai

import android.app.Service
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class ChessOverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var panel: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (panel != null) return START_STICKY
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 12, 16, 12)
            setBackgroundColor(0xEE101820.toInt())
        }
        root.addView(TextView(this).apply {
            text = "CHESS AI  •  LIVE"
            textSize = 14f
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = "Оверлей активен"
            textSize = 12f
            setTextColor(0xFF9FB3C8.toInt())
        })
        root.addView(TextView(this).apply {
            text = "Ожидание распознавания доски и позиции…"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(0, 8, 0, 8)
        })
        root.addView(ArrowPreview(this))
        root.addView(TextView(this).apply {
            text = "Закрыть ×"
            textSize = 13f
            setTextColor(0xFFFFB4A9.toInt())
            setOnClickListener { stopSelf() }
            setPadding(0, 8, 0, 0)
        })
        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 16
            y = 180
        }
        panel = root
        windowManager?.addView(root, params)
        return START_STICKY
    }

    override fun onDestroy() {
        try { panel?.let { windowManager?.removeView(it) } } catch (_: Exception) { }
        panel = null
        windowManager = null
        super.onDestroy()
    }

    private class ArrowPreview(context: android.content.Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF65D68A.toInt()
            strokeWidth = 7f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val y = height / 2f
            val path = Path().apply {
                moveTo(width * .18f, y)
                lineTo(width * .78f, y)
                lineTo(width * .63f, y - 14f)
                moveTo(width * .78f, y)
                lineTo(width * .63f, y + 14f)
            }
            canvas.drawPath(path, paint)
        }
    }
}