package cc.catsuki.nekoplay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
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

/** 播放页仪表带：上面一排是仪表（左右滑） + 固定的响度块；下面一行仪表名，当前的加粗，点名字直接跳过去 */
@Composable fun MeterStrip(preset: MeterPreset, specs: Map<String, MeterSpec>, modifier: Modifier = Modifier, onOpen: () -> Unit = {}) {
    DisposableEffect(Unit) { MeterEngine.acquire(); onDispose { MeterEngine.release() } }
    val p = c
    val scope = rememberCoroutineScope()
    val ids = remember(preset.key, specs.keys) { preset.stripMeters(specs) }
    val loud = remember(preset.key, specs.keys) { preset.loudnessMeter(specs) }
    val pager = rememberPagerState { ids.size.coerceAtLeast(1) }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().height(STRIP_METER_H).background(p.l1)) {
            HorizontalPager(pager, Modifier.weight(1f).fillMaxHeight()) { i ->
                MeterCell(specs[ids.getOrNull(i)], Modifier.fillMaxSize().press(onClick = onOpen), label = false)
            }
            if (loud != null) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(p.l2))
                CompactLoudness(loud, Modifier.width(84.dp).fillMaxHeight().press(onClick = onOpen))
            }
        }
        // 仪表名当页码：一眼知道现在看的是什么，点名字直接切过去
        if (ids.size > 1) Row(Modifier.fillMaxWidth().height(STRIP_TABS_H), verticalAlignment = Alignment.CenterVertically) {
            ids.forEachIndexed { i, id ->
                val on = i == pager.currentPage
                T((specs[id]?.title ?: id).uppercase(), 9, if (on) p.k else p.s.copy(alpha = .6f), if (on) 800 else 600, mono = true, ls = .08f,
                    modifier = Modifier.press { scope.launch { pager.animateScrollToPage(i) } }.padding(end = 14.dp, top = 4.dp, bottom = 4.dp))
            }
        }
    }
}
private val STRIP_METER_H = 60.dp
private val STRIP_TABS_H = 24.dp
/** 仪表带上方留的空：矮屏上歌名三行实际比封面计算时预留的高一点，留出来免得压住音质那一行 */
private val STRIP_GAP = 26.dp

/** 仪表带右边的小响度块：短时 LUFS + 一条峰值细条（只有真的快削波时才变红） */
@Composable fun CompactLoudness(spec: MeterSpec, modifier: Modifier) {
    val p = c
    var f by remember { mutableStateOf<MeterFrame?>(null) }
    LaunchedEffect(Unit) { while (true) { f = MeterEngine.frame; kotlinx.coroutines.delay(150) } }
    Column(modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        val v = f?.shortTerm ?: -120f
        T("LUFS S", 9, p.s, 700, mono = true, ls = .08f)
        T(if (v <= -70f) "-∞" else ((v * 10).roundToInt() / 10f).toString(), 18, p.k, 800, mono = true)
        Canvas(Modifier.fillMaxWidth().height(3.dp).graphicsLayer {}) {
            MeterEngine.tick
            val fr = MeterEngine.frame ?: return@Canvas
            val pk = max(fr.peakL, fr.peakR)
            val w = size.width * ((pk + 48f) / 48f).coerceIn(0f, 1f)
            drawRect(p.l2)
            drawRect(p.p, size = Size(w, size.height))
            if (pk > -0.3f) drawRect(p.bad, Offset(size.width - 4.dp.toPx(), 0f), Size(4.dp.toPx(), size.height))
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
    Canvas(modifier.graphicsLayer {}) {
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
@Composable fun playerMeterStripH(): androidx.compose.ui.unit.Dp = if (MeterBar.stripOn()) STRIP_METER_H + STRIP_TABS_H + STRIP_GAP else 0.dp

/** 播放页里的仪表带：在控制组正上方、左右边距和进度条 / 按钮一样（22dp）；切到歌词页时淡出并卸载（停采样） */
/** ctrlH：下面控制组的高度（px）；belowCover：封面下面到控制组之间的空间（px，含歌名那几行） */
@Composable fun PlayerMeterStrip(modifier: Modifier, ctrlH: Float, belowCover: Float, lyricsT: () -> Float) {
    val nav = LocalNav.current
    if (!MeterBar.stripOn() || nav.lyrics) return
    val specs = remember(Plugins.rev) { Meters.specs() }
    val preset = remember(Plugins.rev, MeterBar.preset) { MeterBar.current() } ?: return
    // 歌名、歌手、音质三行大约 112dp；剩下的空当里让仪表带上下居中，不再死贴在控制组上面
    val d = androidx.compose.ui.platform.LocalDensity.current
    val bottom = with(d) { (ctrlH + ((belowCover - 112.dp.toPx()) / 2).coerceAtLeast(0f)).toDp() }
    Box(modifier.padding(bottom = bottom).fillMaxWidth().height(playerMeterStripH()).padding(horizontal = 22.dp).graphicsLayer { alpha = (1 - lyricsT() / .45f).coerceIn(0f, 1f) },
        contentAlignment = Alignment.BottomCenter) {
        MeterStrip(preset, specs, Modifier.fillMaxWidth()) { nav.player = false; nav.push(Page.Meters) }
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
