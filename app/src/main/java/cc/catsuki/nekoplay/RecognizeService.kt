package cc.catsuki.nekoplay

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * 听歌识曲的前台服务（#42）：持有系统的录制授权（内录要它），并在别的应用上层放浮窗。
 * 内录和浮窗都不用了就停掉；用户从系统的录制标记里停止录制时浮窗一起关。
 */
class RecognizeService : Service() {
    companion object {
        private const val CH = "recognize"
        private const val ID = 7401
        private const val ACTION_CAPTURE = "capture"
        private const val ACTION_BUBBLE = "bubble"
        private const val ACTION_STOP = "stop"

        /** 拿到录制确认后调用：启动前台服务、取得授权；[bubble] 顺带打开浮窗 */
        fun startCapture(ctx: Context, code: Int, data: Intent, bubble: Boolean) =
            ContextCompatStart(ctx, Intent(ctx, RecognizeService::class.java).setAction(ACTION_CAPTURE).putExtra("code", code).putExtra("data", data).putExtra("bubble", bubble))

        fun bubble(ctx: Context, on: Boolean) {
            if (!on && !CaptureHub.bubble.value) return
            ContextCompatStart(ctx, Intent(ctx, RecognizeService::class.java).setAction(ACTION_BUBBLE).putExtra("on", on))
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, RecognizeService::class.java)) }

        private fun ContextCompatStart(ctx: Context, i: Intent) {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var bubble: Bubble? = null
    private val onStop = object : MediaProjection.Callback() {
        override fun onStop() {
            CaptureHub.projection.value = null
            // 用户从系统里停止了录制：浮窗离不开内录（安卓 10+），一起关
            if (Build.VERSION.SDK_INT >= 29) { hideBubble(); stopSelf() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CAPTURE -> {
                goForeground(projection = true)
                val code = intent.getIntExtra("code", 0)
                @Suppress("DEPRECATION") val data = intent.getParcelableExtra<Intent>("data")
                val mp = data?.let { runCatching { getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, it) }.getOrNull() }
                if (mp == null) { stopIfIdle(); return START_NOT_STICKY }
                CaptureHub.projection.value?.let { old -> old.unregisterCallback(onStop); old.stop() }
                mp.registerCallback(onStop, main)
                CaptureHub.projection.value = mp
                if (intent.getBooleanExtra("bubble", false)) showBubble()
            }
            ACTION_BUBBLE -> {
                goForeground(projection = CaptureHub.projection.value != null)
                if (intent.getBooleanExtra("on", false)) showBubble() else { hideBubble(); stopIfIdle() }
            }
            ACTION_STOP -> { hideBubble(); stopSelf() }
            else -> stopIfIdle()
        }
        return START_NOT_STICKY
    }

    /** 浮窗关了、识曲页也不在用内录：收回授权并停掉服务 */
    private fun stopIfIdle() {
        if (bubble == null && (!CaptureHub.page || CaptureHub.projection.value == null)) stopSelf()
    }

    private fun goForeground(projection: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, tr("听歌识曲"), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false); setSound(null, null) })
        val stop = PendingIntent.getService(this, 1, Intent(this, RecognizeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this))
            .setSmallIcon(R.mipmap.ic_launcher_mono).setContentTitle(tr("听歌识曲"))
            .setContentText(if (bubble != null || CaptureHub.bubble.value) tr("浮窗识曲开着，点浮窗识别正在放的歌") else tr("正在使用本机声音识曲"))
            .setOngoing(true).setShowWhen(false)
            .addAction(Notification.Action.Builder(null, tr("停止识曲"), stop).build())
        val n = b.build()
        if (Build.VERSION.SDK_INT >= 29 && projection) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(ID, n)
    }

    private fun showBubble() {
        if (bubble != null) return
        bubble = Bubble(this) { hideBubble(); stopIfIdle() }.also { it.show() }
        CaptureHub.bubble.value = true
        goForeground(projection = CaptureHub.projection.value != null)
    }

    private fun hideBubble() {
        bubble?.hide(); bubble = null
        CaptureHub.bubble.value = false
    }

    override fun onDestroy() {
        hideBubble()
        CaptureHub.projection.value?.let { it.unregisterCallback(onStop); it.stop() }
        CaptureHub.projection.value = null
        super.onDestroy()
    }
}

