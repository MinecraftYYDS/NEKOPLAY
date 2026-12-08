package cc.catsuki.nekoplay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

// ---------- 颜色：十六进制，或者主题变量（跟随皮肤和深浅色） ----------
@Composable private fun themeColor(token: String): Color? {
    val p = c
    return when (token) {
        "\$accent" -> p.p; "\$k" -> p.k; "\$s" -> p.s; "\$l1" -> p.l1; "\$l2" -> p.l2; "\$l3" -> p.l3
        "\$bg" -> p.page; "\$sheet" -> p.sheet; "\$bad" -> p.bad
        else -> parseHex(token)
    }
}
private fun parseHex(s: String): Color? {
    val h = s.trim().removePrefix("#")
    val v = h.toLongOrNull(16) ?: return null
    return when (h.length) {
        6 -> Color(0xFF000000 or v)
        8 -> Color(((v and 0xFF) shl 24) or (v shr 8)) // #RRGGBBAA
        else -> null
    }
}
@Composable private fun JSONObject.color(key: String, def: Color): Color = optString(key).takeIf { it.isNotEmpty() }?.let { themeColor(it) } ?: def
@Composable private fun JSONObject.colors(key: String, def: List<Color>): List<Color> =
    optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { themeColor(a.optString(it)) } }?.takeIf { it.size >= 2 } ?: def

private fun gradient(stops: List<Color>, t: Float): Color {
    val x = t.coerceIn(0f, 1f) * (stops.size - 1)
    val i = x.toInt().coerceAtMost(stops.size - 2)
    return lerp(stops[i], stops[i + 1], x - i)
}

private val NOTES = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
/** 频率 → 「A4 +3¢」 */
fun noteOf(f: Float): String {
    if (f <= 0f) return ""
    val midi = 69 + 12 * log2(f / 440f)
    val n = midi.roundToInt(); val cents = ((midi - n) * 100).roundToInt()
    return "${NOTES[((n % 12) + 12) % 12]}${n / 12 - 1} ${if (cents >= 0) "+" else ""}$cents¢"
}
private fun fmtHz(f: Float) = if (f >= 1000) "${(f / 100).roundToInt() / 10f} kHz" else "${f.roundToInt()} Hz"

/** 仪表条：一排仪表，拖动分隔线调宽度（宽度按预设存，插件更新不会覆盖） */
@Composable fun MeterBarView(preset: MeterPreset, specs: Map<String, MeterSpec>, modifier: Modifier = Modifier) {
    DisposableEffect(Unit) { MeterEngine.acquire(); onDispose { MeterEngine.release() } }
    val p = c
    val weights = remember(preset.key) { mutableStateListOf<Float>().apply { preset.items.forEachIndexed { i, it -> add(MeterBar.weight(preset, i, it.weight)) } } }
    var totalW by remember { mutableFloatStateOf(1f) }
    Box(modifier.background(p.page)) {
        Row(Modifier.fillMaxSize().onWidth { totalW = it }) {
            preset.items.forEachIndexed { i, item ->
                Box(Modifier.weight(weights[i]).fillMaxHeight()) {
                    when (item) {
                        is BarItem.One -> MeterCell(specs[item.meter], Modifier.fillMaxSize())
                        is BarItem.Stack -> Column(Modifier.fillMaxSize()) {
                            item.meters.forEachIndexed { j, m ->
                                if (j > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(p.l2))
                                MeterCell(specs[m], Modifier.fillMaxWidth().weight(1f))
                            }
                        }
                    }
                }
                if (i < preset.items.lastIndex) {
                    // 分隔线：左右拖动在相邻两格之间挪宽度
                    Box(Modifier.width(5.dp).fillMaxHeight().pointerInput(i) {
                        detectHorizontalDragGestures(onDragEnd = { MeterBar.setWeight(preset, i, weights[i]); MeterBar.setWeight(preset, i + 1, weights[i + 1]) }) { _, dx ->
                            val sum = weights.sum()
                            val dw = dx / totalW * sum
                            val a = weights[i] + dw; val b = weights[i + 1] - dw
                            if (a > sum * 0.04f && b > sum * 0.04f) { weights[i] = a; weights[i + 1] = b }
                        }
                    }, contentAlignment = Alignment.Center) { Box(Modifier.width(1.dp).fillMaxHeight().background(p.l2)) }
                }
            }
        }
        MeterEngine.error?.let { T(it, 12, p.bad, modifier = Modifier.align(Alignment.Center)) }
    }
}

