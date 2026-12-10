package com.xradiuzz.chessai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class ChessOverlayService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "capture_result_code"
        const val EXTRA_RESULT_DATA = "capture_result_data"
        private const val CHANNEL_ID = "chess_capture"
        private const val NOTIFICATION_ID = 2401
    }

    private lateinit var wm: WindowManager
    private var bubble: View? = null
    private var panel: View? = null
    private var boardView: ChessBoardPreviewView? = null
    private var boardPlaceholder: View? = null
    private var boardWindowParams: WindowManager.LayoutParams? = null
    private var opacityLabel: TextView? = null
    private val preferences by lazy { getSharedPreferences("chess_overlay", MODE_PRIVATE) }
    private var statusView: TextView? = null
    private var moveView: TextView? = null
    private var boardSize = 264
    private var expanded = false
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams
    private lateinit var boardParams: LinearLayout.LayoutParams
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var framesReceived = 0
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensityDpi = 0
    private val recognitionExecutor = Executors.newSingleThreadExecutor()
    private val engineExecutor = Executors.newSingleThreadExecutor()
    private var captureWakeLock: PowerManager.WakeLock? = null
    private var lastRecognitionAtMs = 0L
    private val recognitionBusy = AtomicBoolean(false)
    private val pendingEngineRequest = AtomicReference<EngineRequest?>(null)
    private val engineWorkerRunning = AtomicBoolean(false)
    private data class EngineRequest(val fen: String, val placement: String)
    private val liveRecognizer by lazy { LiveBoardRecognizer(this) }
    private val positionTracker = ChessPositionTracker()
    private val stockfishDelegate = lazy { StockfishEngine(this) }
    private val stockfish by stockfishDelegate
    @Volatile private var lastAnalyzedFen: String? = null
    @Volatile private var latestPlacement: String? = null
    @Volatile private var latestBestMove: String? = null
    @Volatile private var latestBestMovePlacement: String? = null
    @Volatile private var lastEngineFailureAtMs = 0L
    private var pendingPlacement: String? = null
    private var pendingPlacementFrames = 0
    private var lastTrackerAttemptPlacement: String? = null
    private var lastTrackerFen: String? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode != 0 && data != null && projection == null) {
            startCaptureForeground()
            startScreenCapture(resultCode, data)
        }
        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Chess AI screen capture", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun startCaptureForeground() {
        val notification: Notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Chess AI · Live Coach")
                .setContentText("Захват экрана активен. Распознавание позиции готовится.")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Chess AI · Live Coach")
                .setContentText("Захват экрана активен.")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build()
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun startScreenCapture(resultCode: Int, data: Intent) {
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mediaProjection = manager.getMediaProjection(resultCode, data)
            projection = mediaProjection
            acquireCaptureWakeLock()

            // Use the physical display bounds, not the service/window's app metrics.
            val displayMetrics = DisplayMetrics()
            val display = (getSystemService(DISPLAY_SERVICE) as DisplayManager)
                .getDisplay(Display.DEFAULT_DISPLAY)
                ?: throw IllegalStateException("Default display is unavailable")
            display.getRealMetrics(displayMetrics)
            captureWidth = displayMetrics.widthPixels
            captureHeight = displayMetrics.heightPixels
            captureDensityDpi = displayMetrics.densityDpi

            captureThread = HandlerThread("ChessScreenCapture").also { it.start() }
            val handler = Handler(captureThread!!.looper)

            // Android 14+ expects the callback to be registered before creating the virtual display.
            mediaProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCapture()
                }

                override fun onCapturedContentResize(width: Int, height: Int) {
                    resizeCapture(width, height)
                }
            }, handler)

            imageReader = createImageReader(captureWidth, captureHeight, handler)
            virtualDisplay = mediaProjection.createVirtualDisplay(
                "ChessAI-Capture",
                captureWidth,
                captureHeight,
                captureDensityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface,
                null,
                handler
            )
            statusView?.post {
                statusView?.text = "ЗАХВАТ ЭКРАНА АКТИВЕН\nОжидание кадров Chess.com…"
            }
        } catch (error: Exception) {
            statusView?.post {
                statusView?.text = "ОШИБКА ЗАХВАТА: ${error.javaClass.simpleName}"
            }
            stopCapture()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun createImageReader(width: Int, height: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ reader ->
                val image = try {
                    reader.acquireLatestImage()
                } catch (_: IllegalStateException) {
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    framesReceived++
                    if (framesReceived == 1 || framesReceived % 60 == 0) {
                        statusView?.post {
                            statusView?.text = "ЗАХВАТ АКТИВЕН · КАДРЫ: $framesReceived\n${captureWidth}×${captureHeight} · Поиск доски…"
                        }
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    // Recognition is sampled at up to 4 Hz. A busy pass is skipped,
                    // never queued, so old screenshots cannot accumulate behind live play.
                    if (now - lastRecognitionAtMs >= 250L &&
                        recognitionBusy.compareAndSet(false, true)
                    ) {
                        lastRecognitionAtMs = now
                        val frame = imageToBitmap(image)
                        if (frame != null) {
                            try {
                                recognitionExecutor.execute {
                                    try {
                                        val result = liveRecognizer.recognize(frame)
                                        if (result == null || result.confidence < 0.78f) {
                                            pendingPlacement = null
                                            pendingPlacementFrames = 0
                                            statusView?.post {
                                                statusView?.text = "КАДР НЕ ПОДТВЕРЖДЁН · ПОВТОРЯЮ\nПоследняя достоверная позиция сохранена."
                                            }
                                        } else {
                                            if (result.placement == latestPlacement) {
                                                pendingPlacement = result.placement
                                                pendingPlacementFrames = 2
                                            } else if (pendingPlacement == result.placement) {
                                                pendingPlacementFrames++
                                            } else {
                                                pendingPlacement = result.placement
                                                pendingPlacementFrames = 1
                                            }

                                            if (pendingPlacementFrames >= 2) {
                                                val placement = result.placement
                                                val placementChanged = latestPlacement != placement
                                                if (placementChanged) {
                                                    latestPlacement = placement
                                                    boardView?.post { boardView?.setPlacement(placement) }
                                                }
                                                val fen = if (lastTrackerAttemptPlacement == placement) {
                                                    lastTrackerFen
                                                } else {
                                                    positionTracker.update(placement).also { trackedFen ->
                                                        lastTrackerAttemptPlacement = placement
                                                        lastTrackerFen = trackedFen
                                                    }
                                                }
                                                if (fen == null) {
                                                    if (placementChanged) {
                                                        // Invalidate any search for the previous board. It may
                                                        // finish later, but must never paint a stale move.
                                                        lastAnalyzedFen = null
                                                        pendingEngineRequest.set(null)
                                                    }
                                                    if (latestBestMovePlacement != placement) {
                                                        latestBestMove = null
                                                        latestBestMovePlacement = null
                                                        boardView?.post { boardView?.setBestMove(null) }
                                                    }
                                                    statusView?.post {
                                                        statusView?.text = "ДОСКА РАСПОЗНАНА · ${(result.confidence * 100).toInt()}%\nСверяю ход с легальной историей…"
                                                    }
                                                    if (latestBestMove == null) {
                                                        moveView?.post { moveView?.text = "STOCKFISH · СИНХРОНИЗАЦИЯ ПОЗИЦИИ" }
                                                    }
                                                } else if (fen == lastAnalyzedFen) {
                                                    val cachedMove = latestBestMove
                                                    if (cachedMove != null) {
                                                        boardView?.post { boardView?.setBestMove(cachedMove) }
                                                    } else if (lastEngineFailureAtMs > 0L &&
                                                        now - lastEngineFailureAtMs >= 3_000L
                                                    ) {
                                                        lastEngineFailureAtMs = 0L
                                                        queueEngineAnalysis(fen, placement)
                                                    }
                                                    statusView?.post {
                                                        statusView?.text = "ПОЗИЦИЯ СТАБИЛЬНА · ${(result.confidence * 100).toInt()}%\n${result.boardRect}"
                                                    }
                                                } else {
                                                    lastAnalyzedFen = fen
                                                    latestBestMove = null
                                                    latestBestMovePlacement = null
                                                    lastEngineFailureAtMs = 0L
                                                    boardView?.post { boardView?.setBestMove(null) }
                                                    moveView?.post { moveView?.text = "STOCKFISH · АНАЛИЗ…" }
                                                    statusView?.post {
                                                        statusView?.text = "ПОЗИЦИЯ СТАБИЛЬНА · ${(result.confidence * 100).toInt()}%\n${result.boardRect}"
                                                    }
                                                    queueEngineAnalysis(fen, placement)
                                                }
                                            } else {
                                                statusView?.post {
                                                    statusView?.text = "ПОДТВЕРЖДАЮ НОВУЮ ПОЗИЦИЮ · 1/2 КАДРА"
                                                }
                                            }
                                        }
                                    } catch (error: Exception) {
                                        pendingPlacement = null
                                        pendingPlacementFrames = 0
                                        statusView?.post {
                                            statusView?.text = "ОШИБКА РАСПОЗНАВАНИЯ: ${error.javaClass.simpleName}\n${error.message ?: "Нет деталей"}"
                                        }
                                    } finally {
                                        frame.recycle()
                                        recognitionBusy.set(false)
                                    }
                                }
                            } catch (rejected: java.util.concurrent.RejectedExecutionException) {
                                frame.recycle()
                                recognitionBusy.set(false)
                            }
                        } else {
                            recognitionBusy.set(false)
                        }
                    }
                } finally {
                    image.close()
                }
            }, handler)
        }
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        return try {
            val plane = image.planes.first()
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val paddedWidth = image.width + (rowStride - pixelStride * image.width) / pixelStride
            val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            val buffer = plane.buffer
            buffer.rewind()
            padded.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            padded.recycle()
            cropped
        } catch (_: Exception) {
            null
        }
    }

    private fun placementToUnicode(placement: String): String {
        val pieces = mapOf(
            'P' to "♙", 'N' to "♘", 'B' to "♗", 'R' to "♖", 'Q' to "♕", 'K' to "♔",
            'p' to "♟", 'n' to "♞", 'b' to "♝", 'r' to "♜", 'q' to "♛", 'k' to "♚"
        )
        return placement.split('/').joinToString("\n") { rank ->
            buildString {
                rank.forEach { ch ->
                    if (ch.isDigit()) repeat(ch.digitToInt()) { append("· ") }
                    else append((pieces[ch] ?: "?") + " ")
                }
            }.trimEnd()
        }
    }

    private fun resizeCapture(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || captureThread == null) return
        if (width == captureWidth && height == captureHeight) return

        val handler = Handler(captureThread!!.looper)
        val newReader = try {
            createImageReader(width, height, handler)
        } catch (_: Exception) {
            return
        }

        try {
            virtualDisplay?.resize(width, height, captureDensityDpi)
            virtualDisplay?.setSurface(newReader.surface)
            val oldReader = imageReader
            imageReader = newReader
            captureWidth = width
            captureHeight = height
            oldReader?.close()
            statusView?.post {
                statusView?.text = "РАЗМЕР ЗАХВАТА ОБНОВЛЁН\n${width}×${height}"
            }
        } catch (_: Exception) {
            newReader.close()
        }
    }

    private fun acquireCaptureWakeLock() {
        if (captureWakeLock?.isHeld == true) return
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        captureWakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "ChessAI:LiveScreenRecognition"
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseCaptureWakeLock() {
        captureWakeLock?.let { lock ->
            if (lock.isHeld) runCatching { lock.release() }
        }
        captureWakeLock = null
    }

    private fun stopCapture() {
        releaseCaptureWakeLock()
        val oldProjection = projection
        projection = null
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        oldProjection?.stop()
        captureThread?.quitSafely()
        captureThread = null
        captureWidth = 0
        captureHeight = 0
        captureDensityDpi = 0
        pendingPlacement = null
        pendingPlacementFrames = 0
        lastRecognitionAtMs = 0L
    }

    private fun queueEngineAnalysis(fen: String, placement: String) {
        // Keep only the newest position. A slow old search must not build a queue
        // of obsolete Stockfish requests while the game continues.
        pendingEngineRequest.set(EngineRequest(fen, placement))
        startEngineWorker()
    }

    private fun startEngineWorker() {
        if (!engineWorkerRunning.compareAndSet(false, true)) return
        try {
            engineExecutor.execute {
                try {
                    while (true) {
                        val request = pendingEngineRequest.getAndSet(null) ?: break
                        try {
                            val bestMove = stockfish.bestMove(request.fen, 600)
                            if (lastAnalyzedFen == request.fen) {
                                latestBestMove = bestMove
                                latestBestMovePlacement = request.placement
                                lastEngineFailureAtMs = 0L
                                val moveDescription = describeMove(request.placement, bestMove)
                                moveView?.post {
                                    if (lastAnalyzedFen == request.fen && latestBestMove == bestMove) {
                                        boardView?.setBestMove(bestMove)
                                        moveView?.text = "ЛУЧШИЙ ХОД · $moveDescription\nUCI: $bestMove"
                                    }
                                }
                            }
                        } catch (engineError: Exception) {
                            if (lastAnalyzedFen == request.fen) {
                                lastEngineFailureAtMs = android.os.SystemClock.elapsedRealtime()
                                statusView?.post {
                                    statusView?.text = "ПОЗИЦИЯ РАСПОЗНАНА, ДВИЖОК ПЕРЕЗАПУСКАЕТСЯ\n${engineError.message ?: engineError.javaClass.simpleName}"
                                }
                                moveView?.post { moveView?.text = "STOCKFISH · ПОВТОРНАЯ ПОПЫТКА" }
                            }
                        }
                    }
                } finally {
                    engineWorkerRunning.set(false)
                    // Close the race where a new request arrives as this worker exits.
                    if (pendingEngineRequest.get() != null) startEngineWorker()
                }
            }
        } catch (rejected: java.util.concurrent.RejectedExecutionException) {
            engineWorkerRunning.set(false)
            throw rejected
        }
    }

    private fun describeMove(placement: String, uci: String): String {
        if (uci.length < 4) return uci
        val rows = placement.split('/')
        val file = uci[0] - 'a'
        val rankIndex = 8 - (uci[1].digitToIntOrNull() ?: 1)
        val piece = if (rankIndex in 0..7 && file in 0..7) {
            var col = 0
            var found = '.'
            for (ch in rows[rankIndex]) {
                if (ch in '1'..'8') col += ch.digitToInt()
                else {
                    if (col == file) { found = ch; break }
                    col++
                }
            }
            found
        } else '.'
        val glyph = when (piece.lowercaseChar()) {
            'p' -> "♟"; 'n' -> "♞"; 'b' -> "♝"; 'r' -> "♜"; 'q' -> "♛"; 'k' -> "♚"
            else -> "?"
        }
        val from = uci.substring(0, 2)
        val to = uci.substring(2, 4)
        val promotion = if (uci.length > 4) "=${uci[4].uppercaseChar()}" else ""
        return "$glyph $from → $to$promotion"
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
            boardView?.let { runCatching { wm.removeView(it) } }
            boardWindowParams = null
            panel?.let { runCatching { wm.removeView(it) } }
            panel = null
            boardView = null
            boardPlaceholder = null
            opacityLabel = null
            statusView = null
            moveView = null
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
        val dragHandle = TextView(this).apply {
            text = "⠿"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            background = rounded(Color.rgb(38, 47, 57), dp(18).toFloat())
        }
        header.addView(dragHandle, LinearLayout.LayoutParams(dp(38), dp(38)))
        header.addView(close, LinearLayout.LayoutParams(dp(38), dp(38)))
        root.addView(header)

        val board = ChessBoardPreviewView(this).apply {
            setPlacement(latestPlacement ?: "8/8/8/8/8/8/8/8")
            setBestMove(latestBestMove)
        }
        boardParams = LinearLayout.LayoutParams(dp(boardSize), dp(boardSize)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(5)
        }
        val placeholder = View(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        root.addView(placeholder, boardParams)
        boardView = board
        boardPlaceholder = placeholder

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        controls.addView(control("−") { resizeBoard(-24) }, LinearLayout.LayoutParams(dp(46), dp(38)))
        val sizeLabel = TextView(this).apply {
            text = "РАЗМЕР"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }
        controls.addView(sizeLabel, LinearLayout.LayoutParams(dp(90), dp(38)))
        controls.addView(control("+") { resizeBoard(24) }, LinearLayout.LayoutParams(dp(46), dp(38)))
        root.addView(controls)

        val opacityRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(5), dp(2), 0)
        }
        val transparency = preferences.getInt("board_transparency", 35).coerceIn(20, 85)
        val opacityText = TextView(this).apply {
            text = "ПРОЗРАЧНОСТЬ · $transparency%"
            textSize = 10f
            setTextColor(Color.LTGRAY)
        }
        opacityLabel = opacityText
        val opacitySeek = SeekBar(this).apply {
            max = 65
            progress = transparency - 20
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = (20 + progress).coerceIn(20, 85)
                    opacityText.text = "ПРОЗРАЧНОСТЬ · $value%"
                    preferences.edit().putInt("board_transparency", value).apply()
                    boardWindowParams?.let { params ->
                        params.alpha = 1f - value / 100f
                        boardView?.let { runCatching { wm.updateViewLayout(it, params) } }
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        opacityRow.addView(opacityText)
        opacityRow.addView(opacitySeek, LinearLayout.LayoutParams(-1, dp(34)))
        root.addView(opacityRow)

        val bestMove = TextView(this).apply {
            text = if (latestPlacement != null && latestBestMove != null) {
                "ЛУЧШИЙ ХОД · ${describeMove(latestPlacement!!, latestBestMove!!)}\nUCI: $latestBestMove"
            } else "STOCKFISH · ОЖИДАНИЕ ПОЗИЦИИ"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(184, 243, 107))
            setPadding(0, dp(10), 0, dp(4))
        }
        root.addView(bestMove)
        moveView = bestMove

        val status = TextView(this).apply {
            text = if (projection != null) "ЗАХВАТ ЭКРАНА АКТИВЕН\nРаспознавание Chess.com" else "ОЖИДАНИЕ ЗАХВАТА ЭКРАНА"
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(2), 0, dp(2))
        }
        root.addView(status)
        statusView = status

        panelParams = overlayParams(dp(boardSize + 24), WindowManager.LayoutParams.WRAP_CONTENT)
        panelParams.x = dp(8)
        panelParams.y = dp(290)
        panel = root
        wm.addView(root, panelParams)
        // The panel window normally covers the whole mini-board placeholder.
        // Exclude that rectangle from its touchable region so touches can pass
        // through both overlay windows to Chess.com underneath.
        root.viewTreeObserver.addOnComputeInternalInsetsListener { insets ->
            insets.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION)
            insets.touchableRegion.set(0, 0, root.width, root.height)
            val boardLeft = (root.width - dp(boardSize)) / 2
            val boardTop = dp(55)
            insets.touchableRegion.op(
                Rect(boardLeft, boardTop, boardLeft + dp(boardSize), boardTop + dp(boardSize)),
                Region.Op.DIFFERENCE
            )
        }
        dragHandle.setOnTouchListener(PanelDragListener(root, panelParams) {
            boardWindowParams?.let { params ->
                params.x = panelParams.x + dp(12)
                params.y = panelParams.y + dp(55)
                boardView?.let { runCatching { wm.updateViewLayout(it, params) } }
            }
        })
        val boardParamsWindow = overlayParams(dp(boardSize), dp(boardSize)).apply {
            x = panelParams.x + dp(12)
            y = panelParams.y + dp(55)
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            alpha = 1f - preferences.getInt("board_transparency", 35).coerceIn(20, 85) / 100f
        }
        boardWindowParams = boardParamsWindow
        wm.addView(board, boardParamsWindow)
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
        boardPlaceholder?.layoutParams = boardParams
        panelParams.width = dp(boardSize + 24)
        panel?.let { wm.updateViewLayout(it, panelParams) }
        boardWindowParams?.let { params ->
            params.width = dp(boardSize)
            params.height = dp(boardSize)
            runCatching { wm.updateViewLayout(board, params) }
        }
    }

    private inner class PanelDragListener(
        private val target: View,
        private val params: WindowManager.LayoutParams,
        private val onMoved: () -> Unit = {}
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
                    onMoved()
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
        stopCapture()
        boardView?.let { runCatching { wm.removeView(it) } }
        panel?.let { runCatching { wm.removeView(it) } }
        bubble?.let { runCatching { wm.removeView(it) } }
        panel = null
        boardView = null
        boardPlaceholder = null
        boardWindowParams = null
        bubble = null
        recognitionExecutor.shutdownNow()
        engineExecutor.shutdownNow()
        if (stockfishDelegate.isInitialized()) stockfish.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
