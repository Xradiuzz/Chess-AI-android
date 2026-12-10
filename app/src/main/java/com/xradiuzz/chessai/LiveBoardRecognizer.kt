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
        val scale = 240f / bitmap.width
        if (bitmap.width < 300 || bitmap.height < bitmap.width) return null
        val small = Bitmap.createScaledBitmap(
            bitmap, 240, (bitmap.height * scale).toInt().coerceAtLeast(240), true
        )
        val w = small.width
        val h = small.height
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        val minSide = (w * 0.90f).toInt()
        val sideStep = 2
        val yStep = 2
        var best = Double.MAX_VALUE
        var bestX = 0
        var bestY = 0
        var bestSide = 0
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
                        error += kotlin.math.sqrt((dr * dr + dg * dg + db * db).toDouble())
                        samples++
                    }
                }
                val mean = error / samples
                if (mean < best) {
                    best = mean
                    bestX = x
                    bestY = y
                    bestSide = side
                }
                y += yStep
            }
            side += sideStep
        }
        small.recycle()
        val correction = (bestSide * 0.01f).toInt()
        val left = (bestX / scale).toInt()
        val top = ((bestY + correction) / scale).toInt()
        val actualSide = (bestSide / scale).toInt()
        if (best > 28.0 || actualSide <= 0 || top + actualSide > bitmap.height) return null
        return intArrayOf(left, top, actualSide, (100f - best.toFloat()).toInt())
    }

    private fun classifySquare(
        pixels: IntArray, imageWidth: Int, left: Int, top: Int, side: Int, rank: Int, file: Int
    ): Pair<Char, Float>? {
        val cell = side / 8f
        val x0 = left + file * cell
        val y0 = top + rank * cell
        val sampled = IntArray(32 * 32)
        val luminance = FloatArray(32 * 32)
        for (y in 0 until 32) for (x in 0 until 32) {
            val sx = (x0 + cell * (0.08f + (x + 0.5f) / 32f * 0.84f)).toInt().coerceIn(0, imageWidth - 1)
            val sy = (y0 + cell * (0.08f + (y + 0.5f) / 32f * 0.84f)).toInt().coerceIn(0, pixels.size / imageWidth - 1)
            sampled[y * 32 + x] = pixels[sy * imageWidth + sx]
        }

        // Estimate the actual square color from its border ring. This also handles
        // Chess.com's yellow last-move highlight without mistaking it for a piece.
        val edgeR = IntArray(240)
        val edgeG = IntArray(240)
        val edgeB = IntArray(240)
        var edgeCount = 0
        for (y in 0 until 32) for (x in 0 until 32) {
            if (x < 2 || x >= 30 || y < 2 || y >= 30) {
                val color = sampled[y * 32 + x]
                edgeR[edgeCount] = Color.red(color)
                edgeG[edgeCount] = Color.green(color)
                edgeB[edgeCount] = Color.blue(color)
                edgeCount++
            }
        }
        edgeR.sort()
        edgeG.sort()
        edgeB.sort()
        val br = (edgeR[119] + edgeR[120]) / 2f
        val bg = (edgeG[119] + edgeG[120]) / 2f
        val bb = (edgeB[119] + edgeB[120]) / 2f

        val mask = BooleanArray(32 * 32)
        var active = 0
        for (i in sampled.indices) {
            val color = sampled[i]
            val dr = Color.red(color) - br
            val dg = Color.green(color) - bg
            val db = Color.blue(color) - bb
            mask[i] = dr * dr + dg * dg + db * db > 35f * 35f
            if (mask[i]) active++
            luminance[i] = Color.red(color) * 0.299f + Color.green(color) * 0.587f + Color.blue(color) * 0.114f
        }

        // Close tiny anti-aliasing gaps, then fill the piece silhouette.
        val dilated = BooleanArray(mask.size)
        for (y in 0 until 32) for (x in 0 until 32) {
            var on = false
            for (dy in -1..1) for (dx in -1..1) {
                val yy = y + dy
                val xx = x + dx
                if (yy in 0 until 32 && xx in 0 until 32 && mask[yy * 32 + xx]) on = true
            }
            dilated[y * 32 + x] = on
        }
        val closed = BooleanArray(mask.size)
        for (y in 0 until 32) for (x in 0 until 32) {
            var on = true
            for (dy in -1..1) for (dx in -1..1) {
                val yy = y + dy
                val xx = x + dx
                if (yy !in 0 until 32 || xx !in 0 until 32 || !dilated[yy * 32 + xx]) on = false
            }
            closed[y * 32 + x] = on
        }
        val outside = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        var head = 0
        var tail = 0
        fun enqueue(index: Int) {
            if (!closed[index] && !outside[index]) {
                outside[index] = true
                queue[tail++] = index
            }
        }
        for (i in 0 until 32) {
            enqueue(i)
            enqueue(31 * 32 + i)
            enqueue(i * 32)
            enqueue(i * 32 + 31)
        }
        while (head < tail) {
            val index = queue[head++]
            val x = index % 32
            val y = index / 32
            if (x > 0) enqueue(index - 1)
            if (x < 31) enqueue(index + 1)
            if (y > 0) enqueue(index - 32)
            if (y < 31) enqueue(index + 32)
        }
        active = 0
        for (i in mask.indices) {
            mask[i] = closed[i] || !outside[i]
            if (mask[i]) active++
        }

        if (active < 45) return '.' to 1f
        if (active > 850) return null

        var bestIndex = -1
        var bestShapeScore = 0f
        var secondShapeScore = 0f
        for (shape in 0 until 6) {
            var shapeScore = 0f
            var shapeTemplate = shape
            for (candidate in intArrayOf(shape, shape + 6)) {
                var intersection = 0
                var templateCount = 0
                for (i in mask.indices) {
                    if (mask[i] && templates[candidate][i]) intersection++
                    if (templates[candidate][i]) templateCount++
                }
                val score = if (active + templateCount == 0) 0f
                    else 2f * intersection / (active + templateCount)
                if (score > shapeScore) {
                    shapeScore = score
                    shapeTemplate = candidate
                }
            }
            if (shapeScore > bestShapeScore) {
                secondShapeScore = bestShapeScore
                bestShapeScore = shapeScore
                bestIndex = shapeTemplate
            } else if (shapeScore > secondShapeScore) {
                secondShapeScore = shapeScore
            }
        }
        if (bestIndex < 0 || bestShapeScore < 0.70f || bestShapeScore - secondShapeScore < 0.012f) return null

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
        val piece = if (delta > -40f) pieceType.uppercaseChar() else pieceType
        return piece to bestShapeScore
    }

    companion object {
        private const val TEMPLATE_DATA = "eNrtmutyhCAMhfP+L326M+20qIQTSAJo9c/u+IGKkNtBkZkHPodKvvHPb6UjSn5qUXJA4diJ1wao40sDwmUxx24cPt4//WULDHFM41bjpcbNbB+MNx1Eq0Xw9AfMfwfPnV5EcWny6WuM59qwmQKEdydT/ANHYDFRKkJJ3MfhurHyuRCdzDqXQg/21C7u7o6y38Z3L7853Jv/O71PbH+HynuIY6bk/eGk/i9ZvMFa+v777yP1+5fBp9TNKqdPzzn1a7P50+GxTjq19V4MbIjL0eJwQgfFz4wYgAd+ZO7/lob/uUm4d8W4EfjN/M88zj37pbXR80PBNeS4ksDbM5d47O8P16g8PjmrM+GeHr8nl3/3+BoD4uNO82/RPOU52crgy0deMen54bR8zcwPl99IAv8Tw/fwnQPOfx/1/9Zgfvq/1P1f1lQ/3/WM+PtDIrzThOdof/z6oF77/7liXD/7l4fYfsDYfo/6kFey+X30v+ju/s3gPwFgLUE5RWU3cQfrv9D82NR+r+0F/dq/f/dH7Dl/5P0f7Q54OvflQEUeoww/V8W6f/W/YGK16j9CtP/xa3/K/yir6mc6//p+wMp+j+Ln3PrL9f3P2kfeETn/0wXeIj+T8sHW/ZlS868+vjO+v5T9H+vf1m1/0/iP4z8UfL/BP04W/8fez4n9+r/fn3/1f/n8y/akB01"
        private val SAMPLE_OFFSETS = floatArrayOf(0.20f, 0.80f)
        private const val PIECE_CODES = "rnbqkpRNBQKP"
    }
}
