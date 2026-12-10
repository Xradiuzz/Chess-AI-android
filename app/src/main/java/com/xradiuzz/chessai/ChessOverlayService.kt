package com.xradiuzz.chessai

import android.app.Service
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class ChessOverlayService : Service() {
    private lateinit var wm: WindowManager
    private var panel: View? = null
    private var bubble: TextView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (panel == null && bubble == null) showPanel()
        return START_STICKY
    }

    private fun baseParams(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.END; x = 18; y = 150 }

    private fun showPanel() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 12, 14, 12)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xF21A242D.toInt()); cornerRadius = 22f
                setStroke(1, 0xFF526575.toInt())
            }
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(2, 2, 0, 8)
        }
        header.addView(TextView(this).apply {
            text = "♟  CHESS AI  ·  LIVE"
            textSize = 13f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(action("—") { minimize() })
        header.addView(action("×") { stopSelf() })
        root.addView(header)
        root.addView(BoardPreview(this), LinearLayout.LayoutParams(260, 260))
        root.addView(TextView(this).apply {
            text = "РЕКОМЕНДАЦИЯ"
            textSize = 10f; setTextColor(0xFF91A7B8.toInt())
            setPadding(2, 10, 0, 3)
        })
        root.addView(TextView(this).apply {
            text = "Ход пока не распознан"
            textSize = 15f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "Фигура: —     Откуда: —     Куда: —\nОценка: —     Альтернативы: —"
            textSize = 11f; setTextColor(0xFFB8C7D9.toInt()); setPadding(2, 5, 0, 2)
        })
        val params = baseParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        panelParams = params
        panel = root
        wm.addView(root, params)
        header.setOnTouchListener(DragTouch(params, { wm.updateViewLayout(root, params) }))
    }

    private fun action(label: String, click: () -> Unit) = TextView(this).apply {
        text = label; textSize = 19f; gravity = Gravity.CENTER
        setTextColor(Color.WHITE); setPadding(12, 2, 12, 2)
        setOnClickListener { click() }
    }

    private fun minimize() {
        val old = panel ?: return
        try { wm.removeView(old) } catch (_: Exception) { }
        panel = null
        val icon = TextView(this).apply {
            text = "♟"; textSize = 25f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xF21A242D.toInt()); setStroke(2, 0xFF65D68A.toInt())
            }
            setOnClickListener { restore() }
        }
        val params = baseParams(58, 58)
        bubbleParams = params
        bubble = icon
        wm.addView(icon, params)
        icon.setOnTouchListener(DragTouch(params, { wm.updateViewLayout(icon, params) }) { restore() })
    }

    private fun restore() {
        val old = bubble ?: return
        try { wm.removeView(old) } catch (_: Exception) { }
        bubble = null
        showPanel()
    }

    override fun onDestroy() {
        try { panel?.let { wm.removeView(it) } } catch (_: Exception) { }
        try { bubble?.let { wm.removeView(it) } } catch (_: Exception) { }
        panel = null; bubble = null
        super.onDestroy()
    }

    private class DragTouch(
        private val params: WindowManager.LayoutParams,
        private val moved: () -> Unit,
        private val onTap: (() -> Unit)? = null
    ) : View.OnTouchListener {
        private var downX = 0f; private var downY = 0f
        private var startX = 0; private var startY = 0
        private var dragged = false
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    dragged = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.abs(event.rawX - downX) > 8f || kotlin.math.abs(event.rawY - downY) > 8f) dragged = true
                    params.x = (startX + downX - event.rawX).toInt()
                    params.y = (startY + event.rawY - downY).toInt()
                    moved(); return true
                }
                MotionEvent.ACTION_UP -> { if (!dragged) onTap?.invoke(); return true }
            }
            return false
        }
    }

    private class BoardPreview(context: android.content.Context) : View(context) {
        private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD8D0BC.toInt() }
        private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF657C70.toInt() }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF17232B.toInt(); textSize = 25f; textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cell = minOf(width, height) / 8f
            for (r in 0..7) for (c in 0..7) {
                val p = if ((r + c) % 2 == 0) light else dark
                canvas.drawRect(c * cell, r * cell, (c + 1) * cell, (r + 1) * cell, p)
            }
            val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF26343B.toInt(); textSize = 12f; textAlign = Paint.Align.CENTER
            }
            canvas.drawText("Доска появится после распознавания", width / 2f, height / 2f, hint)
        }
    }
}