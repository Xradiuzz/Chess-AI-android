package com.letitchessify.offline

import android.app.Activity
import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.util.Base64
import androidx.activity.result.ActivityResult
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.ActivityCallback
import com.getcapacitor.annotation.PermissionCallback
import com.getcapacitor.annotation.Permission
import com.getcapacitor.PermissionState
import com.getcapacitor.annotation.CapacitorPlugin
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@CapacitorPlugin(name = "ChessScreenCapture", permissions = [Permission(alias = "notifications", strings = [Manifest.permission.POST_NOTIFICATIONS])])
class ChessScreenCapturePlugin : Plugin() {
    private var receiver: BroadcastReceiver? = null
    private var activeCall: PluginCall? = null
    private val finished = AtomicBoolean(false)

    @PluginMethod
    fun captureScreen(call: PluginCall) {
        if (activeCall != null) {
            call.reject("Захват уже выполняется.")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notifications") != PermissionState.GRANTED) {
            requestPermissionForAlias("notifications", call, "handleNotificationPermission")
            return
        }
        launchScreenPermission(call)
    }

    @PermissionCallback
    private fun handleNotificationPermission(call: PluginCall) {
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notifications") != PermissionState.GRANTED) {
            call.reject("Разреши уведомления Chess AI, чтобы нажимать кнопку снимка поверх шахматного приложения.")
            return
        }
        launchScreenPermission(call)
    }

    private fun launchScreenPermission(call: PluginCall) {
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(call, manager.createScreenCaptureIntent(), "handlePermissionResult")
    }

    @ActivityCallback
    private fun handlePermissionResult(call: PluginCall?, result: ActivityResult) {
        if (call == null) return
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            call.reject("Разрешение на захват экрана не предоставлено.")
            return
        }

        activeCall = call
        finished.set(false)
        call.setKeepAlive(true)

        val resultReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (finished.getAndSet(true)) return
                val message = intent?.getStringExtra(ScreenCaptureService.EXTRA_MESSAGE) ?: "Захват завершён."
                val path = intent?.getStringExtra(ScreenCaptureService.EXTRA_PATH)
                val current = activeCall
                activeCall = null
                try { context?.unregisterReceiver(this) } catch (_: Exception) { }
                receiver = null
                if (path == null) {
                    current?.reject(message)
                    current?.setKeepAlive(false)
                    return
                }
                try {
                    val bytes = File(path).readBytes()
                    val out = JSObject()
                    out.put("success", true)
                    out.put("imageBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    out.put("message", message)
                    current?.resolve(out)
                    current?.setKeepAlive(false)
                    File(path).delete()
                } catch (e: Exception) {
                    current?.reject("Не удалось прочитать снимок: ${e.message}")
                    current?.setKeepAlive(false)
                }
            }
        }
        receiver = resultReceiver
        val filter = IntentFilter(ScreenCaptureService.ACTION_RESULT)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(resultReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(resultReceiver, filter)
        }

        val serviceIntent = Intent(context, ScreenCaptureService::class.java).apply {
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
            putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
        }
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (e: Exception) {
            try { context.unregisterReceiver(resultReceiver) } catch (_: Exception) { }
            receiver = null
            activeCall = null
            call.setKeepAlive(false)
            call.reject("Не удалось запустить сервис захвата: ${e.message}")
        }
    }

    override fun handleOnDestroy() {
        receiver?.let { try { context.unregisterReceiver(it) } catch (_: Exception) { } }
        receiver = null
        activeCall?.setKeepAlive(false)
        activeCall?.reject("Экран захвата закрыт.")
        activeCall = null
        super.handleOnDestroy()
    }
}