private fun Modifier.onWidth(f: (Float) -> Unit) = this.onSizeChanged { f(it.width.toFloat()) }

/** 一格仪表：左上角小标题 + 本体积木 */
@Composable fun MeterCell(spec: MeterSpec?, modifier: Modifier, label: Boolean = true) {
    val p = c
    Box(modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
        if (spec == null) { T("?", 11, p.s, mono = true, modifier = Modifier.align(Alignment.Center)); return@Box }
        when (spec.type) {
            "spectrum" -> SpectrumMeter(spec, Modifier.fillMaxSize())
            "spectrogram" -> SpectrogramMeter(spec, Modifier.fillMaxSize())
            "waveform" -> WaveformMeter(spec, Modifier.fillMaxSize())
            "oscilloscope" -> ScopeMeter(spec, Modifier.fillMaxSize())
            "stereometer" -> StereoMeter(spec, Modifier.fillMaxSize())
            "loudness" -> LoudnessMeter(spec, Modifier.fillMaxSize())
        }
        if (label && spec.options.optBoolean("label", true)) T(spec.title.uppercase(), 9, p.s, 700, mono = true, ls = .08f, modifier = Modifier.align(Alignment.TopStart))
    }
}

/** 每帧重画：只在 draw 阶段读 tick，不触发重组 */
@Composable private fun MeterCanvas(modifier: Modifier, draw: DrawScope.(MeterFrame) -> Unit) =
    // 每个仪表一个独立图层：每帧重画只重录自己，不连带父布局（播放页有模糊背景，连带重录很贵）
    Canvas(modifier.graphicsLayer {}) { MeterEngine.tick; MeterEngine.frame?.let { draw(it) } }

