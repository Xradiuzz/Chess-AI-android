package com.xradiuzz.chessai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import java.io.ByteArrayInputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Chess.com default green/cream board reader.
 * Uses a calibrated 12-piece silhouette set from the supplied Chess.com screenshot.
 * Unknown/ambiguous squares reject the whole frame; no guessed FEN is emitted.
 */
class LiveBoardRecognizer(context: Context) {
    data class Result(val placement: String, val confidence: Float, val boardRect: String)

    private val templates: Array<BooleanArray> by lazy {
        val packed = Base64.decode(TEMPLATE_DATA, Base64.DEFAULT)
        val raw = InflaterInputStream(ByteArrayInputStream(packed)).use { it.readBytes() }
        require(raw.size == 12 * 32 * 32) { "Piece template data is damaged" }
        Array(12) { index -> BooleanArray(32 * 32) { raw[index * 1024 + it].toInt() != 0 } }
    }

    fun recognize(screen: Bitmap): Result? {
        val rect = locateBoard(screen) ?: return null
        val (left, top, side, score) = rect
        val pixels = IntArray(screen.width * screen.height)
        screen.getPixels(pixels, 0, screen.width, 0, 0, screen.width, screen.height)
        val rows = Array(8) { CharArray(8) { '.' } }
        var confidence = 0f
        var pieceCount = 0

        for (rank in 0 until 8) {
            for (file in 0 until 8) {
                val classified = classifySquare(pixels, screen.width, left, top, side, rank, file)
                    ?: return null
                rows[rank][file] = classified.first
                confidence += classified.second
                if (classified.first != '.') pieceCount++
            }
        }

        if (pieceCount !in 2..32) return null
        val whiteKings = rows.sumOf { row -> row.count { it == 'K' } }
        val blackKings = rows.sumOf { row -> row.count { it == 'k' } }
        if (whiteKings != 1 || blackKings != 1) return null

        // Detect Chess.com board flipped to Black's perspective.
        val topWhite = rows.take(2).sumOf { row -> row.count { it.isUpperCase() && it != '.' } }
        val topBlack = rows.take(2).sumOf { row -> row.count { it.isLowerCase() && it != '.' } }
        val bottomWhite = rows.takeLast(2).sumOf { row -> row.count { it.isUpperCase() && it != '.' } }
        val bottomBlack = rows.takeLast(2).sumOf { row -> row.count { it.isLowerCase() && it != '.' } }
        if (topWhite > topBlack && bottomBlack > bottomWhite) {
            for (r in 0 until 4) {
                val tmp = rows[r]
                rows[r] = rows[7 - r].reversedArray()
                rows[7 - r] = tmp.reversedArray()
            }
        }

        val placement = rows.joinToString("/") { row ->
            val out = StringBuilder()
            var empty = 0
            row.forEach { p ->
                if (p == '.') empty++ else {
                    if (empty > 0) { out.append(empty); empty = 0 }
                    out.append(p)
                }
            }
            if (empty > 0) out.append(empty)
            out.toString()
        }
        return Result(placement, confidence / 64f, "x=$left y=$top size=$side")
    }

