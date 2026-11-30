package cc.catsuki.nekoplay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.Volatile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * 实时音频仪表（MiniMeters 式仪表条）。
 *
 * 分工：插件（@type meter）只声明「有哪些仪表、参数、颜色、怎么排」；本体负责采样、分析和绘制。
 * 插件跑在 QuickJS 里，做不了每秒 60 次的 FFT 和逐帧绘制，所以分析和绘制都在原生这一侧。
 */

/** 插件声明的一个仪表：type 是本体提供的仪表积木（spectrum / spectrogram / waveform / oscilloscope / stereometer / loudness） */
class MeterSpec(val id: String, val type: String, val title: String, val options: JSONObject, val colors: JSONObject)

/** 仪表条上的一格：一个仪表，或者竖着叠起来的几个 */
sealed class BarItem(val weight: Float) {
    class One(val meter: String, weight: Float) : BarItem(weight)
    class Stack(val meters: List<String>, weight: Float) : BarItem(weight)
}
/** strip：手机播放页仪表带里能左右滑的那几个仪表（插件可以在 mobile.strip 里指定，不写就自动挑） */
class MeterPreset(val pid: String, val id: String, val title: String, val items: List<BarItem>, val strip: List<String> = emptyList()) {
    val key get() = "$pid/$id"
    val allMeters get() = items.flatMap { if (it is BarItem.One) listOf(it.meter) else (it as BarItem.Stack).meters }
}

object Meters {
    val TYPES = listOf("spectrum", "spectrogram", "waveform", "oscilloscope", "stereometer", "loudness")

    private fun JSONArray?.objs() = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** 已启用的仪表插件声明的仪表（同 id 时后面的插件覆盖前面的） */
    fun specs(): Map<String, MeterSpec> = Plugins.enabledMeters.flatMap { s ->
        s.contrib.optJSONArray("meters").objs().mapNotNull { o ->
            val id = o.optString("id").ifEmpty { return@mapNotNull null }
            val type = o.optString("type").takeIf { it in TYPES } ?: return@mapNotNull null
            MeterSpec(id, type, o.optString("title").ifEmpty { type }.take(24), o.optJSONObject("options") ?: JSONObject(), o.optJSONObject("colors") ?: JSONObject())
        }
    }.associateBy { it.id }

    fun presets(): List<MeterPreset> = Plugins.enabledMeters.flatMap { s ->
        s.contrib.optJSONArray("presets").objs().mapNotNull { o ->
            val id = o.optString("id").ifEmpty { return@mapNotNull null }
            val items = o.optJSONArray("bar").objs().mapNotNull { b ->
                val w = b.optDouble("w", 1.0).toFloat().coerceIn(0.1f, 20f)
                b.optJSONArray("stack")?.let { a -> BarItem.Stack((0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("meter")?.ifEmpty { null } }, w) }
                    ?: b.optString("meter").ifEmpty { null }?.let { BarItem.One(it, w) }
            }
            val strip = o.optJSONObject("mobile")?.optJSONArray("strip")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() } }.orEmpty()
            if (items.isEmpty()) null else MeterPreset(s.id, id, o.optString("title").ifEmpty { id }.take(24), items, strip)
        }
    }
}

/** 仪表条的界面状态（桌面：吸附在屏幕上 / 下边缘的置顶窗口） */
object MeterBar {
    private val prefs by lazy { Plat.prefs("meters") }
    var visible by mutableStateOf(false); private set
    var bottom by mutableStateOf(false); private set
    var height by mutableStateOf(132); private set
    var preset by mutableStateOf(""); private set
    /** 手机：播放页仪表带、迷你播放条波形 */
    var strip by mutableStateOf(true); private set
    var miniWave by mutableStateOf(false); private set
    private var loaded = false
    fun load() {
        if (loaded) return; loaded = true
        visible = prefs.getBoolean("visible", false); bottom = prefs.getBoolean("bottom", false)
        height = prefs.getInt("height", 132); preset = prefs.getString("preset", "") ?: ""
        strip = prefs.getBoolean("strip", true); miniWave = prefs.getBoolean("miniWave", false)
    }
    fun showStrip(on: Boolean) { strip = on; prefs.edit().putBoolean("strip", on).apply() }
    fun showMiniWave(on: Boolean) { miniWave = on; prefs.edit().putBoolean("miniWave", on).apply() }
    /** 能用：平台有采样、装了并启用了仪表插件 */
    val available: Boolean get() = Plat.impl.tap != null && Plugins.enabledMeters.isNotEmpty()
    fun stripOn(): Boolean { load(); return strip && available }
    fun miniWaveOn(): Boolean { load(); return miniWave && available }
    /** 当前布局：用户选的，没选或已失效就用第一个 */
    fun current(presets: List<MeterPreset> = Meters.presets()) = presets.firstOrNull { it.key == preset } ?: presets.firstOrNull()
    fun show(on: Boolean) { visible = on; prefs.edit().putBoolean("visible", on).apply() }
    fun dock(atBottom: Boolean) { bottom = atBottom; prefs.edit().putBoolean("bottom", atBottom).apply() }
    fun resize(h: Int) { height = h.coerceIn(56, 360); prefs.edit().putInt("height", height).apply() }
    fun choose(key: String) { preset = key; prefs.edit().putString("preset", key).apply() }
    /** 用户拖过的宽度（按预设 + 格子序号存），插件更新不会覆盖 */
    fun weight(p: MeterPreset, i: Int, def: Float) = prefs.getFloat("w_${p.key}_$i", def)
    fun setWeight(p: MeterPreset, i: Int, w: Float) = prefs.edit().putFloat("w_${p.key}_$i", w).apply()
    fun resetWeights(p: MeterPreset) = p.items.indices.forEach { prefs.edit().remove("w_${p.key}_$it").apply() }
}

