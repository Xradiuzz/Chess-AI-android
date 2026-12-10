package com.xradiuzz.chessai

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class ChessOverlayService : Service() {
    private lateinit var wm: WindowManager
    private var bubble: View? = null
    private var panel: View? = null
    private var boardView: TextView? = null
    private var boardSize = 264
    private var expanded = false
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams
    private lateinit var boardParams: LinearLayout.LayoutParams

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        showBubble()
    }

    private fun rounded(color: Int, radius: Float, stroke: Int = Color.TRANSPARENT) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
            if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
        }

    private fun overlayParams(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(18); y = dp(220) }

    private fun showBubble() {
        val b = TextView(this).apply {
            text = "♟"
            textSize = 27f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(38, 53, 44), dp(29).toFloat(), Color.rgb(184, 243, 107))
            elevation = dp(8).toFloat()
        }
        bubbleParams = overlayParams(dp(58), dp(58))
        b.setOnTouchListener(DragListener(bubbleParams) { togglePanel() })
        bubble = b
        wm.addView(b, bubbleParams)
    }

    private fun togglePanel() {
        if (expanded) {
            panel?.let { runCatching { wm.removeView(it) } }
            panel = null
            boardView = null
            expanded = false
        } else {
            showPanel()
            expanded = true
        }
    }

    private fun showPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            background = rounded(Color.rgb(16, 23, 31), dp(20).toFloat(), Color.rgb(62, 78, 68))
            elevation = dp(12).toFloat()
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "CHESS AI  ·  LIVE COACH"
            textSize = 12f
            setTextColor(Color.rgb(184, 243, 107))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }
        val close = TextView(this).apply {
            text = "×"
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(38, 47, 57), dp(18).toFloat())
            setOnClickListener { togglePanel() }
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(40), 1f))
        header.addView(close, LinearLayout.LayoutParams(dp(38), dp(38)))
        root.addView(header)

        val board = TextView(this).apply {
            text = "♜ ♞ ♝ ♛ ♚ ♝ ♞ ♜\n♟ ♟ ♟ ♟ ♟ ♟ ♟ ♟\n· · · · · · · ·\n· · · · · · · ·\n· · · · · · · ·\n· · · · · · · ·\n♙ ♙ ♙ ♙ ♙ ♙ ♙ ♙\n♖ ♘ ♗ ♕ ♔ ♗ ♘ ♖"
            textSize = 22f
            gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(50, 67, 59), dp(10).toFloat())
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        boardParams = LinearLayout.LayoutParams(dp(boardSize), dp(boardSize)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(5)
        }
        root.addView(board, boardParams)
        boardView = board

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        val smaller = control("−") { resizeBoard(-24) }
        val sizeLabel = TextView(this).apply {
            text = "РАЗМЕР"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }
        val larger = control("+") { resizeBoard(24) }
        controls.addView(smaller, LinearLayout.LayoutParams(dp(46), dp(38)))
        controls.addView(sizeLabel, LinearLayout.LayoutParams(dp(90), dp(38)))
        controls.addView(larger, LinearLayout.LayoutParams(dp(46), dp(38)))
        root.addView(controls)

        val move = TextView(this).apply {
            text = "ОЖИДАНИЕ РАСПОЗНАВАНИЯ\nЗахват экрана и распознавание ещё не подключены"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(0, dp(10), 0, dp(2))
        }
        root.addView(move)

        val panelWidth = boardSize + 24
        panelParams = overlayParams(dp(panelWidth), WindowManager.LayoutParams.WRAP_CONTENT)
        panelParams.x = dp(8)
        panelParams.y = dp(290)
        panel = root
        // Drag the panel by touching the board; the board remains usable as a compact handle.
        board.setOnTouchListener(PanelDragListener(root, panelParams))
        wm.addView(root, panelParams)
    }

    private fun control(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 23f
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(184, 243, 107))
        background = rounded(Color.rgb(38, 49, 59), dp(12).toFloat())
        setOnClickListener { action() }
    }

    private fun resizeBoard(delta: Int) {
        boardSize = (boardSize + delta).coerceIn(168, 320)
        val board = boardView ?: return
        boardParams.width = dp(boardSize)
        boardParams.height = dp(boardSize)
        board.layoutParams = boardParams
        panelParams.width = dp(boardSize + 24)
        panel?.let { wm.updateViewLayout(it, panelParams) }
    }

    private inner class PanelDragListener(
        private val target: View,
        private val params: WindowManager.LayoutParams
    ) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - touchX).toInt()
                    params.y = startY + (event.rawY - touchY).toInt()
                    runCatching { wm.updateViewLayout(target, params) }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
            }
            return true
        }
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
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) + abs(dy) > dp(5)) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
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
        panel = null
        bubble = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
