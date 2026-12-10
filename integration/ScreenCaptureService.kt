package com.letitchessify.offline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    private val cleaning = AtomicBoolean(false)
    private var attempts = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CAPTURE_NOW) {
            handler?.postDelayed({ captureFrame() }, 700L)
            return START_NOT_STICKY
        }

        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode == 0 || data == null) {
            sendResult("Системное разрешение на захват отсутствует.")
            stopSelf()
            return START_NOT_STICKY
        }
        startProjection(resultCode, data)
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)

            worker = HandlerThread("ChessAIScreenCapture").also { it.start() }
            handler = Handler(worker!!.looper)
            imageReader = ImageReader.newInstance(
                metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 3
            )
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!cleaning.get()) {
                        sendResult("Системный захват экрана был остановлен.")
                        cleanup(stopProjection = false)
                    }
                }
            }, handler)
            virtualDisplay = projection?.createVirtualDisplay(
                "ChessAI-Display",
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                handler
            )
            if (virtualDisplay == null) error("Не удалось создать виртуальный экран")
        } catch (e: Exception) {
            sendResult("Не удалось запустить захват: ${e.message ?: "ошибка"}")
            cleanup()
        }
    }

    private fun captureFrame() {
        if (cleaning.get()) return
        try {
            val image = imageReader?.acquireLatestImage()
            if (image == null) {
                attempts++
                if (attempts < 12) {
                    handler?.postDelayed({ captureFrame() }, 180L)
                } else {
                    sendResult("Не удалось получить кадр. Повтори захват.")
                    cleanup()
                }
                return
            }
            image.use { frame ->
                val plane = frame.planes[0]
                val pixelStride = plane.pixelStride
                val rowPadding = plane.rowStride - pixelStride * frame.width
                val paddedWidth = frame.width + rowPadding / pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, frame.height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                val bitmap = Bitmap.createBitmap(padded, 0, 0, frame.width, frame.height)
                padded.recycle()
                val output = File(cacheDir, "chess-screen-${System.currentTimeMillis()}.jpg")
                FileOutputStream(output).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                bitmap.recycle()
                sendResult("Снимок экрана получен.", output.absolutePath)
            }
            cleanup()
        } catch (e: Exception) {
            sendResult("Ошибка снимка: ${e.message ?: "неизвестно"}")
            cleanup()
        }
    }

    private fun sendResult(message: String, path: String? = null) {
        sendBroadcast(Intent(ACTION_RESULT).setPackage(packageName).apply {
            putExtra(EXTRA_MESSAGE, message)
            if (path != null) putExtra(EXTRA_PATH, path)
        })
    }

    private fun buildNotification(): Notification {
        val captureIntent = Intent(this, ScreenCaptureActionReceiver::class.java).setAction(ACTION_CAPTURE_NOW)
        val pending = PendingIntent.getBroadcast(
            this, 734, captureIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = Intent(this, ScreenCaptureActionReceiver::class.java).setAction(ACTION_CANCEL)
        val cancelPending = PendingIntent.getBroadcast(
            this, 735, cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
                      else Notification.Builder(this)
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Chess AI — захват экрана активен")
            .setContentText("Перейди в шахматы и нажми «Снять доску» ниже")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_camera),
                "Снять доску",
                pending
            ).build())
            .addAction(Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Отмена",
                cancelPending
            ).build())
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Chess AI — захват экрана", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun cleanup(stopProjection: Boolean = true) {
        if (!cleaning.compareAndSet(false, true)) return
        try { virtualDisplay?.release() } catch (_: Exception) { }
        try { imageReader?.close() } catch (_: Exception) { }
        val active = projection
        projection = null
        if (stopProjection) try { active?.stop() } catch (_: Exception) { }
        virtualDisplay = null
        imageReader = null
        worker?.quitSafely()
        worker = null
        handler = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CAPTURE_NOW = "com.letitchessify.offline.CAPTURE_NOW"
        const val ACTION_CANCEL = "com.letitchessify.offline.CANCEL_CAPTURE"
        const val ACTION_RESULT = "com.letitchessify.offline.SCREEN_CAPTURE_RESULT"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_PATH = "path"
        private const val CHANNEL_ID = "chess_ai_screen_capture"
        private const val NOTIFICATION_ID = 743
    }
}

class ScreenCaptureActionReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ScreenCaptureService.ACTION_CANCEL) {
            context.sendBroadcast(Intent(ScreenCaptureService.ACTION_RESULT).setPackage(context.packageName).apply {
                putExtra(ScreenCaptureService.EXTRA_MESSAGE, "Захват экрана отменён.")
            })
            context.stopService(Intent(context, ScreenCaptureService::class.java))
            return
        }
        val serviceIntent = Intent(context, ScreenCaptureService::class.java)
            .setAction(ScreenCaptureService.ACTION_CAPTURE_NOW)
        ContextCompat.startForegroundService(context, serviceIntent)
    }
}