/** 每帧发布给界面的一份快照（数组发布后不再改；波形 / 频谱图历史是环形缓冲，界面按 head 读） */
class MeterFrame(
    val sampleRate: Int,
    /** FFT 幅度（dB），长度 FFT_N / 2 */
    val spectrum: FloatArray,
    /** 最近 SCOPE_N 帧原始交错立体声 */
    val recent: FloatArray,
    val peakL: Float, val peakR: Float,
    val momentary: Float, val shortTerm: Float, val integrated: Float,
    val correlation: Float,
)

object MeterEngine {
    const val FFT_N = 4096
    const val SCOPE_N = 2048
    /** 波形：每列 5ms */
    const val WAVE_COLS = 4096
    /** 频谱图：每帧一列，对数频率 SG_BINS 格 */
    const val SG_COLS = 1024
    const val SG_BINS = 160

    /** 界面读这个来重画（只在 draw 阶段读，不触发重组） */
    var tick by mutableLongStateOf(0L); private set
    var error by mutableStateOf<String?>(null); private set
    @Volatile var frame: MeterFrame? = null; private set

    // 波形历史：min / max / 低中高三段能量
    val waveMin = FloatArray(WAVE_COLS); val waveMax = FloatArray(WAVE_COLS)
    val waveLow = FloatArray(WAVE_COLS); val waveMid = FloatArray(WAVE_COLS); val waveHigh = FloatArray(WAVE_COLS)
    @Volatile var waveHead = 0L; private set
    // 频谱图历史（dB）
    val sgram = Array(SG_COLS) { FloatArray(SG_BINS) { -120f } }
    @Volatile var sgHead = 0L; private set

    /** 分析间隔：桌面 ~60fps，手机 ~30fps（省电） */
    val intervalMs: Long get() = if (Plat.isDesktop) 16L else 33L
    /** 点响度表时清零积分响度（分析线程下一轮处理） */
    @Volatile private var resetAsked = false
    fun resetLoudness() { resetAsked = true }

    /** 测试 / 截图用：不接真实 tap，直接喂这个函数生成的声音（参数：输出交错立体声、帧数、采样率） */
    var testSource: ((FloatArray, Int, Int) -> Unit)? = null

    private var users = 0
    private var job: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 有仪表显示时调用（引用计数），没有仪表时采样和分析都停掉 */
    fun acquire() {
        users++
        if (users > 1) return
        val src = testSource
        val tap = Plat.impl.tap
        if (src == null) {
            if (tap == null) { error = "这个平台还不支持音频仪表"; return }
            tap.acquire()?.let { error = it; return }
        }
        error = null
        job = scope.launch { loop(tap, src) }
    }
    fun release() {
        if (users == 0) return
        users--
        if (users > 0) return
        job?.cancel(); job = null
        if (testSource == null) Plat.impl.tap?.release()
    }

    // ---------- 分析状态（只在分析线程里碰） ----------
    private val hist = FloatArray(16384 * 2)       // 原始历史（环形，交错立体声）
    private var histPos = 0
    private val buf = FloatArray(16384 * 2)
    private val re = FloatArray(FFT_N); private val im = FloatArray(FFT_N)
    private val window = FloatArray(FFT_N) { (0.5 - 0.5 * cos(2 * PI * it / (FFT_N - 1))).toFloat() }
    private var lufs = Loudness(48000)
    private var bands = Bands(48000)
    private var colN = 240; private var colPos = 0
    private var cMin = 1f; private var cMax = -1f; private var cLo = 0f; private var cMid = 0f; private var cHi = 0f
    private var lastTrack: String? = null

