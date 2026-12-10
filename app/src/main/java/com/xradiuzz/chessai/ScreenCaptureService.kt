package com.xradiuzz.chessai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.pm.ServiceInfo
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
import java.io.File
import java.io.FileOutputStream

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTIFICATION_ID, buildNotification())
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                   else intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (resultCode == 0 || data == null) {
            sendResult("Не удалось начать захват: нет системного разрешения.")
            cleanup()
            return START_NOT_STICKY
        }
        beginCapture(resultCode, data)
        return START_NOT_STICKY
    }

    private fun beginCapture(resultCode: Int, data: Intent) {
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            worker = HandlerThread("ChessScreenCapture").also { it.start() }
            handler = Handler(worker!!.looper)
            reader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, android.graphics.PixelFormat.RGBA_8888, 2)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { cleanup() }
            }, handler)
            virtualDisplay = projection?.createVirtualDisplay(
                "ChessAI-Screen", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, handler
            )
            handler?.postDelayed({ saveFrame() }, 1000)
        } catch (error: Exception) {
            sendResult("Ошибка захвата: " + (error.message ?: "неизвестно"))
            cleanup()
        }
    }

    private fun saveFrame() {
        try {
            val image = reader?.acquireLatestImage()
            if (image == null) {
                handler?.postDelayed({ saveFrame() }, 300)
                return
            }
            image.use {
                val plane = it.planes[0]
                val rowPadding = plane.rowStride - plane.pixelStride * it.width
                val padded = Bitmap.createBitmap(it.width + rowPadding / plane.pixelStride, it.height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                val bitmap = Bitmap.createBitmap(padded, 0, 0, it.width, it.height)
                padded.recycle()
                val output = File(filesDir, "screen-" + System.currentTimeMillis() + ".jpg")
                FileOutputStream(output).use { stream -> bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream) }
                bitmap.recycle()
                sendResult("Снимок экрана сохранён локально.", output.absolutePath)
            }
        } catch (error: Exception) {
            sendResult("Ошибка сохранения: " + (error.message ?: "неизвестно"))
        } finally {
            cleanup()
        }
    }

    private fun sendResult(message: String, path: String? = null) {
        sendBroadcast(Intent(ACTION_CAPTURE_RESULT).setPackage(packageName).apply {
            putExtra(EXTRA_MESSAGE, message)
            if (path != null) putExtra(EXTRA_PATH, path)
        })
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Chess AI capture", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
                      else Notification.Builder(this)
        return builder.setContentTitle("Chess AI")
            .setContentText("Выполняется разрешённый захват экрана")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()
    }

    private fun cleanup() {
        try { virtualDisplay?.release() } catch (_: Exception) { }
        try { reader?.close() } catch (_: Exception) { }
        val activeProjection = projection
        projection = null
        try { activeProjection?.stop() } catch (_: Exception) { }
        virtualDisplay = null
        reader = null
        worker?.quitSafely()
        worker = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CAPTURE_RESULT = "com.xradiuzz.chessai.CAPTURE_RESULT"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_PATH = "path"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "chess_capture"
        private const val NOTIFICATION_ID = 41
    }
}