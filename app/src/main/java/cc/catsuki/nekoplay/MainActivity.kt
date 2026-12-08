package cc.catsuki.nekoplay

import android.Manifest
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_OPEN_PLAYER = "cc.catsuki.nekoplay.OPEN_PLAYER"
        /** 桌面图标快捷方式：进听歌识曲并开始听（#44） */
        const val ACTION_RECOGNIZE = "cc.catsuki.nekoplay.RECOGNIZE"
        fun openPlayerPendingIntent(ctx: android.content.Context, reqCode: Int): android.app.PendingIntent {
            val intent = android.content.Intent(ctx, MainActivity::class.java).apply {
                action = ACTION_OPEN_PLAYER
                flags = android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return android.app.PendingIntent.getActivity(
                ctx, reqCode, intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }

    private var controller: ListenableFuture<MediaController>? = null

    override fun onCreate(s: Bundle?) {
        if (s == null) Perf.markLaunch()
        super.onCreate(s)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        AndroidPlat.attachFrameMetrics(window, this)
        if (s == null) Perf.start()
        if (s == null) Store.refreshAll()
        setContent { NekoTheme { Root() } }
        handleIntent(intent)
        updateShortcuts()
    }

    /** 长按桌面图标的「听歌识曲」（#44）：功能开着、有麦克风才放；文字跟应用里选的语言 */
    private fun updateShortcuts() {
        if (android.os.Build.VERSION.SDK_INT < 25) return
        val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
        runCatching {
            if (!Features.on("recog") || Plat.impl.mic == null) { sm.removeDynamicShortcuts(listOf("recognize")); return }
            sm.dynamicShortcuts = listOf(
                android.content.pm.ShortcutInfo.Builder(this, "recognize")
                    .setShortLabel(tr("听歌识曲")).setLongLabel(tr("听歌识曲：认出正在放的歌"))
                    .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.sc_recognize))
                    .setIntent(android.content.Intent(this, MainActivity::class.java).setAction(ACTION_RECOGNIZE))
                    .build()
            )
        }
    }

    override fun onNewIntent(i: android.content.Intent) { super.onNewIntent(i); setIntent(i); handleIntent(i) }
    /** 处理外部跳回（登录回调 / 点击通知栏直接进入播放页） */
    private fun handleIntent(i: android.content.Intent?) {
        if (i?.action == ACTION_OPEN_PLAYER) PlayerBus.open()
        if (i?.action == ACTION_RECOGNIZE) { RecognizeBus.open(); i.action = null }
        i?.dataString?.takeIf { it.startsWith("nekoplay:") || "ptlogin2.qq.com/jump" in it }?.let { DeepLink.url.value = it }
    }

    override fun onStart() {
        super.onStart()
        // 连上播放服务：通知栏、锁屏和耳机按键靠它
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        Engine.savePosition()
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onStop()
    }
}

