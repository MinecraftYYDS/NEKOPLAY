package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.LyricLine
import cc.catsuki.nekoplay.Lrc
import cc.catsuki.nekoplay.PluginExtV4
import cc.catsuki.nekoplay.PluginOverlayRuntime
import cc.catsuki.nekoplay.PluginView
import cc.catsuki.nekoplay.Plugins
import cc.catsuki.nekoplay.TestEnv
import cc.catsuki.nekoplay.Track
import cc.catsuki.nekoplay.Word
import cc.catsuki.nekoplay.importAll
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 画面插件（v4）里能用属性描述的修复。
 * - 61fde5a「ctx.instrumental 和 live: 'interlude' 判定不一致」：逐字唱完、第一句之前时，倒计时在走但 ctx 说还在唱
 * - 61fde5a「第一句开始之前 ctx.index 应为 -1」
 * - ce51079「layout(ctx) 的播放数据需要 player.read 权限」：没有权限时 ctx 里不能出现歌名、歌词和进度
 * - 64f8bd6「滑块值带单精度尾数」：写进去 0.92，插件拿到 0.9200000166893005
 * - 14cc228「滑块上下限写反 / 相等时界面除以零，拖动值没对齐 step」
 */
class PluginViewPropertyTest {
    /** 一份歌词：句间隔 0.5~15 秒，部分是空行，部分带逐字（逐字可能早于下一句唱完） */
    private val lyrics = Arb.list(Arb.bind(Arb.int(500..15_000), Arb.int(0..3), Arb.int(0..4), Arb.int(200..900)) { gap, kind, nWords, wd ->
        listOf(gap, kind, nWords, wd)
    }, 0..12).let { a ->
        Arb.bind(a, Arb.int(0..20_000)) { specs, start ->
            var t = start.toLong()
            specs.map { (gap, kind, nWords, wd) ->
                val at = t; t += gap
                when (kind) {
                    0 -> LyricLine(at, "", null)
                    1 -> LyricLine(at, "整句歌词", null)
                    else -> LyricLine(at, "逐字歌词", null, List(nWords.coerceAtLeast(1)) { i -> Word(at + i * wd, wd.toLong(), "字") })
                }
            }
        }
    }

    /** 宿主算序号的方式（PluginOverlayHost）：没有歌词或第一句之前为 -1 */
    private fun hostIndex(lines: List<LyricLine>, pos: Long) = if (lines.isEmpty() || pos < lines[0].t) -1 else Lrc.indexAt(lines, pos)

    @Test fun overlayCtxAgreesWithTheInterludeCountdown() = runBlocking<Unit> {
        TestEnv.init()
        val s = Plugins.importAll("""
            // @id _prop_ctx
            // @name _prop_ctx
            // @type feature
            // @version 1.0.0
            // @api 4
            // @permissions storage, overlay, player.read
            nk.registerFeature({ overlays: [{ id: 'c', title: 'C', layout(ctx) { return { type: 'text', text: 'x' }; } }] });
        """.trimIndent())
        try {
            val spec = PluginExtV4.overlaysOf(s).first()
            val track = Track("t1", "歌", "人", "专辑", 400_000L, null)
            checkAll(3000, lyrics, Arb.long(0L..240_000L)) { lines, pos ->
                val idx = hostIndex(lines, pos)
                val ctx = PluginOverlayRuntime.buildCtx(spec, "line", PluginOverlayRuntime.Snapshot(playing = true, track = track, lines = lines, index = idx, posMs = pos))
                val instrumental = ctx.getBoolean("instrumental")
                val dots = PluginView.interludeDots(lines, idx, pos)
                val at = "pos=$pos idx=$idx lines=$lines"
                assertEquals(PluginView.isIdle(lines, idx, pos), instrumental, "ctx.instrumental 和渲染器判定不同\n$at")
                if (dots > 0) assertTrue(instrumental, "间奏倒计时在走（$dots），ctx 却说在唱\n$at")
                if (lines.isNotEmpty() && pos < lines[0].t) {
                    assertEquals(-1, ctx.getInt("index"), "第一句之前序号应为 -1\n$at")
                    assertTrue(instrumental, "第一句之前算没在唱\n$at")
                }
                val cur = lines.getOrNull(idx)
                if (cur?.words?.isNotEmpty() == true && pos >= PluginView.lineEnd(lines, idx)) assertTrue(instrumental, "逐字已唱完算没在唱\n$at")
            }
        } finally { Plugins.delete(s.id) }
    }