/** 浮窗窗口：贴在屏幕左边或右边，拖动跟手，松手吸附到近的一边；位置记在 prefs */
private class Bubble(private val svc: Service, private val onClose: () -> Unit) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val prefs = Plat.prefs("ui")
    private val dp = svc.resources.displayMetrics.density
    private val onRight = mutableStateOf(prefs.getBoolean("bubbleRight", true))
    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or (if (onRight.value) Gravity.END else Gravity.START)
        x = 0; y = prefs.getInt("bubbleY", (svc.resources.displayMetrics.heightPixels * .35f).toInt())
    }
    private val owner = OverlayOwner()
    private var view: ComposeView? = null
    private var snap: ValueAnimator? = null

    fun show() {
        val v = ComposeView(svc).apply {
            setViewTreeLifecycleOwner(owner); setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                NekoTheme {
                    RecognizeBubble(
                        open = { if (Build.VERSION.SDK_INT >= 29 && CaptureHub.projection.value != null) CaptureHub.openPlayback(svc) else Plat.impl.mic!!.open() },
                        toRight = !onRight.value,
                        onDrag = { dx, dy -> drag(dx, dy) },
                        onDragEnd = { settle() },
                        onClose = onClose,
                    )
                }
            }
        }
        owner.start()
        wm.addView(v, lp); view = v
    }

    fun hide() {
        snap?.cancel()
        view?.let { runCatching { wm.removeView(it) } }; view = null
        owner.stop()
    }

    private fun drag(dx: Float, dy: Float) {
        val v = view ?: return
        snap?.cancel()
        lp.x += (if (onRight.value) -dx else dx).toInt(); lp.y += dy.toInt()
        wm.updateViewLayout(v, lp)
    }

    /** 松手：看方块中心在哪半边，换到那一边的锚点再滑过去 */
    private fun settle() {
        val v = view ?: return
        val sw = svc.resources.displayMetrics.widthPixels; val sh = svc.resources.displayMetrics.heightPixels
        val w = v.width
        val left = if (onRight.value) sw - lp.x - w else lp.x
        val toRight = left + w / 2 > sw / 2
        if (toRight != onRight.value) {
            onRight.value = toRight
            lp.gravity = Gravity.TOP or (if (toRight) Gravity.END else Gravity.START)
            lp.x = if (toRight) sw - left - w else left
        }
        lp.y = lp.y.coerceIn((24 * dp).toInt(), (sh - w - 48 * dp).toInt().coerceAtLeast(0))
        wm.updateViewLayout(v, lp)
        prefs.edit().putBoolean("bubbleRight", toRight).putInt("bubbleY", lp.y).apply()
        val from = lp.x
        snap = ValueAnimator.ofInt(from, 0).apply {
            duration = if (AnimStyle.off) 0 else Motion.standardMs.toLong().coerceAtLeast(1)
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { a -> val vv = view ?: return@addUpdateListener; lp.x = a.animatedValue as Int; wm.updateViewLayout(vv, lp) }
            start()
        }
    }
}

/** 浮窗里的 Compose 需要的生命周期和状态保存（不在 Activity 里） */
internal class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val reg = LifecycleRegistry(this)
    private val ctrl = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = reg
    override val savedStateRegistry: SavedStateRegistry get() = ctrl.savedStateRegistry
    fun start() { ctrl.performRestore(null); reg.currentState = Lifecycle.State.RESUMED }
    fun stop() { if (reg.currentState != Lifecycle.State.INITIALIZED) reg.currentState = Lifecycle.State.DESTROYED }
}
