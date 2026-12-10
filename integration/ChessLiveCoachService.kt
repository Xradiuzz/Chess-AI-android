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

class ChessLiveCoachService : Service() {
 private var projection: MediaProjection?=null
 private var display: VirtualDisplay?=null
 private var reader: ImageReader?=null
 private var thread: HandlerThread?=null
 private var worker: Handler?=null
 private var coachView: CoachView?=null
 private val stopped=AtomicBoolean(false)
 private lateinit var models: ModelRunner
 private lateinit var engine: StockfishEngine
 private var side="w"
 private var lastPlacement=""
 private var lastFen=""
 override fun onBind(intent: Intent?): IBinder?=null
 override fun onStartCommand(intent: Intent?,flags:Int,startId:Int):Int {
  if(intent?.action==ACTION_STOP){ stopCoach(); return START_NOT_STICKY }
  if(projection!=null) return START_STICKY
  side=intent?.getStringExtra(EXTRA_SIDE) ?: "w"
  if(Build.VERSION.SDK_INT>=26) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"Chess AI Live Coach",NotificationManager.IMPORTANCE_LOW))
  val stop=PendingIntent.getBroadcast(this,744,Intent(this,CoachActionReceiver::class.java).setAction(ACTION_STOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  val builder=if(Build.VERSION.SDK_INT>=26) Notification.Builder(this,CHANNEL) else Notification.Builder(this)
  val note=builder.setSmallIcon(android.R.drawable.ic_menu_search).setContentTitle("Chess AI — Live Coach").setContentText("Анализ экрана активен").setOngoing(true).addAction(Notification.Action.Builder(null,"Остановить",stop).build()).build()
  if(Build.VERSION.SDK_INT>=29) startForeground(744,note,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(744,note)
  try {
   check(Settings.canDrawOverlays(this)){"Нет разрешения отображаться поверх других приложений"}
   models=ModelRunner(this); engine=StockfishEngine(this).apply{depth=20;moveTimeMs=1400L}
   val wm=getSystemService(WINDOW_SERVICE) as WindowManager
   val metrics=android.util.DisplayMetrics()
   @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(metrics)
   coachView=CoachView(this)
   wm.addView(coachView,WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT))
   val code=intent?.getIntExtra(EXTRA_CODE,Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
   val data=if(Build.VERSION.SDK_INT>=33) intent?.getParcelableExtra(EXTRA_DATA,Intent::class.java) else { @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA) }
   check(data!=null && code==Activity.RESULT_OK){"Нет разрешения MediaProjection"}
   projection=(getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code,data!!)
   thread=HandlerThread("ChessLiveCoach").also{it.start()}; worker=Handler(thread!!.looper)
   reader=ImageReader.newInstance(metrics.widthPixels,metrics.heightPixels,PixelFormat.RGBA_8888,3)
   projection?.registerCallback(object:MediaProjection.Callback(){override fun onStop(){stopCoach()}},worker)
   display=projection?.createVirtualDisplay("ChessAI-Live",metrics.widthPixels,metrics.heightPixels,metrics.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader!!.surface,null,worker)
   check(display!=null){"VirtualDisplay не создан"}
   coachView?.setStatus("Ищу шахматную доску")
   worker?.postDelayed({processFrame()},900L)
  } catch(e:Exception){android.util.Log.e("ChessLiveCoach","start failed",e);stopCoach()}
  return START_NOT_STICKY
 }
 private fun processFrame(){
  if(stopped.get())return
  try{
   val img=reader?.acquireLatestImage()
   if(img==null){worker?.postDelayed({processFrame()},300L);return}
   val bmp=img.use{f->
    val p=f.planes[0]; val pw=f.width+(p.rowStride-p.pixelStride*f.width)/p.pixelStride
    val padded=Bitmap.createBitmap(pw,f.height,Bitmap.Config.ARGB_8888);padded.copyPixelsFromBuffer(p.buffer)
    val out=Bitmap.createBitmap(padded,0,0,f.width,f.height);padded.recycle();out
   }
   val small=models.downscaleBitmapIfNeeded(bmp,1000)
   val sx=bmp.width.toFloat()/small.width;val sy=bmp.height.toFloat()/small.height
   val found=models.detectCornersDigital(small)
   if(found.success && found.grid!=null){
    val pos=models.classifyBoardDigital(small,found.grid,side)
    val placement=pos.fen.substringBefore(" ")
    if(lastPlacement.isNotEmpty() && placement!=lastPlacement) side=if(side=="w") "b" else "w"
    lastPlacement=placement
    val fen=placement+" "+side+" - - 0 1"
    if(fen!=lastFen){
    lastFen=fen
    val result=engine.analyze(fen,4)
    val arrows=result.bestMoves.mapIndexedNotNull{idx,m->
     if(m.uci.length<4)return@mapIndexedNotNull null
     val ff=m.uci[0]-'a';val fr=m.uci[1].digitToIntOrNull()?:return@mapIndexedNotNull null
     val tf=m.uci[2]-'a';val tr=m.uci[3].digitToIntOrNull()?:return@mapIndexedNotNull null
     fun center(file:Int,rank:Int):PointF{
      val row=8-rank;val g=found.grid!!
      val x=(g[row][file][0]+g[row][file+1][0]+g[row+1][file][0]+g[row+1][file+1][0])/4f
      val y=(g[row][file][1]+g[row][file+1][1]+g[row+1][file][1]+g[row+1][file+1][1])/4f
      return PointF(x.toFloat()*sx,y.toFloat()*sy)
     }
     CoachArrow(center(ff,fr),center(tf,tr),idx,m.san,if(m.evalType=="mate")"M"+(m.mateIn?: "") else String.format("%.1f",(m.evalCp?:0)/100.0))
    }
    coachView?.post{coachView?.setPosition(arrows,"Лучшая: "+(result.bestMoves.firstOrNull()?.san?:"—"),pos.warnings.firstOrNull())}
    }
   }else coachView?.post{coachView?.setStatus("Ищу шахматную доску")}
   if(small!==bmp)small.recycle();bmp.recycle()
  }catch(e:Exception){android.util.Log.w("ChessLiveCoach","frame error",e);coachView?.post{coachView?.setStatus("Ошибка распознавания — повтор")}}
  worker?.postDelayed({processFrame()},1800L)
 }
 private fun stopCoach(){
  if(!stopped.compareAndSet(false,true))return
  try{display?.release()}catch(_:Exception){};try{reader?.close()}catch(_:Exception){};try{projection?.stop()}catch(_:Exception){}
  try{coachView?.let{(getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it)}}catch(_:Exception){}
  coachView=null;display=null;reader=null;projection=null;thread?.quitSafely();thread=null;worker=null
  if(Build.VERSION.SDK_INT>=24)stopForeground(STOP_FOREGROUND_REMOVE)else{@Suppress("DEPRECATION") stopForeground(true)}
  stopSelf()
 }
 override fun onDestroy(){stopCoach();super.onDestroy()}
 data class CoachArrow(val from:PointF,val to:PointF,val index:Int,val san:String,val score:String)
 private class CoachView(c:Context):View(c){
  private val p=Paint(3);private var arrows:List<CoachArrow> = emptyList();private var status="Запуск";private var warning:String?=null
  private val colors=intArrayOf(Color.rgb(45,225,115),Color.rgb(255,190,45),Color.rgb(65,175,255),Color.rgb(195,110,255))
  fun setStatus(s:String){status=s;invalidate()}
  fun setPosition(a:List<CoachArrow>,s:String,w:String?){arrows=a;status=s;warning=w;invalidate()}
  override fun onDraw(c:Canvas){
   super.onDraw(c);val d=resources.displayMetrics.density
   arrows.forEach{a->p.color=colors[a.index.coerceIn(0,3)];p.strokeWidth=7*d;p.style=Paint.Style.STROKE;p.strokeCap=Paint.Cap.ROUND;c.drawLine(a.from.x,a.from.y,a.to.x,a.to.y,p)
    val ang=atan2(a.to.y-a.from.y,a.to.x-a.from.x);val len=23*d
    val path=Path().apply{moveTo(a.to.x,a.to.y);lineTo(a.to.x-len*cos(ang-.45f),a.to.y-len*sin(ang-.45f));lineTo(a.to.x-len*cos(ang+.45f),a.to.y-len*sin(ang+.45f));close()}
    p.style=Paint.Style.FILL;c.drawPath(path,p)
   }
   val x=12*d;p.color=0xD91B2028.toInt();c.drawRoundRect(x,x,x+248*d,x+58*d,12*d,12*d,p)
   p.color=Color.WHITE;p.textSize=14*d;c.drawText(("CHESS AI · "+status).take(34),x+10*d,x+23*d,p)
   p.color=0xFFE1E7EF.toInt();p.textSize=10*d;c.drawText(warning?.take(36)?:"До 4 линий · Stockfish офлайн",x+10*d,x+43*d,p)
   arrows.forEach{a->p.color=colors[a.index.coerceIn(0,3)];p.textSize=12*d;c.drawText(a.san+" "+a.score,(a.from.x+a.to.x)/2+5*d,(a.from.y+a.to.y)/2-5*d,p)}
  }
 }
 companion object{
  const val ACTION_STOP="com.xradiuzz.chessai.LIVE_STOP";const val EXTRA_CODE="projection_code";const val EXTRA_DATA="projection_data";const val EXTRA_SIDE="side"
  private const val CHANNEL="chess_ai_live_coach"
 }
}
class CoachActionReceiver:BroadcastReceiver(){override fun onReceive(context:Context,intent:Intent?){context.stopService(Intent(context,ChessLiveCoachService::class.java))}}