// ---------- Spectrum：对数频率、倾斜、平滑、峰值保持、悬停读数 ----------
@Composable fun SpectrumMeter(spec: MeterSpec, modifier: Modifier) {
    val o = spec.options; val cs = spec.colors
    val line = cs.color("line", c.p); val fillTop = cs.color("fill", line.copy(alpha = .35f)); val grid = cs.color("grid", c.l1)
    val holdC = cs.color("hold", c.s.copy(alpha = .7f))
    val lo = o.optJSONArray("range")?.optDouble(0, -90.0)?.toFloat() ?: -90f
    val hi = o.optJSONArray("range")?.optDouble(1, 0.0)?.toFloat() ?: 0f
    val slope = o.optDouble("slope", 4.5).toFloat()
    val release = o.optDouble("release", 40.0).toFloat() // dB / 秒
    val hold = o.optBoolean("hold", true)
    val style = o.optString("style", "fill")
    val smooth = remember { FloatArray(MeterEngine.FFT_N / 2) { -120f } }
    val peak = remember { FloatArray(MeterEngine.FFT_N / 2) { -120f } }
    var hover by remember { mutableStateOf<Float?>(null) }
    var wPx by remember { mutableFloatStateOf(1f) }
    val p = c
    Box(modifier.onWidth { wPx = it }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent()
                // 鼠标移出 / 手指抬起时收起读数（手机上按住拖动看读数）
                hover = if (e.type == PointerEventType.Exit || e.type == PointerEventType.Release) null else e.changes.firstOrNull()?.position?.x
            }
        }
    }) {
        MeterCanvas(Modifier.fillMaxSize()) { f ->
            val w = size.width; val h = size.height
            val sr = f.sampleRate
            fun xOf(hz: Float) = (ln(hz / 20f) / ln(1000f)) * w
            fun yOf(db: Float) = h * (1 - ((db - lo) / (hi - lo)).coerceIn(0f, 1f))
            for (g in listOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)) drawLine(grid, Offset(xOf(g), 0f), Offset(xOf(g), h))
            val dec = release * MeterEngine.intervalMs / 1000f
            val n = f.spectrum.size
            for (i in 1 until n) {
                val hz = i.toFloat() * sr / (n * 2)
                val v = f.spectrum[i] + slope * log2(max(hz, 1f) / 1000f)
                smooth[i] = if (v > smooth[i]) v else smooth[i] - dec
                peak[i] = if (smooth[i] > peak[i]) smooth[i] else peak[i] - dec * 0.15f
            }
            // 每个像素列取该列覆盖频段的最大值（低频不足一个 bin 时线性插值）
            val cols = w.toInt().coerceAtLeast(2)
            val path = Path(); val holdPath = Path()
            for (x in 0..cols) {
                val f0 = 20f * 1000f.pow(x.toFloat() / cols); val f1 = 20f * 1000f.pow((x + 1).toFloat() / cols)
                val b0 = f0 * n * 2 / sr; val b1 = f1 * n * 2 / sr
                var v: Float; var pv: Float
                if (b1 - b0 < 1f) {
                    val i = b0.toInt().coerceIn(1, n - 2); val t = b0 - i
                    v = smooth[i] + (smooth[i + 1] - smooth[i]) * t; pv = peak[i] + (peak[i + 1] - peak[i]) * t
                } else {
                    v = -200f; pv = -200f
                    for (i in b0.toInt().coerceIn(1, n - 1)..b1.toInt().coerceIn(1, n - 1)) { v = max(v, smooth[i]); pv = max(pv, peak[i]) }
                }
                val y = yOf(v); val yp = yOf(pv)
                if (x == 0) { path.moveTo(0f, y); holdPath.moveTo(0f, yp) } else { path.lineTo(x.toFloat(), y); holdPath.lineTo(x.toFloat(), yp) }
            }
            if (style == "fill") {
                val fp = Path().apply { addPath(path); lineTo(w, h); lineTo(0f, h); close() }
                drawPath(fp, androidx.compose.ui.graphics.Brush.verticalGradient(listOf(fillTop, fillTop.copy(alpha = 0f))))
            }
            drawPath(path, line, style = Stroke(1.4f))
            if (hold) drawPath(holdPath, holdC, style = Stroke(1f))
            hover?.let { hx -> drawLine(p.s.copy(alpha = .6f), Offset(hx, 0f), Offset(hx, h)) }
        }
        hover?.let { hx ->
            // 悬停读数：频率 · 音高 · 电平
            val hz = 20f * 1000f.pow((hx / wPx).coerceIn(0f, 1f))
            val fr = MeterEngine.frame
            val db = fr?.let { val i = (hz * it.spectrum.size * 2 / it.sampleRate).toInt().coerceIn(1, it.spectrum.size - 1); smooth[i] } ?: -120f
            val tagMod = Modifier.align(Alignment.TopEnd).background(p.page.copy(alpha = .8f)).padding(horizontal = 4.dp)
            T("${fmtHz(hz)} · ${noteOf(hz)} · ${db.roundToInt()} dB", 10, p.k, 600, mono = true, modifier = tagMod)
        }
    }
}

