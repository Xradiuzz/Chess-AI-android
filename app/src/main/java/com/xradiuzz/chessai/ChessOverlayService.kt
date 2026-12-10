package com.xradiuzz.chessai

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class ChessOverlayService : Service() {
    private lateinit var wm: WindowManager
    private var bubble: View? = null
    private var panel: View? = null
    private var expanded = false
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        showBubble()
    }

    private fun overlayParams(width: Int, height: Int, gravity: Int = Gravity.TOP or Gravity.START) =
        WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { this.gravity = gravity; x = 24; y = 220 }

    private fun showBubble() {
        val b = TextView(this).apply {
            text = "♟"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(45, 59, 49))
            elevation = 12f
        }
        bubbleParams = overlayParams(dp(58), dp(58))
        b.setOnTouchListener(DragListener(bubbleParams) { togglePanel() })
        bubble = b
        wm.addView(b, bubbleParams)
    }

    private fun togglePanel() {
        if (expanded) {
            panel?.let { wm.removeView(it) }
            panel = null
            expanded = false
        } else {
            showPanel()
            expanded = true
        }
    }

    private fun showPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            setBackgroundColor(Color.rgb(18, 25, 33))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply {
            text = "CHESS AI  ·  LIVE COACH"
            textSize = 12f
            setTextColor(Color.rgb(184, 243, 107))
            typeface = Typeface.DEFAULT_BOLD
        }
        val close = Button(this).apply {
            text = "×"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { togglePanel() }
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(40), 1f))
        header.addView(close, LinearLayout.LayoutParams(dp(44), dp(40)))
        root.addView(header)
        val board = TextView(this).apply {
            text = "♜ ♞ ♝ ♛ ♚ ♝ ♞ ♜\n♟ ♟ ♟ ♟ ♟ ♟ ♟ ♟\n· · · · · · · ·\n· · · · · · · ·\n· · · · · · · ·\n· · · · · · · ·\n♙ ♙ ♙ ♙ ♙ ♙ ♙ ♙\n♖ ♘ ♗ ♕ ♔ ♗ ♘ ♖"
            textSize = 22f
            gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(50, 67, 59))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        root.addView(board, LinearLayout.LayoutParams(dp(286), dp(286)))
        val move = TextView(this).apply {
            text = "ОЖИДАНИЕ РАСПОЗНАВАНИЯ\nДемо-позиция · анализ ещё не подключён"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(0, dp(12), 0, dp(4))
        }
        root.addView(move)
        panelParams = overlayParams(dp(318), WindowManager.LayoutParams.WRAP_CONTENT)
        panelParams.x = dp(8)
        panelParams.y = dp(290)
        panel = root
        wm.addView(root, panelParams)
    }

    private inner class DragListener(
        private val params: WindowManager.LayoutParams,
        private val click: () -> Unit
    ) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = event.rawX; touchY = event.rawY
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) + abs(dy) > dp(5)) moved = true
                    params.x = startX + dx; params.y = startY + dy
                    wm.updateViewLayout(v, params)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) click()
                    return true
                }
            }
            return true
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    override fun onDestroy() {
        panel?.let { runCatching { wm.removeView(it) } }
        bubble?.let { runCatching { wm.removeView(it) } }
        panel = null; bubble = null
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
