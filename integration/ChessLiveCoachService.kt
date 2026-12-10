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
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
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
        var bitmap: Bitmap? = null
        var small: Bitmap? = null
        try {
            val image = reader?.acquireLatestImage()
            if (image == null) {
                worker?.postDelayed({ processFrame() }, FRAME_INTERVAL_MS)
                return
            }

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
                                coachView?.setPosition(arrows, eval + depthText, null)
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
                score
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
        val score: String
    )

    private class CoachView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var arrows: List<CoachArrow> = emptyList()
        private var status = "Запуск"
        private var warning: String? = null
        private val colors = intArrayOf(
            Color.rgb(45, 225, 115),
            Color.rgb(255, 190, 45),
            Color.rgb(65, 175, 255)
        )

        fun setStatus(value: String) {
            status = value
            invalidate()
        }

        fun setSearching(value: String) {
            arrows = emptyList()
            status = value
            invalidate()
        }

        fun setPosition(value: List<CoachArrow>, label: String, hint: String?) {
            arrows = value
            status = label
            warning = hint
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val density = resources.displayMetrics.density

            arrows.forEach { arrow ->
                paint.color = colors[arrow.index.coerceIn(0, colors.lastIndex)]
                paint.strokeWidth = 6f * density
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(
                    arrow.from.x, arrow.from.y,
                    arrow.to.x, arrow.to.y, paint
                )

                val angle = atan2(
                    arrow.to.y - arrow.from.y,
                    arrow.to.x - arrow.from.x
                )
                val length = 22f * density
                val path = Path().apply {
                    moveTo(arrow.to.x, arrow.to.y)
                    lineTo(
                        arrow.to.x - length * cos(angle - 0.48f),
                        arrow.to.y - length * sin(angle - 0.48f)
                    )
                    lineTo(
                        arrow.to.x - length * cos(angle + 0.48f),
                        arrow.to.y - length * sin(angle + 0.48f)
                    )
                    close()
                }
                paint.style = Paint.Style.FILL
                canvas.drawPath(path, paint)

                paint.color = Color.WHITE
                paint.textSize = 11f * density
                paint.setShadowLayer(3f * density, 0f, 1f * density, Color.BLACK)
                canvas.drawText(
                    arrow.san + " " + arrow.score,
                    (arrow.from.x + arrow.to.x) / 2f + 5f * density,
                    (arrow.from.y + arrow.to.y) / 2f - 5f * density,
                    paint
                )
                paint.clearShadowLayer()
            }

            val pad = 10f * density
            val panelWidth = min(width - 2f * pad, 310f * density)
            val panelHeight = 48f * density
            paint.style = Paint.Style.FILL
            paint.color = 0xD91B2028.toInt()
            canvas.drawRoundRect(
                pad, pad, pad + panelWidth, pad + panelHeight,
                11f * density, 11f * density, paint
            )
            paint.color = Color.WHITE
            paint.textSize = 12f * density
            canvas.drawText("CHESS AI · LIVE COACH", pad + 10f * density, pad + 17f * density, paint)
            paint.color = 0xFFE1E7EF.toInt()
            paint.textSize = 10f * density
            canvas.drawText(status.take(48), pad + 10f * density, pad + 36f * density, paint)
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