// ---------- Spectrogram：瀑布式频谱图（从右往左滚） ----------
@Composable fun SpectrogramMeter(spec: MeterSpec, modifier: Modifier) {
    val o = spec.options
    val stops = spec.colors.colors("map", listOf(Color(0xFF000004), Color(0xFF3B0F70), Color(0xFF8C2981), Color(0xFFDE4968), Color(0xFFFE9F6D), Color(0xFFFCFDBF)))
    val lo = o.optJSONArray("range")?.optDouble(0, -100.0)?.toFloat() ?: -100f
    val hi = o.optJSONArray("range")?.optDouble(1, -10.0)?.toFloat() ?: -10f
    val colPx = o.optDouble("colWidth", 2.0).toFloat().coerceIn(1f, 8f)
    val lut = remember(stops) { Array(64) { gradient(stops, it / 63f) } }
    // 环形位图：一列频谱 = 位图的一列像素，一个频段 = 一行；每帧只画新来的列，再整张贴上去（按 colWidth 放大）
    val ring = remember { arrayOfNulls<androidx.compose.ui.graphics.ImageBitmap>(1) }
    val ringCv = remember { arrayOfNulls<androidx.compose.ui.graphics.Canvas>(1) } // 每帧新建 Canvas 会堆原生对象，跟位图一起缓存
    val drawn = remember { longArrayOf(0L) }
    val paint = remember { androidx.compose.ui.graphics.Paint() }
    MeterCanvas(modifier) { _ ->
        val w = size.width; val h = size.height
        val cols = (w / colPx).toInt().coerceAtLeast(1)
        val rows = MeterEngine.SG_BINS
        var bmp = ring[0]
        val head = MeterEngine.sgHead
        if (bmp == null || bmp.width != cols) {
            bmp = androidx.compose.ui.graphics.ImageBitmap(cols, rows); ring[0] = bmp
            ringCv[0] = androidx.compose.ui.graphics.Canvas(bmp)
            ringCv[0]!!.drawRect(0f, 0f, cols.toFloat(), rows.toFloat(), paint.apply { color = lut[0] })
            drawn[0] = maxOf(0L, head - minOf(cols, MeterEngine.SG_COLS))
        }
        val cv = ringCv[0]!!
        // 落后太多（比如刚切回来）只补最近一屏
        var c0 = maxOf(drawn[0], head - minOf(cols, MeterEngine.SG_COLS))
        while (c0 < head) {
            val col = MeterEngine.sgram[(c0 % MeterEngine.SG_COLS).toInt()]
            val x = (c0 % cols).toFloat()
            for (r in 0 until rows) {
                val tt = ((col[r] - lo) / (hi - lo)).coerceIn(0f, 1f)
                paint.color = lut[(tt * 63).toInt()]
                cv.drawRect(x, (rows - 1 - r).toFloat(), x + 1f, (rows - r).toFloat(), paint)
            }
            c0++
        }
        drawn[0] = head
        // 环形缓冲分两段贴：最旧的在左边，最新的在右边
        val split = (head % cols).toInt()
        val (iw, leftW, rightW) = spectroSlices(w, cols, split, colPx)
        drawRect(lut[0])
        drawImage(bmp, androidx.compose.ui.unit.IntOffset(split, 0), androidx.compose.ui.unit.IntSize(cols - split, rows),
            androidx.compose.ui.unit.IntOffset(iw, 0), androidx.compose.ui.unit.IntSize(leftW, h.toInt()))
        if (split > 0) drawImage(bmp, androidx.compose.ui.unit.IntOffset(0, 0), androidx.compose.ui.unit.IntSize(split, rows),
            androidx.compose.ui.unit.IntOffset(iw + leftW, 0), androidx.compose.ui.unit.IntSize(rightW, h.toInt()))
    }
}

/**
 * 瀑布频谱图两段贴图的位置：返回（左边空出的零头, 旧的那段放大后的宽度, 新的那段放大后的宽度）。
 * 列宽可以是小数（如 1.5）：按四舍五入算放大后的宽度，最后一段补齐到仪表右边缘，不然右边留一条缝（0.7.1）
 */
internal fun spectroSlices(w: Float, cols: Int, split: Int, colPx: Float): Triple<Int, Int, Int> {
    var iw = (w - cols * colPx).toInt().coerceAtLeast(0) // 余下的零头放在左边；仪表比一列还窄时没有零头
    var left = ((cols - split) * colPx).roundToInt()
    // 旧段四舍五入进位后新段可能只剩 0 像素：先从左边零头借，不够再让旧段少 1 像素，不然新段会越过右边缘
    if (split > 0) {
        val over = iw + left + 1 - w.toInt()
        if (over > 0) { val take = minOf(over, iw); iw -= take; left = (left - (over - take)).coerceAtLeast(0) }
    }
    return Triple(iw, left, (w.toInt() - iw - left).coerceAtLeast(1))
}

