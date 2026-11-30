package cc.catsuki.nekoplay

import androidx.media3.common.C
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 安卓的仪表采样：挂在 ExoPlayer 音频处理链上的 TeeAudioProcessor 把即将送进 AudioTrack 的 PCM 抄一份。
 * 不需要麦克风权限（系统 Visualizer 要）。没人用仪表时 handleBuffer 直接返回，几乎零开销。
 * 注意：这里在系统音效（均衡器 DynamicsProcessing）之前，仪表看到的是均衡前的声音。
 */
class AndroidTap : AudioTap, TeeAudioProcessor.AudioBufferSink {
    private val frames = 65536L
    private val ring = FloatArray((frames * 2).toInt())
    @Volatile private var total = 0L
    @Volatile private var users = 0
    @Volatile private var rate = 48000
    @Volatile private var channels = 2
    @Volatile private var encoding = C.ENCODING_PCM_16BIT

    override val sampleRate: Int get() = rate
    // ExoPlayer 默认的 PCM AudioTrack 缓冲大约 250ms：这里抄到的声音要再过这么久才真正放出来
    override val leadMs: Int get() = 250
    @Synchronized override fun acquire(): String? { users++; return null }
    @Synchronized override fun release() { if (users > 0) users-- }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        rate = sampleRateHz; channels = channelCount; this.encoding = encoding
    }

    // 音频线程调用：只写环形缓冲，不分配内存
    override fun handleBuffer(buffer: ByteBuffer) {
        if (users == 0) return
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val ch = channels.coerceAtLeast(1)
        val bytes = when (encoding) { C.ENCODING_PCM_FLOAT -> 4; C.ENCODING_PCM_16BIT -> 2; else -> return }
        val n = b.remaining() / (bytes * ch)
        var t = total
        for (i in 0 until n) {
            val base = b.position() + i * bytes * ch
            val l = sample(b, base, bytes)
            val r = if (ch > 1) sample(b, base + bytes, bytes) else l
            val k = ((t and (frames - 1)) * 2).toInt()
            ring[k] = l; ring[k + 1] = r
            t++
        }
        total = t
    }
    private fun sample(b: ByteBuffer, at: Int, bytes: Int) = if (bytes == 4) b.getFloat(at) else b.getShort(at) / 32768f

    override fun read(out: FloatArray, maxFrames: Int, cursor: LongArray): Int {
        val end = total
        var from = cursor[0].coerceAtMost(end)
        val cap = minOf(maxFrames.toLong(), out.size / 2L, frames / 2)
        if (end - from > cap) from = end - cap
        val n = (end - from).toInt()
        for (i in 0 until n) {
            val k = (((from + i) and (frames - 1)) * 2).toInt()
            out[i * 2] = ring[k]; out[i * 2 + 1] = ring[k + 1]
        }
        cursor[0] = end
        return n
    }
}