    private suspend fun loop(tap: AudioTap?, src: ((FloatArray, Int, Int) -> Unit)?) {
        var sr = 0
        val cursor = longArrayOf(Long.MAX_VALUE) // 第一次读：从「现在」开始
        var t = 0L
        var idle = 0
        while (kotlin.coroutines.coroutineContext.isActive) {
            val rate = if (src != null) 48000 else tap!!.sampleRate
            if (rate != sr) { sr = rate; lufs = Loudness(sr); bands = Bands(sr); colN = sr / 200 }
            val step = (sr * intervalMs / 1000).toInt()
            var n = if (src != null) { src(buf, step, sr); step } else tap!!.read(buf, buf.size / 2, cursor)
            // 暂停时有的平台不再送数据：超过 150ms 没数据就当静音，仪表自然回落而不是冻住
            if (n == 0) { if (++idle * intervalMs > 150) { buf.fill(0f, 0, step * 2); n = step } } else idle = 0
            // 换歌或用户点了响度表：重新开始积分响度
            val cur = Engine.state.value.current?.id
            if (cur != lastTrack || resetAsked) { lastTrack = cur; resetAsked = false; lufs.reset() }
            var pl = 0f; var pr = 0f
            for (i in 0 until n) {
                val l = buf[i * 2]; val r = buf[i * 2 + 1]
                hist[histPos] = l; hist[histPos + 1] = r; histPos = (histPos + 2) % hist.size
                pl = max(pl, abs(l)); pr = max(pr, abs(r))
                lufs.push(l, r)
                // 波形：每 colN 帧收一列
                val m = (l + r) * 0.5f
                cMin = min(cMin, m); cMax = max(cMax, m)
                bands.push(m); cLo += bands.lo * bands.lo; cMid += bands.mid * bands.mid; cHi += bands.hi * bands.hi
                if (++colPos >= colN) {
                    val h = (waveHead % WAVE_COLS).toInt()
                    waveMin[h] = cMin; waveMax[h] = cMax
                    waveLow[h] = sqrt(cLo / colN); waveMid[h] = sqrt(cMid / colN); waveHigh[h] = sqrt(cHi / colN)
                    waveHead++
                    colPos = 0; cMin = 1f; cMax = -1f; cLo = 0f; cMid = 0f; cHi = 0f
                }
            }
            if (n > 0 || t % 30 == 0L) publish(sr, pl, pr)
            t++
            delay(intervalMs)
        }
    }

    private fun publish(sr: Int, pl: Float, pr: Float) {
        // 最近 FFT_N 帧做 FFT（L+R 的均值）
        val frames = hist.size / 2
        for (i in 0 until FFT_N) {
            val k = ((histPos / 2 - FFT_N + i + frames) % frames) * 2
            re[i] = (hist[k] + hist[k + 1]) * 0.5f * window[i]; im[i] = 0f
        }
        fft(re, im)
        val half = FFT_N / 2
        val spec = FloatArray(half)
        val norm = 2f / (FFT_N * 0.5f) // 汉宁窗相干增益 0.5
        for (i in 0 until half) { val mag = sqrt(re[i] * re[i] + im[i] * im[i]) * norm; spec[i] = (20 * log10(max(mag, 1e-9f))) }
        // 频谱图：对数频率 20Hz–20kHz
        val col = sgram[(sgHead % SG_COLS).toInt()]
        for (b in 0 until SG_BINS) {
            val f0 = 20.0 * 1000.0.pow(b.toDouble() / SG_BINS); val f1 = 20.0 * 1000.0.pow((b + 1).toDouble() / SG_BINS)
            val i0 = (f0 * FFT_N / sr).toInt().coerceIn(1, half - 1); val i1 = (f1 * FFT_N / sr).toInt().coerceIn(i0, half - 1)
            var v = -120f; for (i in i0..i1) v = max(v, spec[i]); col[b] = v
        }
        sgHead++
        // 示波器 / 相位图用的最近一段
        val recent = FloatArray(SCOPE_N * 2)
        for (i in 0 until SCOPE_N) { val k = ((histPos / 2 - SCOPE_N + i + frames) % frames) * 2; recent[i * 2] = hist[k]; recent[i * 2 + 1] = hist[k + 1] }
        var sLR = 0.0; var sLL = 0.0; var sRR = 0.0
        for (i in 0 until SCOPE_N) { val l = recent[i * 2]; val r = recent[i * 2 + 1]; sLR += l * r; sLL += l * l; sRR += r * r }
        val corr = if (sLL * sRR > 1e-12) (sLR / sqrt(sLL * sRR)).toFloat() else 0f
        frame = MeterFrame(sr, spec, recent, db(pl), db(pr), lufs.momentary(), lufs.shortTerm(), lufs.integrated(), corr)
        tick++
    }

    fun db(x: Float) = if (x <= 1e-9f) -120f else 20 * log10(x)

    /** 原地基 2 FFT */
    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val xr = re[b] * cr - im[b] * ci; val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}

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
private class Bands(sr: Int) {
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
