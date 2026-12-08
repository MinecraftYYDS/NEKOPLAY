package cc.catsuki.nekoplay

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

/** 桌面端麦克风（#34 听歌识曲）：系统默认录音设备，16 位单声道，按常见采样率依次尝试 */
object DesktopMic : Mic {
    override fun open(): MicStream {
        var last: Exception? = null
        for (rate in floatArrayOf(44100f, 48000f, 16000f)) {
            val fmt = AudioFormat(rate, 16, 1, true, false)
            val info = DataLine.Info(TargetDataLine::class.java, fmt)
            if (!AudioSystem.isLineSupported(info)) continue
            val line = try { (AudioSystem.getLine(info) as TargetDataLine).also { it.open(fmt); it.start() } } catch (e: Exception) { last = e; continue }
            return LineStream(line, rate.toInt())
        }
        throw SourceError(if (last != null) "麦克风打不开：${last.message}" else "没有找到可用的麦克风")
    }

    private class LineStream(private val line: TargetDataLine, override val sampleRate: Int) : MicStream {
        private var bytes = ByteArray(0)
        override fun read(out: FloatArray): Int {
            if (bytes.size < out.size * 2) bytes = ByteArray(out.size * 2)
            val n = line.read(bytes, 0, out.size * 2) / 2
            for (i in 0 until n) out[i] = ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort() / 32768f
            return n
        }
        override fun close() { runCatching { line.stop(); line.close() } }
    }
}