// ---------- Waveform：彩色滚动波形（低 / 中 / 高三段能量混色） ----------
@Composable fun WaveformMeter(spec: MeterSpec, modifier: Modifier) {
    val cs = spec.colors
    val cLow = cs.color("low", Color(0xFFFF4D6D)); val cMid = cs.color("mid", Color(0xFF4DFFB0)); val cHigh = cs.color("high", Color(0xFF4DA6FF))
    val mono = spec.options.optString("color", "bands") == "mono"; val one = cs.color("line", c.p)
    val seconds = spec.options.optDouble("seconds", 4.0).toFloat().coerceIn(0.5f, 20f)
    MeterCanvas(modifier) { _ ->
        val w = size.width; val h = size.height; val mid = h / 2
        val total = min((seconds * 200).toInt(), MeterEngine.WAVE_COLS)
        // 一个像素最多画一列：源列比像素多时把几列合并（min / max 取极值、三段能量取平均），时间跨度不变、绘制量按宽度封顶
        val per = ((total + w.toInt() - 1) / w.toInt().coerceAtLeast(1)).coerceAtLeast(1)
        val cols = total / per
        val head = MeterEngine.waveHead
        val step = w / cols
        // 合并的分组按绝对列号对齐（不跟着最新一列走），否则每帧分组都变、整条波形会闪；不满一组的零头用小数位移补上，滚动是平滑的
        val done = head - head % per
        val frac = (head % per).toFloat() / per * step
        for (i in 0 until min(cols.toLong(), done / per).toInt()) {
            var lo = 1f; var hi = -1f; var l = 0f; var m = 0f; var hh = 0f
            for (j in 0 until per) {
                val k = ((done - 1 - i * per - j) % MeterEngine.WAVE_COLS).toInt()
                lo = min(lo, MeterEngine.waveMin[k]); hi = max(hi, MeterEngine.waveMax[k])
                l += MeterEngine.waveLow[k]; m += MeterEngine.waveMid[k]; hh += MeterEngine.waveHigh[k]
            }
            val x = w - (i + 1) * step - frac
            val color = if (mono) one else {
                m *= 1.6f; hh *= 2.6f
                val s = l + m + hh + 1e-6f
                Color((cLow.red * l + cMid.red * m + cHigh.red * hh) / s, (cLow.green * l + cMid.green * m + cHigh.green * hh) / s, (cLow.blue * l + cMid.blue * m + cHigh.blue * hh) / s)
            }
            drawRect(color, Offset(x, mid - hi.coerceIn(-1f, 1f) * mid), Size(step + 0.6f, max(1f, (hi - lo).coerceIn(0f, 2f) * mid)))
        }
    }
}

// ---------- Oscilloscope：过零点触发，波形稳住不乱跳 ----------
@Composable fun ScopeMeter(spec: MeterSpec, modifier: Modifier) {
    val line = spec.colors.color("line", c.p); val grid = spec.colors.color("grid", c.l1)
    val ms = spec.options.optDouble("window", 20.0).toFloat().coerceIn(2f, 40f)
    MeterCanvas(modifier) { f ->
        val w = size.width; val h = size.height; val mid = h / 2
        drawLine(grid, Offset(0f, mid), Offset(w, mid))
        val r = f.recent; val n = r.size / 2
        val span = (f.sampleRate * ms / 1000).toInt().coerceIn(32, n / 2)
        var start = n - span
        for (i in n - span - 1 downTo n / 4) { val a = (r[i * 2] + r[i * 2 + 1]); val b = (r[i * 2 + 2] + r[i * 2 + 3]); if (a < 0 && b >= 0) { start = i; break } }
        val path = Path()
        for (i in 0 until span) {
            val k = (start + i).coerceAtMost(n - 1)
            val y = mid - ((r[k * 2] + r[k * 2 + 1]) * 0.5f).coerceIn(-1f, 1f) * mid * 0.95f
            val x = i * w / (span - 1)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, line, style = Stroke(1.4f))
    }
}

