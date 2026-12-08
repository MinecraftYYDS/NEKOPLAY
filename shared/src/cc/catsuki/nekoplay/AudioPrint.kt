package cc.catsuki.nekoplay

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 听歌识曲的声纹（#34）。按 docs/audio-match.md 独立实现：
 * 单声道 PCM（-1..1，任意采样率）→ 8 kHz 频谱峰值 → 二进制 → zlib → AES → Base64，即网易云 audio/match 的 rawdata。
 */
internal object AudioPrint {
    const val RATE = 8000
    private const val N = 2048
    private const val HOP = 160
    private const val LO = 25
    private const val BINS = 999
    private const val FLOOR = 1.119209287026024e-6f
    private const val VERSION = "hyai_1.2.0_client_1.0.0"
    private const val KEY = "4B97221F27F02907"
    /** 服务端接受的 duration（秒） */
    val DURATIONS = intArrayOf(2, 3, 4, 6, 9, 12, 15)
    /** 实际时长和 duration 的差要在 1 秒以内；留一点余量 */
    private const val SLACK = 0.9

    data class Peak(val bin: Int, val frame: Int, val value: Float)
    class Print(val rawdata: String, val duration: Int, val seconds: Double, val peaks: Int)

    /** 片段有 [sec] 秒时：实际取多少秒、报给服务端的 duration。只截短不补零；太短返回 null */
    fun fit(sec: Double): Pair<Double, Int>? {
        if (!(sec >= DURATIONS.first() - SLACK)) return null
        val d = DURATIONS.last { it - SLACK <= sec }
        return min(sec, d + SLACK) to d
    }

    /** 从 [pcm]（采样率 [rate]）开头取一段算声纹；不够长返回 null */
    fun of(pcm: FloatArray, rate: Int): Print? {
        if (rate <= 0) return null
        val (sec, d) = fit(pcm.size.toDouble() / rate) ?: return null
        val n = (sec * RATE).roundToInt()
        val x = resample(pcm, rate, n)
        val p = peaks(x)
        val s = n.toDouble() / RATE
        return Print(encode(p, s.toFloat()), d, s, p.size)
    }

    /** 线性插值到 8 kHz，取 [count] 个采样（源数据不够的部分补 0） */
    fun resample(pcm: FloatArray, rate: Int, count: Int): FloatArray {
        val out = FloatArray(count)
        val step = rate.toDouble() / RATE
        for (i in 0 until count) {
            val pos = i * step
            val k = pos.toInt()
            if (k >= pcm.size) break
            val t = (pos - k).toFloat()
            out[i] = if (t == 0f || k + 1 >= pcm.size) pcm[k] else pcm[k] + (pcm[k + 1] - pcm[k]) * t
        }
        return out
    }

    private val WIN = DoubleArray(N) { 0.54 - 0.46 * cos(2 * PI * it / (N - 1)) }
    private val COS = DoubleArray(N / 2) { cos(2 * PI * it / N) }
    private val SIN = DoubleArray(N / 2) { sin(2 * PI * it / N) }
    private val REV = IntArray(N) { i -> var r = 0; var v = i; repeat(11) { r = (r shl 1) or (v and 1); v = v shr 1 }; r }

