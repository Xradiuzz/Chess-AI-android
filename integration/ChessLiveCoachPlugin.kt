package com.letitchessify.offline
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.ActivityResult
import androidx.core.content.ContextCompat
import com.getcapacitor.*
import com.getcapacitor.annotation.*
@CapacitorPlugin(name="ChessLiveCoach")
class ChessLiveCoachPlugin:Plugin(){
 @PluginMethod fun start(call:PluginCall){
  if(!Settings.canDrawOverlays(context)){
   activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+context.packageName)))
   call.reject("Разреши Chess AI отображаться поверх других приложений, затем снова нажми Live Coach.");return
  }
  val mgr=context.getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
  startActivityForResult(call,mgr.createScreenCaptureIntent(),"projectionResult")
 }
 @ActivityCallback private fun projectionResult(call:PluginCall?,result:ActivityResult){
  if(call==null)return
  if(result.resultCode!=Activity.RESULT_OK||result.data==null){call.reject("Разрешение на захват экрана не предоставлено.");return}
  val service=Intent(context,ChessLiveCoachService::class.java).apply{
   putExtra(ChessLiveCoachService.EXTRA_CODE,result.resultCode);putExtra(ChessLiveCoachService.EXTRA_DATA,result.data)
   putExtra(ChessLiveCoachService.EXTRA_SIDE,call.getString("side")?:"w")
  }
  try{ContextCompat.startForegroundService(context,service);call.resolve(JSObject().put("success",true))}
  catch(e:Exception){call.reject("Не удалось запустить Live Coach: "+e.message)}
 }
 @PluginMethod fun stop(call:PluginCall){context.stopService(Intent(context,ChessLiveCoachService::class.java));call.resolve(JSObject().put("success",true))}
}