    private fun locateBoard(bitmap: Bitmap): IntArray? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 300 || h < w) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val minSide = (w * 0.90f).toInt()
        val sideStep = max(2, w / 220)
        val yStep = max(2, w / 260)
        var best = Double.MAX_VALUE
        var bestRect = intArrayOf(0, 0, 0)
        var side = minSide
        while (side <= w) {
            val x = (w - side) / 2
            var y = 0
            while (y <= h - side) {
                var error = 0.0
                var samples = 0
                for (rank in 0 until 8) for (file in 0 until 8) {
                    val light = ((rank + file) and 1) == 0
                    val br = if (light) 238 else 118
                    val bg = if (light) 238 else 150
                    val bb = if (light) 210 else 85
                    for (fy in SAMPLE_OFFSETS) for (fx in SAMPLE_OFFSETS) {
                        val px = (x + (file + fx) * side / 8.0).toInt().coerceIn(0, w - 1)
                        val py = (y + (rank + fy) * side / 8.0).toInt().coerceIn(0, h - 1)
                        val color = pixels[py * w + px]
                        val dr = Color.red(color) - br
                        val dg = Color.green(color) - bg
                        val db = Color.blue(color) - bb
                        error += sqrt((dr * dr + dg * dg + db * db).toDouble())
                        samples++
                    }
                }
                val mean = error / samples
                if (mean < best) {
                    best = mean
                    bestRect = intArrayOf(x, y, side)
                }
                y += yStep
            }
            side += sideStep
        }
        // Board top edge is just below the topmost palette samples.
        val correction = (bestRect[2] * 0.01f).toInt()
        bestRect[1] += correction
        if (best > 28.0 || bestRect[2] <= 0 || bestRect[1] + bestRect[2] > h) return null
        return intArrayOf(bestRect[0], bestRect[1], bestRect[2], (100f - best.toFloat()).toInt())
    }

    private fun classifySquare(
        pixels: IntArray, imageWidth: Int, left: Int, top: Int, side: Int, rank: Int, file: Int
    ): Pair<Char, Float>? {
        val cell = side / 8f
        val x0 = left + file * cell
        val y0 = top + rank * cell
        val light = ((rank + file) and 1) == 0
        val br = if (light) 238f else 118f
        val bg = if (light) 238f else 150f
        val bb = if (light) 210f else 85f

        val mask = BooleanArray(32 * 32)
        val luminance = FloatArray(32 * 32)
        var active = 0
        for (y in 0 until 32) for (x in 0 until 32) {
            val sx = (x0 + cell * (0.08f + (x + 0.5f) / 32f * 0.84f)).toInt().coerceIn(0, imageWidth - 1)
            val sy = (y0 + cell * (0.08f + (y + 0.5f) / 32f * 0.84f)).toInt().coerceIn(0, pixels.size / imageWidth - 1)
            val color = pixels[sy * imageWidth + sx]
            val dr = Color.red(color) - br
            val dg = Color.green(color) - bg
            val db = Color.blue(color) - bb
            val index = y * 32 + x
            mask[index] = dr * dr + dg * dg + db * db > 35f * 35f
            if (mask[index]) active++
            luminance[index] = Color.red(color) * 0.299f + Color.green(color) * 0.587f + Color.blue(color) * 0.114f
        }

        if (active < 45) return '.' to 1f
        if (active > 850) return null

        var bestIndex = -1
        var bestScore = 0f
        var secondScore = 0f
        for (t in templates.indices) {
            var intersection = 0
            var union = 0
            for (i in mask.indices) {
                val a = mask[i]
                val b = templates[t][i]
                if (a && b) intersection++
                if (a || b) union++
            }
            val score = if (union == 0) 0f else 2f * intersection / (active + templates[t].count { it })
            if (score > bestScore) {
                secondScore = bestScore
                bestScore = score
                bestIndex = t
            } else if (score > secondScore) secondScore = score
        }
        if (bestIndex < 0 || bestScore < 0.70f || bestScore - secondScore < 0.008f) return null

        val template = templates[bestIndex]
        var totalLum = 0f
        var count = 0
        for (i in template.indices) if (template[i]) {
            totalLum += luminance[i]
            count++
        }
        if (count == 0) return null
        val backgroundLum = br * 0.299f + bg * 0.587f + bb * 0.114f
        val delta = totalLum / count - backgroundLum
        val pieceType = PIECE_CODES[bestIndex].lowercaseChar()
        val piece = if (delta > -18f) pieceType.uppercaseChar() else pieceType
        return piece to bestScore
    }

    companion object {
        private const val TEMPLATE_DATA = "$b64"
        private val SAMPLE_OFFSETS = floatArrayOf(0.20f, 0.80f)
        private const val PIECE_CODES = "rnbqkpRNBQKP"
    }
}
