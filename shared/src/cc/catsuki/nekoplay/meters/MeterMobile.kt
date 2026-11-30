package cc.catsuki.nekoplay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 手机版仪表（没有系统级置顶条，换成三处）：
 * 1. 播放页「仪表带」：封面下面一条，左边左右滑切仪表，右边固定一块响度读数；点一下进全屏仪表页
 * 2. 全屏仪表页（竖屏）：响度大卡片在最上面，波形 / 频谱 / 频谱图整宽，相位图和示波器两个一排
 * 3. 横屏：和桌面仪表条一样的一排（MeterBarView）
 * 另外迷你播放条顶边有一条细波形，提示「仪表在工作」
 */

/** 仪表带里能滑的仪表：插件 mobile.strip 指定的，否则取布局里除响度以外的前几个 */
fun MeterPreset.stripMeters(specs: Map<String, MeterSpec>): List<String> =
    strip.filter { it in specs }.ifEmpty { allMeters.filter { specs[it]?.type != "loudness" && it in specs }.take(4) }

/** 布局里的第一个响度表（仪表带右边、全屏页顶部都用它） */
fun MeterPreset.loudnessMeter(specs: Map<String, MeterSpec>): MeterSpec? =
    allMeters.mapNotNull { specs[it] }.firstOrNull { it.type == "loudness" } ?: specs.values.firstOrNull { it.type == "loudness" }

/** 播放页仪表带 */
@Composable fun MeterStrip(preset: MeterPreset, specs: Map<String, MeterSpec>, modifier: Modifier = Modifier, onOpen: () -> Unit = {}) {
    DisposableEffect(Unit) { MeterEngine.acquire(); onDispose { MeterEngine.release() } }
    val p = c
    val ids = remember(preset.key, specs.keys) { preset.stripMeters(specs) }
    val loud = remember(preset.key, specs.keys) { preset.loudnessMeter(specs) }
    val pager = rememberPagerState { ids.size.coerceAtLeast(1) }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().height(84.dp).background(p.l1)) {
            HorizontalPager(pager, Modifier.weight(1f).fillMaxHeight()) { i -> MeterCell(specs[ids.getOrNull(i)], Modifier.fillMaxSize().press(onClick = onOpen)) }
            if (loud != null) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(p.l2))
                CompactLoudness(loud, Modifier.width(92.dp).fillMaxHeight().press(onClick = onOpen))
            }
        }
        // 页码点
        if (ids.size > 1) Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.Center) {
            ids.indices.forEach { i ->
                Box(Modifier.padding(horizontal = 3.dp).size(if (i == pager.currentPage) 6.dp else 4.dp).clip(CircleShape)
                    .background(if (i == pager.currentPage) p.k else p.l3))
            }
        }
    }
}

/** 仪表带右边的小响度块：大号 LUFS 数字 + 一条峰值细条 */
@Composable fun CompactLoudness(spec: MeterSpec, modifier: Modifier) {
    val p = c
    val target = spec.options.optDouble("target", -14.0).toFloat()
    var f by remember { mutableStateOf<MeterFrame?>(null) }
    LaunchedEffect(Unit) { while (true) { f = MeterEngine.frame; kotlinx.coroutines.delay(100) } }
    Column(modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
        T("LUFS", 9, p.s, 700, mono = true, ls = .08f)
        val v = f?.shortTerm ?: -120f
        T(if (v <= -70f) "-∞" else ((v * 10).roundToInt() / 10f).toString(), 20, if (v > target + 1) p.bad else p.k, 800, mono = true)
        Canvas(Modifier.fillMaxWidth().height(4.dp)) {
            MeterEngine.tick
            val fr = MeterEngine.frame ?: return@Canvas
            val pk = max(fr.peakL, fr.peakR)
            drawRect(p.l2)
            drawRect(if (pk > -1f) p.bad else p.p, size = Size(size.width * ((pk + 60f) / 60f).coerceIn(0f, 1f), size.height))
        }
    }
}