    /** 原地 FFT（基 2，迭代），X[k] = Σ x[n]·e^(−2πikn/N) */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until N) { val j = REV[i]; if (j > i) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t } }
        var len = 2
        while (len <= N) {
            val half = len / 2; val step = N / len
            for (s in 0 until N step len) for (k in 0 until half) {
                val wr = COS[k * step]; val wi = -SIN[k * step]
                val a = s + k; val b = a + half
                val tr = re[b] * wr - im[b] * wi; val ti = re[b] * wi + im[b] * wr
                re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti
            }
            len *= 2
        }
    }

    /** 8 kHz 采样的频谱峰值，按帧号、频点号排序；频点号是 FFT 下标 */
    fun peaks(x: FloatArray): List<Peak> {
        if (x.size < N) return emptyList()
        val frames = 1 + (x.size - N) / HOP
        // 对数幅度谱，按频点存：m[b * frames + f]
        val m = FloatArray(BINS * frames)
        val re = DoubleArray(N); val im = DoubleArray(N)
        for (f in 0 until frames) {
            val o = f * HOP
            for (i in 0 until N) { re[i] = x[o + i] * WIN[i]; im[i] = 0.0 }
            fft(re, im)
            for (b in 0 until BINS) { val k = b + LO; m[b * frames + f] = sqrt(re[k] * re[k] + im[k] * im[k]).toFloat() }
        }
        var sum = 0.0
        for (i in m.indices) { val v = ln(max(m[i], FLOOR).toDouble()).toFloat(); m[i] = v; sum += v }
        val mean = (sum / m.size).toFloat()
        for (i in m.indices) m[i] -= mean

        fun noneGreater(b: Int, f: Int, rb: Int, rf: Int, v: Float): Boolean {
            for (bb in max(0, b - rb)..min(BINS - 1, b + rb)) { val row = bb * frames; for (ff in max(0, f - rf)..min(frames - 1, f + rf)) if (m[row + ff] > v) return false }
            return true
        }
        fun mean(b: Int, f: Int, rb: Int, rf: Int): Float {
            var s = 0.0; var n = 0
            for (bb in max(0, b - rb)..min(BINS - 1, b + rb)) { val row = bb * frames; for (ff in max(0, f - rf)..min(frames - 1, f + rf)) { s += m[row + ff]; n++ } }
            return (s / n).toFloat()
        }
        val out = ArrayList<Peak>()
        for (b in 0 until BINS) {
            var f = 0
            while (f < frames) {
                val v = m[b * frames + f]
                if (!noneGreater(b, f, 1, 1, v)) { f++; continue }
                // 局部极大：去噪、竞争抑制都过了才留
                if (v > 0f) { val mu = mean(b, f, 10, 5); if ((mu > 2f || v - mu > 1f) && noneGreater(b, f, 30, 8, v)) out += Peak(b + LO, f, v) }
                f += 2
            }
        }
        out.sortWith(compareBy<Peak> { it.frame }.thenBy { it.bin })
        return out
    }

    /** 峰值 → rawdata */
    fun encode(peaks: List<Peak>, seconds: Float): String {
        val ver = VERSION.encodeToByteArray()
        val w = LeWriter(4 + ver.size + 12 + 5 + 4 + ver.size + 4 + 4 + peaks.size * 12)
        w.int(ver.size); w.bytes(ver); w.int(0); w.float(0f); w.float(seconds)
        w.bytes("FPVER".encodeToByteArray()); w.int(ver.size); w.bytes(ver)
        w.bytes("Peak".encodeToByteArray()); w.int(peaks.size)
        for (p in peaks) { w.int(p.bin); w.int(p.frame); w.float(p.value) }
        val c = Cipher.getInstance("AES/ECB/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(KEY.encodeToByteArray(), "AES"))
        return Base64.getEncoder().encodeToString(c.doFinal(zlibStored(w.buf)))
    }

    /** 不压缩的 zlib 流（RFC 1950 + deflate 存储块）：三个平台同一份实现，任何 inflate 都能解 */
    fun zlibStored(data: ByteArray): ByteArray {
        val blocks = max(1, (data.size + 65534) / 65535)
        val out = ByteArray(2 + blocks * 5 + data.size + 4)
        out[0] = 0x78; out[1] = 0x01
        var o = 2
        for (i in 0 until blocks) {
            val from = i * 65535; val len = min(65535, data.size - from)
            out[o++] = if (i == blocks - 1) 1 else 0
            out[o++] = len.toByte(); out[o++] = (len shr 8).toByte()
            out[o++] = len.inv().toByte(); out[o++] = (len.inv() shr 8).toByte()
            data.copyInto(out, o, from, from + len); o += len
        }
        var a = 1L; var b = 0L
        for (x in data) { a = (a + (x.toInt() and 0xff)) % 65521; b = (b + a) % 65521 }
        val adler = (b shl 16) or a
        for (k in 3 downTo 0) out[o++] = (adler shr (8 * k)).toByte()
        return out
    }

    private class LeWriter(size: Int) {
        val buf = ByteArray(size); private var o = 0
        fun int(v: Int) { for (k in 0 until 4) buf[o++] = (v shr (8 * k)).toByte() }
        fun float(v: Float) = int(v.toRawBits())
        fun bytes(b: ByteArray) { b.copyInto(buf, o); o += b.size }
    }
}
