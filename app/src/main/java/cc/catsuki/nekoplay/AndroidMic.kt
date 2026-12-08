package cc.catsuki.nekoplay

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/** 安卓麦克风（#34 听歌识曲）：16 位单声道，按常见采样率依次尝试；用之前要有录音权限 */
class AndroidMic(private val ctx: Context) : Mic {
    @Composable override fun permission(): Pair<Boolean, () -> Unit> {
        val c = LocalContext.current
        var ok by remember { mutableStateOf(ContextCompat.checkSelfPermission(c, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
        val l = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok = it }
        return ok to { l.launch(Manifest.permission.RECORD_AUDIO) }
    }

    @SuppressLint("MissingPermission")
    override fun open(): MicStream {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) throw SourceError("没有麦克风权限")
        for (rate in intArrayOf(44100, 48000, 16000)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val rec = runCatching { AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 2 * 2)) }.getOrNull() ?: continue
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); continue }
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { rec.release(); throw SourceError("麦克风被别的应用占用") }
            return RecStream(rec, rate)
        }
        throw SourceError("麦克风打不开")
    }

    private class RecStream(private val rec: AudioRecord, override val sampleRate: Int) : MicStream {
        private var shorts = ShortArray(0)
        override fun read(out: FloatArray): Int {
            if (shorts.size < out.size) shorts = ShortArray(out.size)
            val n = rec.read(shorts, 0, out.size)
            for (i in 0 until n) out[i] = shorts[i] / 32768f
            return n
        }
        override fun close() { runCatching { rec.stop() }; rec.release() }
    }
}