/** 全屏仪表页（竖屏）：响度在上，其余按布局顺序；相位图、示波器这种方形的两个拼一排 */
@Composable fun MeterPageView(preset: MeterPreset, specs: Map<String, MeterSpec>, modifier: Modifier = Modifier) {
    DisposableEffect(Unit) { MeterEngine.acquire(); onDispose { MeterEngine.release() } }
    val p = c
    val loud = preset.loudnessMeter(specs)
    val rest = preset.allMeters.mapNotNull { specs[it] }.filter { it.type != "loudness" }
    val square = setOf("stereometer", "oscilloscope")
    Column(modifier.verticalScrollIfNeeded()) {
        if (loud != null) { MeterCell(loud, Modifier.fillMaxWidth().height(132.dp)); Divider() }
        var i = 0
        while (i < rest.size) {
            val s = rest[i]
            val next = rest.getOrNull(i + 1)
            if (s.type in square && next != null && next.type in square) {
                Row(Modifier.fillMaxWidth().height(170.dp)) {
                    MeterCell(s, Modifier.weight(1f).fillMaxHeight())
                    Box(Modifier.width(1.dp).fillMaxHeight().background(p.l2))
                    MeterCell(next, Modifier.weight(1f).fillMaxHeight())
                }
                i += 2
            } else {
                val h = when (s.type) { "spectrum" -> 190.dp; "spectrogram" -> 170.dp; "waveform" -> 120.dp; else -> 160.dp }
                MeterCell(s, Modifier.fillMaxWidth().height(h)); i++
            }
            Divider()
        }
    }
}

@Composable private fun Divider() = Box(Modifier.fillMaxWidth().height(1.dp).background(c.l2))
@Composable private fun Modifier.verticalScrollIfNeeded() = this.then(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()))

/** 迷你播放条顶边的细波形（最近 3 秒，单色） */
@Composable fun MiniWaveLine(modifier: Modifier = Modifier) {
    DisposableEffect(Unit) { MeterEngine.acquire(); onDispose { MeterEngine.release() } }
    val col = c.p
    Canvas(modifier) {
        MeterEngine.tick
        val head = MeterEngine.waveHead
        val cols = min(600L, head).toInt()
        if (cols == 0) return@Canvas
        val step = size.width / 600f
        for (i in 0 until cols) {
            val k = ((head - 1 - i) % MeterEngine.WAVE_COLS).toInt()
            val a = kotlin.math.sqrt((MeterEngine.waveMax[k] - MeterEngine.waveMin[k]).coerceIn(0f, 2f) / 2f) // 开方：小音量也看得见
            val hh = max(1f, a * size.height)
            drawRect(col.copy(alpha = .35f + .65f * a), Offset(size.width - (i + 1) * step, size.height - hh), Size(step + .5f, hh))
        }
    }
}

/** 播放页仪表带占的高度（没开就是 0，封面按剩下的空间排） */
@Composable fun playerMeterStripH(): androidx.compose.ui.unit.Dp = if (MeterBar.stripOn()) 106.dp else 0.dp

/** 播放页里的仪表带：在控制组上面、和封面同宽；切到歌词页时淡出并卸载（停采样） */
@Composable fun PlayerMeterStrip(modifier: Modifier, width: androidx.compose.ui.unit.Dp, lyricsT: () -> Float) {
    val nav = LocalNav.current
    if (!MeterBar.stripOn() || nav.lyrics) return
    val specs = Meters.specs(); val preset = MeterBar.current() ?: return
    Box(modifier.fillMaxWidth().height(106.dp).graphicsLayer { alpha = (1 - lyricsT() / .45f).coerceIn(0f, 1f) }, contentAlignment = Alignment.TopCenter) {
        MeterStrip(preset, specs, Modifier.width(width).padding(top = 8.dp)) { nav.player = false; nav.push(Page.Meters) }
    }
}

/** 全屏仪表页：竖屏按列排，横屏和桌面仪表条一样一排 */
@Composable fun MetersPage() {
    val p = c
    val specs = Meters.specs(); val presets = Meters.presets()
    val preset = MeterBar.current(presets)
    Column(Modifier.fillMaxSize()) {
        when {
            Plat.impl.tap == null -> T(tr("这个平台还不支持音频仪表"), 13, p.s, modifier = Modifier.padding(18.dp))
            preset == null -> T(tr("没有启用仪表插件：到 设置 → 插件 导入或打开一个仪表插件"), 13, p.s, lines = 3, modifier = Modifier.padding(18.dp))
            else -> {
                if (presets.size > 1) Box(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                    ChipRow(presets.map { it.title }, presets.indexOf(preset).coerceAtLeast(0)) { MeterBar.choose(presets[it].key) }
                }
                key(preset.key) {
                    if (Screen.landscape) MeterBarView(preset, specs, Modifier.fillMaxWidth().weight(1f))
                    else MeterPageView(preset, specs, Modifier.fillMaxWidth().weight(1f).padding(horizontal = 6.dp))
                }
            }
        }
    }
}
