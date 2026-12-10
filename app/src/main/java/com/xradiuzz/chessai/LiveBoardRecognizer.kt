package com.xradiuzz.chessai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Experimental on-device Chess.com board reader.
 *
 * The board locator searches for a square region with an 8x8 grid. The ONNX
 * classifier predicts piece placement only; turn/castling/en-passant are not
 * inferred here. Never use this output for engine analysis without validating
 * the complete game state.
 */
class LiveBoardRecognizer(context: Context) {
    data class Result(
        val placement: String,
        val confidence: Float,
        val boardRect: String
    )

    private val appContext = context.applicationContext
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession by lazy {
        val bytes = appContext.assets.open("models/chessquerieslite-vits-644-int8.onnx").use { it.readBytes() }
        env.createSession(bytes)
    }
    private val inputName by lazy { session.inputNames.first() }

    fun recognize(screen: Bitmap): Result? {
        val located = locateBoard(screen) ?: return null
        val firstPass = runModel(located)
        val chosen = if (firstPass != null && isBlackAtTop(firstPass.first)) {
            val rotated = Bitmap.createBitmap(located, 0, 0, located.width, located.height, Matrix().apply {
                postRotate(180f)
            }, true)
            try { runModel(rotated) } finally { rotated.recycle() }
        } else firstPass
        val rect = "x=${lastRect[0]}, y=${lastRect[1]}, size=${lastRect[2]}"
        located.recycle()
        return chosen?.let { Result(it.first, it.second, rect) }
    }

    private fun runModel(bitmap: Bitmap): Pair<String, Float>? {
        val input = preprocess(bitmap)
        val shape = longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { output ->
                @Suppress("UNCHECKED_CAST")
                val logits = (output[0].value as Array<Array<FloatArray>>)[0]
                decode(logits)
            }
        }
    }

    private fun isBlackAtTop(placement: String): Boolean {
        val rows = placement.split('/')
        if (rows.size != 8) return false
        fun counts(row: String): Pair<Int, Int> {
            var white = 0
            var black = 0
            row.forEach { ch ->
                if (ch in "PNBRQK") white++
                if (ch in "pnbrqk") black++
            }
            return white to black
        }
        val top = counts(rows.first())
        val bottom = counts(rows.last())
        // Chess.com may show the board from Black's perspective. If the first
        // rank contains White's back-rank pieces, rotate before producing FEN.
        return top.first > top.second && bottom.second > bottom.first
    }

    private var lastRect = intArrayOf(0, 0, 0)
    private fun locateBoard(source: Bitmap): Bitmap? {
        val maxWidth = 360
        val scale = min(1f, maxWidth.toFloat() / source.width)
        val small = Bitmap.createScaledBitmap(source, max(1, (source.width * scale).toInt()), max(1, (source.height * scale).toInt()), true)
        val w = small.width
        val h = small.height
        if (w < 240 || h < w) { small.recycle(); return null }

        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        fun gray(x: Int, y: Int): Int {
            val p = pixels[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
            return (((p shr 16) and 255) * 30 + ((p shr 8) and 255) * 59 + (p and 255) * 11) / 100
        }

        // Search near-square crops. Internal grid lines should create repeated,
        // evenly spaced horizontal and vertical edges across most of the board.
        val minSide = (w * 0.72f).toInt()
        val maxSide = w
        var bestScore = 0.0
        var best = intArrayOf(0, 0, 0)
        val sideStep = 3
        for (side in minSide..maxSide step sideStep) {
            val xStep = max(2, (w - side) / 5 + 1)
            val yStep = max(2, (h - side) / 45 + 1)
            for (x0 in 0..(w - side) step xStep) {
                for (y0 in 0..(h - side) step yStep) {
                    var score = 0.0
                    // Average edge strength along each of the 14 internal grid lines.
                    for (line in 1..7) {
                        val gx = x0 + side * line / 8
                        val gy = y0 + side * line / 8
                        var sx = 0.0
                        var sy = 0.0
                        for (sample in 2..29) {
                            val pos = side * sample / 32
                            sx += abs(gray(gx + 1, y0 + pos) - gray(gx - 1, y0 + pos))
                            sy += abs(gray(x0 + pos, gy + 1) - gray(x0 + pos, gy - 1))
                        }
                        score += (sx + sy) / 56.0
                    }
                    // Checkerboard contrast: neighboring cell centers should differ.
                    var checker = 0.0
                    for (r in 0..7) for (c in 0..7) {
                        if ((r + c) % 2 == 0) {
                            val cx = x0 + side * (c * 2 + 1) / 16
                            val cy = y0 + side * (r * 2 + 1) / 16
                            val nx = x0 + side * (min(c + 1, 7) * 2 + 1) / 16
                            checker += abs(gray(cx, cy) - gray(nx, cy))
                        }
                    }
                    score += checker / 64.0 * 0.18
                    if (score > bestScore) {
                        bestScore = score
                        best = intArrayOf(x0, y0, side)
                    }
                }
            }
        }
        small.recycle()
        if (bestScore < 7.0 || best[2] <= 0) return null
        val inv = 1f / scale
        val left = (best[0] * inv).toInt().coerceIn(0, source.width - 1)
        val top = (best[1] * inv).toInt().coerceIn(0, source.height - 1)
        val side = (best[2] * inv).toInt().coerceAtMost(min(source.width - left, source.height - top))
        if (side < 200) return null
        lastRect = intArrayOf(left, top, side)
        return Bitmap.createBitmap(source, left, top, side, side)
    }

    private fun preprocess(bitmap: Bitmap): FloatArray {
        val resized = Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        resized.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        resized.recycle()
        val channel = INPUT_SIZE * INPUT_SIZE
        val out = FloatArray(channel * 3)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = ((p shr 16) and 255) / 255f
            val g = ((p shr 8) and 255) / 255f
            val b = (p and 255) / 255f
            out[i] = (r - 0.485f) / 0.229f
            out[channel + i] = (g - 0.456f) / 0.224f
            out[channel * 2 + i] = (b - 0.406f) / 0.225f
        }
        return out
    }

    private fun decode(logits: Array<FloatArray>): Pair<String, Float>? {
        if (logits.size != 64) return null
        val symbols = ".PNBRQKpnbrqk"
        val placement = StringBuilder()
        var confidenceTotal = 0f
        var minConfidence = 1f
        for (rank in 0 until 8) {
            var empty = 0
            for (file in 0 until 8) {
                val row = logits[rank * 8 + file]
                if (row.size != 13) return null
                var maxIndex = 0
                var maxValue = row[0]
                for (i in 1 until row.size) if (row[i] > maxValue) { maxValue = row[i]; maxIndex = i }
                var sum = 0.0
                for (v in row) sum += exp((v - maxValue).toDouble())
                val confidence = (1.0 / sum).toFloat()
                confidenceTotal += confidence
                minConfidence = min(minConfidence, confidence)
                val piece = symbols[maxIndex]
                if (piece == '.') empty++ else {
                    if (empty > 0) { placement.append(empty); empty = 0 }
                    placement.append(piece)
                }
            }
            if (empty > 0) placement.append(empty)
            if (rank != 7) placement.append('/')
        }
        val mean = confidenceTotal / 64f
        // A low-confidence square is enough to reject the whole frame.
        if (mean < 0.58f || minConfidence < 0.18f) return null
        return placement.toString() to mean
    }

    companion object { private const val INPUT_SIZE = 644 }
}
