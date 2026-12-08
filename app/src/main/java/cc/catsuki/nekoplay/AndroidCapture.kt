package cc.catsuki.nekoplay

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 内录与浮窗（#42）的共享状态。系统的录制授权（MediaProjection）由 [RecognizeService] 持有：
 * 识曲页用「本机声音」或者浮窗开着时保留，两边都不用了就收回。
 */
object CaptureHub {
    val projection = MutableStateFlow<MediaProjection?>(null)
    val bubble = MutableStateFlow(false)
    /** 识曲页开着（它可能随时要用内录） */
    @Volatile var page = false

    fun hasMic(ctx: Context) = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** 系统的「开始录制」确认；安卓 14+ 直接要整个屏幕（单个应用的共享录不到别的应用的声音） */
    fun captureIntent(ctx: Context): Intent {
        val m = ctx.getSystemService(MediaProjectionManager::class.java)
        return if (Build.VERSION.SDK_INT >= 34) m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else m.createScreenCaptureIntent()
    }

    /** 录别的应用正在放的媒体声音；本应用自己的声音不录 */
    @RequiresApi(29) @SuppressLint("MissingPermission")
    fun openPlayback(ctx: Context): MicStream {
        val mp = projection.value ?: throw SourceError("录制授权已经结束，重新点一下授权")
        if (!hasMic(ctx)) throw SourceError("没有录音权限")
        val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(Process.myUid()).build()
        for (rate in intArrayOf(44100, 48000)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val rec = runCatching {
                AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg)
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    .setBufferSizeInBytes(maxOf(min, rate)).build()
            }.getOrNull() ?: continue
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); continue }
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { rec.release(); continue }
            return Pcm16Stream(rec, rate)
        }
        throw SourceError("本机声音录不了")
    }
}

/** 16 位单声道 AudioRecord → MicStream */
internal class Pcm16Stream(private val rec: AudioRecord, override val sampleRate: Int) : MicStream {
    private var shorts = ShortArray(0)
    override fun read(out: FloatArray): Int {
        if (shorts.size < out.size) shorts = ShortArray(out.size)
        val n = rec.read(shorts, 0, out.size)
        for (i in 0 until n) out[i] = shorts[i] / 32768f
        return n
    }
    override fun close() { runCatching { rec.stop() }; rec.release() }
}

/** 识曲页的「本机声音」（安卓 10+） */
class AndroidDeviceAudio(private val ctx: Context) : DeviceAudio {
    @Composable override fun permission(): Pair<Boolean, () -> Unit> {
        val c = LocalContext.current
        val proj by CaptureHub.projection.collectAsState()
        var mic by remember { mutableStateOf(CaptureHub.hasMic(c)) }
        DisposableEffect(Unit) { CaptureHub.page = true; onDispose { } }
        val projL = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val d = r.data
            if (r.resultCode == Activity.RESULT_OK && d != null) RecognizeService.startCapture(c, r.resultCode, d, bubble = false)
        }
        val micL = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> mic = ok; if (ok) projL.launch(CaptureHub.captureIntent(c)) }
        return (mic && proj != null) to { if (!CaptureHub.hasMic(c)) micL.launch(Manifest.permission.RECORD_AUDIO) else projL.launch(CaptureHub.captureIntent(c)) }
    }

    override fun open(): MicStream =
        if (Build.VERSION.SDK_INT >= 29) CaptureHub.openPlayback(ctx) else throw SourceError("安卓 10 以上才能录本机声音")

    override fun release() {
        CaptureHub.page = false
        if (!CaptureHub.bubble.value && CaptureHub.projection.value != null) RecognizeService.stop(ctx)
    }
}

/** 浮窗识曲：依次要「显示在其他应用上层」、录音权限、安卓 10+ 的录制确认，都有了再开浮窗 */
class AndroidFloat(private val ctx: Context) : FloatRecognize {
    override val showing: StateFlow<Boolean> = CaptureHub.bubble

    @Composable override fun toggler(): (Boolean) -> Unit {
        val c = LocalContext.current
        val step = remember { arrayOf<() -> Unit>({}) }
        val projL = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val d = r.data
            if (r.resultCode == Activity.RESULT_OK && d != null) RecognizeService.startCapture(c, r.resultCode, d, bubble = true)
        }
        val micL = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) step[0]() }
        val overlayL = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (Settings.canDrawOverlays(c)) step[0]() }
        step[0] = {
            when {
                !Settings.canDrawOverlays(c) -> overlayL.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.packageName)))
                !CaptureHub.hasMic(c) -> micL.launch(Manifest.permission.RECORD_AUDIO)
                Build.VERSION.SDK_INT >= 29 && CaptureHub.projection.value == null -> projL.launch(CaptureHub.captureIntent(c))
                else -> RecognizeService.bubble(c, true)
            }
        }
        return { on -> if (on) step[0]() else RecognizeService.bubble(c, false) }
    }
}
