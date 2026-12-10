package com.xradiuzz.chessai

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Transparent, non-touchable projection over the live chessboard. */
class ChessMoveProjectionView(context: Context) : View(context) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(184, 243, 107); strokeWidth = 9f; style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        setShadowLayer(7f, 0f, 2f, Color.BLACK)
    }
    private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(184, 243, 107); style = Paint.Style.FILL
        setShadowLayer(7f, 0f, 2f, Color.BLACK)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 34f; isFakeBoldText = true
        setShadowLayer(5f, 0f, 2f, Color.BLACK)
    }
    @Volatile private var boardLeft = 0
    @Volatile private var boardTop = 0
    @Volatile private var boardSide = 0
    @Volatile private var flipped = false
    @Volatile private var move: String? = null
    @Volatile private var placement: String? = null

    fun setBoard(left: Int, top: Int, side: Int, isFlipped: Boolean) {
        boardLeft = left; boardTop = top; boardSide = side; flipped = isFlipped
        invalidate()
    }
    fun setMove(uci: String?, currentPlacement: String?) {
        move = uci; placement = currentPlacement
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val uci = move ?: return
        val side = boardSide.toFloat()
        if (uci.length < 4 || side <= 0f) return
        val cell = side / 8f
        fun center(square: String): Pair<Float, Float> {
            val file = square[0] - 'a'
            val rank = square[1].digitToInt()
            val x = if (flipped) 7 - file else file
            val y = if (flipped) rank - 1 else 8 - rank
            return Pair(boardLeft + (x + .5f) * cell, boardTop + (y + .5f) * cell)
        }
        val (sx, sy) = center(uci.substring(0, 2))
        val (ex, ey) = center(uci.substring(2, 4))
        val dx = ex - sx; val dy = ey - sy
        val angle = atan2(dy, dx)
        val inset = cell * .18f
        val endX = ex - cos(angle) * inset
        val endY = ey - sin(angle) * inset
        canvas.drawLine(sx, sy, endX, endY, line)
        val arrow = Path().apply {
            val length = cell * .32f
            val spread = cell * .20f
            moveTo(ex, ey)
            lineTo(ex - cos(angle) * length + cos(angle + Math.PI.toFloat()/2) * spread,
                ey - sin(angle) * length + sin(angle + Math.PI.toFloat()/2) * spread)
            lineTo(ex - cos(angle) * length - cos(angle + Math.PI.toFloat()/2) * spread,
                ey - sin(angle) * length - sin(angle + Math.PI.toFloat()/2) * spread)
            close()
        }
        canvas.drawPath(arrow, head)
        val piece = pieceAt(placement, uci.substring(0, 2))
        val pieceName = when (piece?.lowercaseChar()) {
            'p' -> "Пешка"; 'n' -> "Конь"; 'b' -> "Слон"; 'r' -> "Ладья"; 'q' -> "Ферзь"; 'k' -> "Король"
            else -> "Ход"
        }
        val text = "$pieceName  ${uci.substring(0,2)} → ${uci.substring(2,4)}"
        val tx = (boardLeft + 8f).coerceAtLeast(8f)
        val ty = (boardTop - 16f).coerceAtLeast(44f)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 20, 29, 24) }
        val bounds = android.graphics.Rect()
        label.getTextBounds(text, 0, text.length, bounds)
        canvas.drawRoundRect(tx - 8f, ty - bounds.height() - 12f, tx + label.measureText(text) + 8f, ty + 8f, 12f, 12f, bg)
        canvas.drawText(text, tx, ty, label)
    }
    private fun pieceAt(fen: String?, square: String): Char? {
        val rows = fen?.split('/') ?: return null
        val file = square[0] - 'a'
        val row = 8 - square[1].digitToInt()
        if (row !in 0..7 || file !in 0..7) return null
        var col = 0
        for (c in rows[row]) {
            if (c.isDigit()) col += c.digitToInt()
            else { if (col == file) return c; col++ }
        }
        return null
    }
}