// ---------- Stereometer：李萨如（M/S）点阵 + 相关性条 ----------
@Composable fun StereoMeter(spec: MeterSpec, modifier: Modifier) {
    val dot = spec.colors.color("dot", c.p); val grid = spec.colors.color("grid", c.l1)
    val good = spec.colors.color("good", Color(0xFF3FB950)); val bad = spec.colors.color("bad", c.bad)
    MeterCanvas(modifier) { f ->
        val w = size.width; val h = size.height - 10f
        val s = min(w, h) / 2 * 0.92f; val cx = w / 2; val cy = h / 2
        drawLine(grid, Offset(cx - s, cy - s), Offset(cx + s, cy + s)); drawLine(grid, Offset(cx + s, cy - s), Offset(cx - s, cy + s))
        drawLine(grid, Offset(cx, cy - s), Offset(cx, cy + s))
        val r = f.recent; val n = r.size / 2
        val pts = ArrayList<Offset>(n / 2)
        var i = 0
        while (i < n) {
            val l = r[i * 2]; val rr = r[i * 2 + 1]
            val side = (l - rr) * 0.7071f; val m = (l + rr) * 0.7071f
            pts += Offset(cx + side.coerceIn(-1f, 1f) * s, cy - m.coerceIn(-1f, 1f) * s)
            i += 2
        }
        drawPoints(pts, PointMode.Points, dot.copy(alpha = .55f), strokeWidth = 1.6f)
        // 相关性：-1（反相）… 0 … +1（单声道）
        val y = size.height - 4f
        drawLine(grid, Offset(0f, y), Offset(w, y), strokeWidth = 3f)
        val x = (f.correlation + 1) / 2 * w
        drawLine(if (f.correlation < 0) bad else good, Offset(w / 2, y), Offset(x, y), strokeWidth = 3f)
    }
}

// ---------- Peak / LUFS：大号短时响度 + 峰值、M / S / I 条 ----------
@Composable fun LoudnessMeter(spec: MeterSpec, modifier: Modifier) {
    val p = c
    val o = spec.options; val cs = spec.colors
    val bar = cs.color("bar", p.p); val over = cs.color("over", p.bad); val track = cs.color("track", p.l1)
    val target = o.optDouble("target", -14.0).toFloat()
    val big = o.optString("big", "S")
    // 数字 10 次 / 秒刷新就够了，免得 60Hz 重组
    var shown by remember { mutableStateOf<MeterFrame?>(null) }
    LaunchedEffect(Unit) { while (true) { shown = MeterEngine.frame; kotlinx.coroutines.delay(100) } }
    val peakHold = remember { floatArrayOf(-120f, -120f) }
    // 点一下清零积分响度（I）
    Row(modifier.padding(top = 12.dp).press { MeterEngine.resetLoudness() }) {
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
            val f = shown
            val v = when (big) { "M" -> f?.momentary; "I" -> f?.integrated; else -> f?.shortTerm } ?: -120f
            T(if (v <= -70f) "-∞" else ((v * 100).roundToInt() / 100f).toString(), 22, if (v > target + 1) over else p.k, 800, mono = true)
            T("LUFS $big", 9, p.s, 700, mono = true, ls = .08f)
            if (f != null) T("M ${fmt1(f.momentary)}  I ${fmt1(f.integrated)}", 9, p.s, mono = true)
        }
        MeterCanvas(Modifier.width(64.dp).fillMaxHeight()) { f ->
            val h = size.height
            fun y(db: Float, lo: Float) = h * (1 - ((db - lo) / -lo).coerceIn(0f, 1f))
            val bw = size.width / 5 - 3
            // L / R 峰值（-60…0 dBFS），带 1.5 秒峰值保持
            listOf(f.peakL, f.peakR).forEachIndexed { i, pk ->
                peakHold[i] = if (pk > peakHold[i]) pk else peakHold[i] - 15f * MeterEngine.intervalMs / 1000f // 每秒回落 15 dB
                val x = i * (bw + 3)
                drawRect(track, Offset(x, 0f), Size(bw, h))
                drawRect(if (pk > -1f) over else bar, Offset(x, y(pk, -60f)), Size(bw, h - y(pk, -60f)))
                drawRect(p.k, Offset(x, y(peakHold[i], -60f)), Size(bw, 1.5f))
            }
            // M / S / I（-40…0 LUFS）+ 目标线
            listOf(f.momentary, f.shortTerm, f.integrated).forEachIndexed { i, v ->
                val x = (i + 2) * (bw + 3) + 2
                drawRect(track, Offset(x, 0f), Size(bw, h))
                drawRect(bar.copy(alpha = .75f), Offset(x, y(v, -40f)), Size(bw, h - y(v, -40f)))
            }
            val ty = y(target, -40f)
            drawLine(over.copy(alpha = .8f), Offset(2 * (bw + 3), ty), Offset(size.width, ty), strokeWidth = 1f)
        }
    }
}
private fun fmt1(v: Float) = if (v <= -70f) "-∞" else ((v * 10).roundToInt() / 10f).toString()
