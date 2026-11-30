package cc.catsuki.nekoplay

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/* 仪表用的信号处理小件：BS.1770 响度、二阶滤波、波形上色的三段分频、测试信号 */

/** 二阶 IIR（直接 II 型转置） */
internal class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
    private var z1 = 0.0; private var z2 = 0.0
    fun run(x: Double): Double { val y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y; return y }
    fun reset() { z1 = 0.0; z2 = 0.0 }
}

/** ITU-R BS.1770 响度：K 计权 → 100ms 小块 → M（400ms）/ S（3s）/ I（-70 LUFS 绝对门限 + -10 LU 相对门限） */
internal class Loudness(val sr: Int) {
    private fun kw(): Pair<Biquad, Biquad> {
        // 任意采样率下的 K 计权系数（高频搁架 + 高通），公式同 libebur128
        var f0 = 1681.974450955533; val g = 3.999843853973347; var q = 0.7071752369554196
        var k = tan(PI * f0 / sr); val vh = 10.0.pow(g / 20); val vb = vh.pow(0.4996667741545416)
        var a0 = 1 + k / q + k * k
        val shelf = Biquad((vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        f0 = 38.13547087602444; q = 0.5003270373238773; k = tan(PI * f0 / sr); a0 = 1 + k / q + k * k
        val hp = Biquad(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        return shelf to hp
    }
    private val l = kw(); private val r = kw()
    private val blockN = sr / 10
    private var acc = 0.0; private var cnt = 0
    private val blocks = DoubleArray(30); private var bPos = 0; private var bCount = 0
    /** 每 100ms 一个 400ms 块的均方（给积分响度用） */
    private val gated = ArrayList<Double>()

    fun reset() { acc = 0.0; cnt = 0; bPos = 0; bCount = 0; synchronized(gated) { gated.clear(); iAt = -1; iCache = -120f }; l.first.reset(); l.second.reset(); r.first.reset(); r.second.reset() }
    fun push(xl: Float, xr: Float) {
        val yl = l.second.run(l.first.run(xl.toDouble())); val yr = r.second.run(r.first.run(xr.toDouble()))
        acc += yl * yl + yr * yr
        if (++cnt >= blockN) {
            blocks[bPos] = acc / cnt; bPos = (bPos + 1) % blocks.size; bCount = min(bCount + 1, blocks.size)
            acc = 0.0; cnt = 0
            if (bCount >= 4) synchronized(gated) { gated += mean(4); if (gated.size > 36000) gated.removeAt(0) }
        }
    }
    private fun mean(n: Int): Double { var s = 0.0; for (i in 1..n) s += blocks[(bPos - i + blocks.size) % blocks.size]; return s / n }
    private fun lu(ms: Double) = if (ms <= 1e-12) -120f else (-0.691 + 10 * log10(ms)).toFloat()
    fun momentary() = if (bCount < 4) -120f else lu(mean(4))
    fun shortTerm() = if (bCount < 30) (if (bCount < 4) -120f else lu(mean(bCount))) else lu(mean(30))
    /** 积分响度：要把全部历史块过两遍（听一小时就是 3.6 万块），每 10 个新块（约 1 秒）才重算一次，其余时候用缓存 */
    private var iCache = -120f; private var iAt = -1
    fun integrated(): Float = synchronized(gated) {
        if (iAt >= 0 && gated.size >= iAt && gated.size - iAt < 10) return iCache
        iAt = gated.size
        val abs = gated.filter { lu(it) > -70f }
        iCache = if (abs.isEmpty()) -120f else {
            val rel = lu(abs.average()) - 10f
            val g = abs.filter { lu(it) > rel }
            if (g.isEmpty()) -120f else lu(g.average())
        }
        iCache
    }
}

/** 波形上色用的三段分频（一阶低通，便宜够用） */
internal class Bands(sr: Int) {
    private val aLo = exp(-2 * PI * 250 / sr).toFloat()
    private val aHi = exp(-2 * PI * 3500 / sr).toFloat()
    private var lp1 = 0f; private var lp2 = 0f
    var lo = 0f; var mid = 0f; var hi = 0f
    fun push(x: Float) {
        lp1 = (1 - aLo) * x + aLo * lp1
        lp2 = (1 - aHi) * x + aHi * lp2
        lo = lp1; mid = lp2 - lp1; hi = x - lp2
    }
}

/** 截图 / 测试用的合成信号：底鼓 + 和弦 + 镲片噪声，左右声道略有差别 */
class DemoSignal {
    private var n = 0L
    private var seed = 1234567
    private fun noise(): Float { seed = seed * 1103515245 + 12345; return ((seed ushr 9) and 0xFFFF) / 32768f - 1f }
    fun fill(out: FloatArray, frames: Int, sr: Int) {
        for (i in 0 until frames) {
            val t = (n + i).toDouble() / sr
            val beat = t % 0.5
            val kick = (sin(2 * PI * (50 + 90 * exp(-beat * 30)) * beat) * exp(-beat * 9)).toFloat() * 0.8f
            val chord = listOf(220.0, 277.18, 329.63, 440.0, 659.25).sumOf { sin(2 * PI * it * t) }.toFloat() * 0.07f * (0.6f + 0.4f * sin(2 * PI * 0.25 * t).toFloat())
            val hat = noise() * (exp(-((t + 0.25) % 0.25) * 40)).toFloat() * 0.18f
            out[i * 2] = kick + chord * 1.1f + hat * 0.6f
            out[i * 2 + 1] = kick + chord * 0.8f + hat
        }
        n += frames
    }
}