    @Test fun ctxCarriesNoPlaybackDataWithoutPlayerRead() = runBlocking<Unit> {
        TestEnv.init()
        val s = Plugins.importAll("""
            // @id _prop_blind
            // @name _prop_blind
            // @type feature
            // @version 1.0.0
            // @api 4
            // @permissions storage, overlay
            nk.registerFeature({ overlays: [{ id: 'c', title: 'C', layout(ctx) { return { type: 'text', text: 'x' }; } }] });
        """.trimIndent())
        try {
            val spec = PluginExtV4.overlaysOf(s).first()
            checkAll(500, lyrics, Arb.long(0L..240_000L), Arb.boolean()) { lines, pos, playing ->
                val marked = lines.mapIndexed { i, l -> l.copy(text = if (l.text.isEmpty()) "" else "SECRETLINE$i", tr = "SECRETTR$i") }
                val track = Track("SECRETID", "SECRETTITLE", "SECRETARTIST", "SECRETALBUM", 400_000L, null)
                val ctx = PluginOverlayRuntime.buildCtx(spec, "init",
                    PluginOverlayRuntime.Snapshot(playing = playing, track = track, lines = marked, index = hostIndex(marked, pos), posMs = pos))
                val text = ctx.toString()
                assertTrue("SECRET" !in text, "没有 player.read 却拿到了播放数据：$text")
                assertEquals(-1, ctx.getInt("index")); assertEquals(0, ctx.getInt("total")); assertEquals(false, ctx.getBoolean("playing"))
            }
        } finally { Plugins.delete(s.id) }
    }

    @Test fun sweepProgressStaysInRangeAndNeverRewinds() = runBlocking<Unit> {
        checkAll(1500, lyrics, Arb.long(0L..240_000L), Arb.int(1..3000), Arb.element("auto", "words", "line")) { lines, pos, dt, mode ->
            val a = hostIndex(lines, pos); val b = hostIndex(lines, pos + dt)
            for (line in lines.indices) {
                val p0 = PluginView.sweepProgress(lines, line, a, pos, mode)
                val p1 = PluginView.sweepProgress(lines, line, b, pos + dt, mode)
                assertTrue(p0 in 0f..1f && p1 in 0f..1f, "第 $line 句进度越界：$p0 / $p1")
                assertTrue(p1 >= p0, "第 $line 句进度倒退：$pos→${pos + dt} 时 $p0→$p1（$mode）\n$lines")
            }
        }
    }

    private val bound = Arb.int(-2000..2000)

    @Test fun sliderRangeIsAlwaysUsable() = runBlocking<Unit> {
        // 一半用例强制上下限相等（插件只写了 min = max 的情况，随机很难撞上）
        checkAll(3000, bound, bound, Arb.boolean()) { a, b0, same ->
            val b = if (same) a else b0
            val (lo, hi) = PluginView.sliderRange(a / 10f, b / 10f)
            assertTrue(lo < hi, "上下限 $a/10、$b/10 得到 $lo..$hi")
            assertEquals(minOf(a, b) / 10f, lo)
        }
    }

    @Test fun snappedSliderValuesStayInRangeAndOnTheGrid() = runBlocking<Unit> {
        checkAll(5000, bound, bound, Arb.int(1..400), Arb.int(-30_000..30_000)) { a, b, st, v ->
            val (lo, hi) = PluginView.sliderRange(a / 100f, b / 100f)
            val step = st / 100f
            val out = PluginView.snapStep(v / 100f, lo, hi, step)
            val at = "v=${v / 100f} 范围 $lo..$hi step=$step → $out"
            assertTrue(out >= lo - 1e-4f && out <= hi + 1e-4f, "越界\n$at")
            // 去掉浮点尾数：最多四位小数
            assertEquals(round(out * 10000.0) / 10000.0, out.toDouble(), 1e-6, "带尾数\n$at")
            if (step < hi - lo && out < hi - 1e-4f) {
                val k = (out - lo) / step
                assertTrue(abs(k - round(k)) < 1e-2, "没有对齐 step\n$at")
            }
        }
    }

    @Test fun sliderSettingsReachThePluginExactlyAsWritten() = runBlocking<Unit> {
        TestEnv.init()
        val s = Plugins.importAll("""
            // @id _prop_slider
            // @name _prop_slider
            // @type feature
            // @version 1.0.0
            // @api 4
            // @permissions storage, overlay
            nk.registerFeature({ settings: [{ section: 'a', key: 'k', type: 'slider', min: -50, max: 50, default: 1 }] });
        """.trimIndent())
        Plugins.set(s.id, true)
        try {
            // 设置页写入的是数字；字符串形式的写入见不变量清单
            checkAll(1500, Arb.int(-5000..5000)) { c ->
                val v = c / 100.0
                PluginExtV4.writeStore(s.id, "k", v)
                assertEquals(v, PluginExtV4.settingValues(s.id).getDouble("k"), "写入 $v，插件拿到的值不一样")
            }
        } finally { Plugins.delete(s.id) }
    }
}
