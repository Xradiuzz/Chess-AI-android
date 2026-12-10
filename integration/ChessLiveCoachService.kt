package com.letitchessify.offline

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

/**
 * Always-on board watcher. The user starts this once, switches to the chess app,
 * and receives Stockfish arrows on top of that app. No manual screenshots or
 * moving pieces in Chess AI are required.
 */
class ChessLiveCoachService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var worker: Handler? = null
    private var coachView: CoachView? = null
    private val stopped = AtomicBoolean(false)

    private lateinit var models: ModelRunner
    private lateinit var engine: StockfishEngine

    @Volatile private var side = "w"
    @Volatile private var activeGrid: Array<Array<DoubleArray>>? = null
    @Volatile private var scaleX = 1f
    @Volatile private var scaleY = 1f

    // OCR must agree on the same changed position for 3 consecutive frames.
    // This prevents board animations / classifier jitter from flipping the turn.
    private var lastPlacement = ""
    private var candidatePlacement = ""
    private var candidateFrames = 0

    @Volatile private var analysisHandle: StockfishEngine.StreamHandle? = null
    @Volatile private var analysisGeneration = 0
    private val analysisLock = Any()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCoach()
            return START_NOT_STICKY
        }
        if (projection != null) return START_STICKY

        side = intent?.getStringExtra(EXTRA_SIDE) ?: "w"

        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Chess AI Live Coach", NotificationManager.IMPORTANCE_LOW)
            )
        }

        val stopIntent = PendingIntent.getBroadcast(
            this, 744,
            Intent(this, CoachActionReceiver::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notificationBuilder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = notificationBuilder
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("Chess AI — Live Coach")
            .setContentText("Доска анализируется в реальном времени")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Остановить", stopIntent).build())
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(744, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(744, notification)
        }

        try {
            check(Settings.canDrawOverlays(this)) {
                "Разреши Chess AI отображаться поверх других приложений"
            }

            models = ModelRunner(this)
            engine = StockfishEngine(this).apply {
                depth = 24
                moveTimeMs = 8000L
            }

            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)

            coachView = CoachView(this)
            val overlayParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (16 * resources.displayMetrics.density).toInt()
                y = (180 * resources.displayMetrics.density).toInt()
            }
            wm.addView(coachView, overlayParams)

            val resultCode = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED)
                ?: Activity.RESULT_CANCELED
            val resultData = if (Build.VERSION.SDK_INT >= 33) {
                intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent?.getParcelableExtra(EXTRA_DATA)
            }
            check(resultData != null && resultCode == Activity.RESULT_OK) {
                "Не предоставлено разрешение на захват экрана"
            }

            projection = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager)
                .getMediaProjection(resultCode, resultData!!)

            captureThread = HandlerThread("ChessLiveCapture").also { it.start() }
            worker = Handler(captureThread!!.looper)
            reader = ImageReader.newInstance(
                metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 3
            )

            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() = stopCoach()
            }, worker)

            display = projection?.createVirtualDisplay(
                "ChessAI-Live",
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader!!.surface,
                null,
                worker
            )
            check(display != null) { "Не удалось создать поток экрана" }

            coachView?.setStatus("Ищу шахматную доску")
            worker?.postDelayed({ processFrame() }, 500L)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Live Coach start failed", e)
            coachView?.post { coachView?.setStatus("Ошибка запуска: ${e.message ?: "нет доступа"}") }
            worker?.postDelayed({ stopCoach() }, 2200L)
            if (captureThread == null) stopCoach()
        }
        return START_NOT_STICKY
    }

    private fun processFrame() {
        if (stopped.get()) return
        coachView?.post { coachView?.setCaptureHidden(true) }
        worker?.postDelayed({ captureFrame() }, 120L)
    }

    private fun captureFrame() {
        if (stopped.get()) return
        var bitmap: Bitmap? = null
        var small: Bitmap? = null
        try {
            val image = reader?.acquireLatestImage()
            if (image == null) return

            bitmap = image.use { frame ->
                val plane = frame.planes[0]
                val paddedWidth = frame.width +
                    (plane.rowStride - plane.pixelStride * frame.width) / plane.pixelStride
                val padded = Bitmap.createBitmap(
                    paddedWidth, frame.height, Bitmap.Config.ARGB_8888
                )
                padded.copyPixelsFromBuffer(plane.buffer)
                val cropped = Bitmap.createBitmap(padded, 0, 0, frame.width, frame.height)
                padded.recycle()
                cropped
            }

            small = models.downscaleBitmapIfNeeded(bitmap!!, 1100)
            val sx = bitmap!!.width.toFloat() / small!!.width
            val sy = bitmap!!.height.toFloat() / small!!.height
            val found = models.detectCornersDigital(small!!)

            if (!found.success || found.grid == null) {
                coachView?.post { coachView?.setSearching("Доска не найдена — жду позицию") }
                return
            }

            // Keep the grid in full-screen pixel coordinates for the overlay.
            activeGrid = found.grid
            scaleX = sx
            scaleY = sy

            val position = models.classifyBoardDigital(small!!, found.grid, side)
            val placement = position.fen.substringBefore(" ")

            if (placement == lastPlacement) {
                candidatePlacement = ""
                candidateFrames = 0
                if (lastPlacement.isNotEmpty()) {
                    coachView?.post { coachView?.setStatus("Позиция стабильна · анализ") }
                }
            } else {
                if (placement == candidatePlacement) {
                    candidateFrames++
                } else {
                    candidatePlacement = placement
                    candidateFrames = 1
                }

                coachView?.post {
                    coachView?.setStatus("Проверяю позицию ${candidateFrames}/3")
                }

                if (candidateFrames >= STABLE_FRAMES) {
                    if (lastPlacement.isNotEmpty()) {
                        side = if (side == "w") "b" else "w"
                    }
                    lastPlacement = placement
                    candidatePlacement = ""
                    candidateFrames = 0

                    val fen = "$placement $side - - 0 1"
                    startAnalysis(fen)
                }
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Frame processing failed", e)
            coachView?.post { coachView?.setSearching("Распознавание повторяется") }
        } finally {
            if (small != null && small !== bitmap) small?.recycle()
            bitmap?.recycle()
            coachView?.post { coachView?.setCaptureHidden(false) }
            if (!stopped.get()) worker?.postDelayed({ processFrame() }, FRAME_INTERVAL_MS)
        }
    }

    private fun startAnalysis(fen: String) {
        val generation: Int
        synchronized(analysisLock) {
            generation = ++analysisGeneration
            analysisHandle?.cancel()
            analysisHandle = null
        }

        coachView?.post { coachView?.setStatus("Stockfish анализирует позицию…") }

        Thread({
            try {
                engine.analyzeStream(
                    fen = fen,
                    numMoves = 3,
                    unlimited = false,
                    onHandleReady = { handle ->
                        synchronized(analysisLock) {
                            if (generation == analysisGeneration && !stopped.get()) {
                                analysisHandle = handle
                            } else {
                                handle.cancel()
                            }
                        }
                    },
                    onUpdate = { update ->
                        if (generation != analysisGeneration || stopped.get()) return@analyzeStream
                        val arrows = buildArrows(update.result.bestMoves)
                        val best = update.result.bestMoves.firstOrNull()
                        val eval = if (best == null) "Нет допустимого хода" else {
                            val score = if (best.evalType == "mate") {
                                "мат ${best.mateIn ?: ""}"
                            } else {
                                String.format("%.1f", (best.evalCp ?: 0) / 100.0)
                            }
                            "Лучший ход: ${best.san} · ${score}"
                        }
                        val depthText = update.depth?.let { " · глубина $it" } ?: ""
                        coachView?.post {
                            if (generation == analysisGeneration) {
                                coachView?.setPosition(arrows, eval + depthText, null, fen)
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Stockfish analysis failed", e)
                if (generation == analysisGeneration) {
                    coachView?.post { coachView?.setStatus("Ошибка анализа Stockfish") }
                }
            }
        }, "ChessLiveAnalysis").start()
    }

    private fun buildArrows(moves: List<StockfishEngine.MoveResult>): List<CoachArrow> {
        val grid = activeGrid ?: return emptyList()
        val sx = scaleX
        val sy = scaleY

        fun center(file: Int, rank: Int): PointF {
            val row = 8 - rank
            val x = (
                grid[row][file][0] + grid[row][file + 1][0] +
                    grid[row + 1][file][0] + grid[row + 1][file + 1][0]
                ) / 4.0
            val y = (
                grid[row][file][1] + grid[row][file + 1][1] +
                    grid[row + 1][file][1] + grid[row + 1][file + 1][1]
                ) / 4.0
            return PointF((x * sx).toFloat(), (y * sy).toFloat())
        }

        return moves.mapIndexedNotNull { index, move ->
            if (move.uci.length < 4) return@mapIndexedNotNull null
            val fromFile = move.uci[0] - 'a'
            val fromRank = move.uci[1].digitToIntOrNull() ?: return@mapIndexedNotNull null
            val toFile = move.uci[2] - 'a'
            val toRank = move.uci[3].digitToIntOrNull() ?: return@mapIndexedNotNull null
            if (fromFile !in 0..7 || toFile !in 0..7 ||
                fromRank !in 1..8 || toRank !in 1..8) return@mapIndexedNotNull null

            val score = if (move.evalType == "mate") {
                "M${move.mateIn ?: ""}"
            } else {
                String.format("%.1f", (move.evalCp ?: 0) / 100.0)
            }
            CoachArrow(
                center(fromFile, fromRank),
                center(toFile, toRank),
                index,
                move.san,
                score,
                move.uci.substring(0, 2),
                move.uci.substring(2, 4)
            )
        }
    }

    private fun stopCoach() {
        if (!stopped.compareAndSet(false, true)) return
        synchronized(analysisLock) {
            analysisGeneration++
            analysisHandle?.cancel()
            analysisHandle = null
        }
        try { display?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try {
            coachView?.let {
                (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it)
            }
        } catch (_: Exception) {}
        coachView = null
        display = null
        reader = null
        projection = null
        captureThread?.quitSafely()
        captureThread = null
        worker = null
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        stopCoach()
        super.onDestroy()
    }

    data class CoachArrow(
        val from: PointF,
        val to: PointF,
        val index: Int,
        val san: String,
        val score: String,
        val fromSquare: String,
        val toSquare: String
    )

    /**
     * Compact overlay: a draggable chess-piece bubble and an expandable
     * mini-board. The window wraps its content, so it never blocks the
     * underlying chess app across the whole screen.
     */
    private class CoachView(context: Context) : LinearLayout(context) {
        private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private val header = TextView(context)
        private val panel = LinearLayout(context)
        private val info = TextView(context)
        private val turnInfo = TextView(context)
        private val squares = Array(8) { arrayOfNulls<TextView>(8) }
        private var expanded = false
        private val density = resources.displayMetrics.density

        init {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)

            header.apply {
                text = "♟"
                textSize = 25f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = rounded(0xFF202A35.toInt(), 28f)
                isClickable = true
                isFocusable = false
            }
            addView(header, LinearLayout.LayoutParams(dp(56), dp(56)))

            panel.orientation = LinearLayout.VERTICAL
            panel.setPadding(dp(10), dp(8), dp(10), dp(10))
            panel.background = rounded(0xF21B222C.toInt(), 16f)
            panel.visibility = View.GONE

            val panelTitle = TextView(context).apply {
                text = "МИНИ-ДОСКА · LIVE"
                textSize = 12f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_VERTICAL
            }
            panel.addView(panelTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)))

            turnInfo.apply {
                text = "Ожидаю распознавание доски…"
                textSize = 11f
                setTextColor(0xFFB8C5D3.toInt())
                gravity = Gravity.CENTER_VERTICAL
            }
            panel.addView(turnInfo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(22)))

            val board = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            for (row in 0 until 8) {
                val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                for (col in 0 until 8) {
                    val cell = TextView(context).apply {
                        gravity = Gravity.CENTER
                        textSize = 22f
                        setTextColor(0xFF17202A.toInt())
                    }
                    squares[row][col] = cell
                    val lp = LinearLayout.LayoutParams(0, dp(34), 1f)
                    lp.setMargins(dp(1), dp(1), dp(1), dp(1))
                    line.addView(cell, lp)
                }
                board.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
            }
            panel.addView(board, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(288)))

            info.apply {
                text = "Ищу шахматную доску на экране"
                textSize = 12f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(7), 0, 0)
            }
            panel.addView(info, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
            addView(panel, LinearLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT))

            var downRawX = 0f
            var downRawY = 0f
            var startX = 0
            var startY = 0
            var dragged = false
            header.setOnTouchListener { _, event ->
                val params = layoutParams as? WindowManager.LayoutParams
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startX = params?.x ?: 0
                        startY = params?.y ?: 0
                        dragged = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downRawX).toInt()
                        val dy = (event.rawY - downRawY).toInt()
                        if (kotlin.math.abs(dx) > dp(5) || kotlin.math.abs(dy) > dp(5)) dragged = true
                        if (dragged && params != null) {
                            params.x = (startX + dx).coerceAtLeast(0)
                            params.y = (startY + dy).coerceAtLeast(0)
                            try { windowManager.updateViewLayout(this, params) } catch (_: Exception) { }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragged) setExpanded(!expanded)
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> true
                    else -> false
                }
            }
        }

        private fun dp(value: Int): Int = (value * density).toInt()

        private fun rounded(color: Int, radiusDp: Float): android.graphics.drawable.GradientDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(color)
                cornerRadius = radiusDp * density
                setStroke(dp(1), 0x557F9BB5)
            }

        private fun setExpanded(value: Boolean) {
            expanded = value
            panel.visibility = if (expanded) View.VISIBLE else View.GONE
            header.text = if (expanded) "♟   CHESS AI LIVE     ▾" else "♟"
            header.textSize = if (expanded) 14f else 25f
            header.background = rounded(0xFF202A35.toInt(), if (expanded) 12f else 28f)
            header.layoutParams = LinearLayout.LinearLayout.LayoutParams(if (expanded) dp(300) else dp(56), dp(56))
            val params = layoutParams as? WindowManager.LayoutParams
            if (params != null) {
                params.width = if (expanded) dp(300) else dp(56)
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT
                try { windowManager.updateViewLayout(this, params) } catch (_: Exception) { }
            }
        }

        fun setCaptureHidden(hidden: Boolean) {
            visibility = if (hidden) View.GONE else View.VISIBLE
        }

        fun setStatus(value: String) {
            info.text = value
        }

        fun setSearching(value: String) {
            info.text = value
        }

        fun setPosition(value: List<CoachArrow>, label: String, hint: String?, fen: String) {
            info.text = label
            val turn = fen.split(" ").getOrNull(1) ?: "w"
            turnInfo.text = if (turn == "w") "Ход белых" else "Ход чёрных"

            val ranks = fen.substringBefore(" ").split("/")
            for (row in 0 until 8) {
                var col = 0
                for (symbol in ranks.getOrNull(row).orEmpty()) {
                    if (symbol.isDigit()) {
                        repeat(symbol.digitToInt()) {
                            if (col < 8) updateSquare(row, col++, "", null)
                        }
                    } else if (col < 8) {
                        updateSquare(row, col++, pieceGlyph(symbol), symbol)
                    }
                }
            }

            val best = value.firstOrNull()
            if (best != null) {
                highlightSquare(best.fromSquare, 0xFFFFD166.toInt())
                highlightSquare(best.toSquare, 0xFF67D69B.toInt())
            }
        }

        private fun updateSquare(row: Int, col: Int, glyph: String, piece: Char?) {
            val cell = squares[row][col] ?: return
            cell.text = glyph
            val light = (row + col) % 2 == 0
            cell.setBackgroundColor(if (light) 0xFFE7DCC8.toInt() else 0xFF8293A5.toInt())
            cell.setTextColor(
                if (piece == null || piece.isUpperCase()) 0xFF17202A.toInt()
                else 0xFFFAFAFA.toInt()
            )
        }

        private fun highlightSquare(square: String, color: Int) {
            if (square.length != 2) return
            val file = square[0] - 'a'
            val rank = square[1].digitToIntOrNull() ?: return
            val row = 8 - rank
            if (row in 0..7 && file in 0..7) {
                squares[row][file]?.setBackgroundColor(color)
            }
        }

        private fun pieceGlyph(piece: Char): String = when (piece) {
            'K' -> "♔"; 'Q' -> "♕"; 'R' -> "♖"; 'B' -> "♗"; 'N' -> "♘"; 'P' -> "♙"
            'k' -> "♚"; 'q' -> "♛"; 'r' -> "♜"; 'b' -> "♝"; 'n' -> "♞"; 'p' -> "♟"
            else -> ""
        }
    }

    companion object {
        const val ACTION_STOP = "com.xradiuzz.chessai.LIVE_STOP"
        const val EXTRA_CODE = "projection_code"
        const val EXTRA_DATA = "projection_data"
        const val EXTRA_SIDE = "side"
        private const val CHANNEL = "chess_ai_live_coach"
        private const val TAG = "ChessLiveCoach"
        private const val FRAME_INTERVAL_MS = 850L
        private const val STABLE_FRAMES = 3
    }
}

class CoachActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        context.stopService(Intent(context, ChessLiveCoachService::class.java))
    }
}
