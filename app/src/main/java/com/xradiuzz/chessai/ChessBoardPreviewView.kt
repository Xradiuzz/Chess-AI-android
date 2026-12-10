package com.xradiuzz.chessai

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Small Chess.com-style 8x8 board preview; never renders text rows that can wrap. */
class ChessBoardPreviewView(context: Context) : View(context) {
    private val light = 0xFFEEEED2.toInt()
    private val dark = 0xFF769655.toInt()
    private val glyphs = mapOf(
        'K' to "♔", 'Q' to "♕", 'R' to "♖", 'B' to "♗", 'N' to "♘", 'P' to "♙",
        'k' to "♚", 'q' to "♛", 'r' to "♜", 'b' to "♝", 'n' to "♞", 'p' to "♟"
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private var pieces = CharArray(64) { '.' }

    init { setBackgroundColor(0xFF263329.toInt()) }

    fun setPlacement(placement: String) {
        val next = CharArray(64) { '.' }
        val ranks = placement.split('/')
        if (ranks.size != 8) return
        for (r in 0 until 8) {
            var file = 0
            for (ch in ranks[r]) {
                if (ch in '1'..'8') file += ch.digitToInt()
                else if (file < 8) next[r * 8 + file++] = ch
            }
            if (file != 8) return
        }
        pieces = next
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = minOf(width, height).toFloat()
        val left = (width - side) / 2f
        val top = (height - side) / 2f
        val cell = side / 8f
        for (rank in 0 until 8) for (file in 0 until 8) {
            val x = left + file * cell
            val y = top + rank * cell
            paint.style = Paint.Style.FILL
            paint.color = if ((rank + file) % 2 == 0) light else dark
            canvas.drawRect(x, y, x + cell, y + cell, paint)
            val piece = pieces[rank * 8 + file]
            val symbol = glyphs[piece] ?: continue
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = cell * 0.79f
            paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = cell * 0.045f
            paint.color = if (piece.isUpperCase()) 0xFF303030.toInt() else 0xFFEEEED2.toInt()
            val baseline = y + cell * 0.82f
            canvas.drawText(symbol, x + cell / 2f, baseline, paint)
            paint.style = Paint.Style.FILL
            paint.color = if (piece.isUpperCase()) 0xFFF8F8F5.toInt() else 0xFF34383D.toInt()
            canvas.drawText(symbol, x + cell / 2f, baseline, paint)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = resources.displayMetrics.density
        paint.color = 0xFF243126.toInt()
        canvas.drawRect(left, top, left + side, top + side, paint)
    }
}
