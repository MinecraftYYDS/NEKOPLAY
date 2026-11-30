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

    /** 分析间隔：~60fps（手机上 30fps 看起来一卡一卡的） */
    val intervalMs: Long get() = 16L
    /** 点响度表时清零积分响度（分析线程下一轮处理） */
    @Volatile private var resetAsked = false
    fun resetLoudness() { resetAsked = true }

    /** 测试 / 截图用：不接真实 tap，直接喂这个函数生成的声音（参数：输出交错立体声、帧数、采样率） */
    var testSource: ((FloatArray, Int, Int) -> Unit)? = null

    private var users = 0
    private var job: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // 开 / 关采样（桌面上是启动原生音频引擎、让 mpv 切到 PCM 管道）会阻塞几百毫秒，不能在界面线程做；
    // 单线程排队，保证开关按顺序执行
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val tapCtx = Dispatchers.IO.limitedParallelism(1)
    private var tapHeld = false // 只在 tapCtx 里读写
    private var releaseJob: Job? = null

    /** 有仪表显示时调用（引用计数），没有仪表时采样和分析都停掉 */
    fun acquire() {
        users++
        if (users > 1) return
        releaseJob?.cancel(); releaseJob = null
        val src = testSource
        val tap = Plat.impl.tap
        if (src == null && tap == null) { error = "这个平台还不支持音频仪表"; return }
        error = null
        job?.cancel()
        job = scope.launch {
            if (src == null) {
                val err = kotlinx.coroutines.withContext(tapCtx) { if (tapHeld) null else tap!!.acquire().also { if (it == null) tapHeld = true } }
                if (err != null) { error = err; return@launch }
            }
            loop(tap, src)
        }
    }
    fun release() {
        if (users == 0) return
        users--
        if (users > 0) return
        job?.cancel(); job = null
        if (testSource != null) return
        // 切页面、换布局时仪表会先卸载再装上：晚 3 秒再真正关采样，免得来回重启音频引擎（每次都会让 mpv 重开音频输出）
        releaseJob = scope.launch {
            delay(3000)
            kotlinx.coroutines.withContext(tapCtx) { if (tapHeld) { tapHeld = false; Plat.impl.tap?.release() } }
        }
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

    // 播放缓冲：tap 的数据是一块一块来的（安卓一次几十到几百毫秒），直接用会一跳一跳的。
    // 先存进这里，每帧按真实流逝的时间匀速取出，并且比 tap 晚 leadMs，和耳朵听到的对齐
    private val fifo = FloatArray(131072 * 2)
    private var fifoR = 0L; private var fifoW = 0L
    private fun fifoSize() = (fifoW - fifoR).toInt()
    private fun fifoPush(src: FloatArray, n: Int) {
        val cap = fifo.size / 2
        for (i in 0 until n) { val k = ((fifoW + i) % cap).toInt() * 2; fifo[k] = src[i * 2]; fifo[k + 1] = src[i * 2 + 1] }
        fifoW += n
        if (fifoSize() > cap) fifoR = fifoW - cap
    }
    private fun fifoPop(dst: FloatArray, n: Int) {
        val cap = fifo.size / 2
        for (i in 0 until n) { val k = ((fifoR + i) % cap).toInt() * 2; dst[i * 2] = fifo[k]; dst[i * 2 + 1] = fifo[k + 1] }
        fifoR += n
    }

    private suspend fun loop(tap: AudioTap?, src: ((FloatArray, Int, Int) -> Unit)?) {
        var sr = 0
        val cursor = longArrayOf(Long.MAX_VALUE) // 第一次读：从「现在」开始
        var t = 0L
        var lastData = kotlin.time.TimeSource.Monotonic.markNow()
        var last = kotlin.time.TimeSource.Monotonic.markNow()
        fifoR = 0L; fifoW = 0L
        while (kotlin.coroutines.coroutineContext.isActive) {
            val rate = if (src != null) 48000 else tap!!.sampleRate
            if (rate != sr) { sr = rate; lufs = Loudness(sr); bands = Bands(sr); colN = sr / 200; fifoR = fifoW }
            // 1. 新数据先进缓冲
            val got = if (src != null) { val k = (sr * intervalMs / 1000).toInt(); src(buf, k, sr); k } else tap!!.read(buf, buf.size / 2, cursor)
            if (got > 0) { fifoPush(buf, got); lastData = kotlin.time.TimeSource.Monotonic.markNow() }
            // 2. 按真实流逝的时间匀速取；缓冲水位往「领先量 + 30ms 余量」慢慢靠，落后太多直接跳过去
            val dt = last.elapsedNow().inWholeMicroseconds.coerceIn(0, 200_000); last = kotlin.time.TimeSource.Monotonic.markNow()
            val want = (sr * dt / 1_000_000).toInt()
            val target = ((if (src != null) 0 else tap!!.leadMs) + 30) * sr / 1000
            val level = fifoSize()
            if (level > target + sr / 2) fifoR = fifoW - target
            val take = (want + (fifoSize() - target) * 0.08f).toInt().coerceIn(0, min(fifoSize(), buf.size / 2))
            fifoPop(buf, take)
            var n = take
            // 暂停时有的平台不再送数据：超过 150ms 没新数据、缓冲也空了，就当静音，仪表自然回落而不是冻住
            if (n == 0 && fifoSize() == 0 && lastData.elapsedNow().inWholeMilliseconds > 150) { n = want.coerceAtMost(buf.size / 2); buf.fill(0f, 0, n * 2) }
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
