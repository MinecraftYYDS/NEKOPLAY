package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.Lrc
import cc.catsuki.nekoplay.LyricClock
import cc.catsuki.nekoplay.LyricLine
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 歌词时间轴的属性测试。
 * - 0.7.1 #5「逐字歌词高亮往回跳」：采样进度比帧时间旧几百毫秒，时钟不能因此倒退
 * - 歌词定位：二分查找和逐句查找结果一致
 */
class LyricPropertyTest {
    /** 一段播放：帧间隔、引擎采样周期、采样本身落后多少 */
    private data class Playback(val frameMs: Int, val hitchEvery: Int, val hitchMs: Int, val samplePeriod: Int, val staleMs: Int, val jitter: Int, val frames: Int)

    private val playbacks = Arb.bind(
        Arb.int(4..40), Arb.int(0..120), Arb.int(40..300), Arb.int(50..450), Arb.int(0..450), Arb.int(0..40), Arb.int(60..900),
    ) { f, he, hm, sp, st, j, n -> Playback(f, he, hm, sp, st, j, n) }

    /** 按 Playback 生成每一帧的 (帧时间, 引擎报告的进度, 真实进度) */
    private fun frames(p: Playback): List<Triple<Long, Long, Long>> {
        val out = ArrayList<Triple<Long, Long, Long>>()
        var f = 1_000L; var engine = 0L; var lastSample = 0L; var k = 0
        repeat(p.frames) { n ->
            f += p.frameMs + if (p.hitchEvery > 0 && n % p.hitchEvery == p.hitchEvery - 1) p.hitchMs else 0
            val real = f - 1_000L
            if (real - lastSample >= p.samplePeriod) {
                lastSample = real
                // 采样拿到手时已经旧了 staleMs，再加一点抖动；引擎进度本身不会倒退
                engine = maxOf(engine, real - p.staleMs - (k++ * 7919 % (p.jitter + 1)))
            }
            out += Triple(f, engine.coerceAtLeast(0L), real)
        }
        return out
    }

    @Test fun clockNeverGoesBackwardsWhileThePlaybackOnlyMovesForward() = runBlocking<Unit> {
        checkAll(500, playbacks) { p ->
            val clock = LyricClock()
            var prev = Long.MIN_VALUE
            for ((i, fr) in frames(p).withIndex()) {
                val shown = clock.tick(fr.first, fr.second)
                assertTrue(shown >= prev, "第 $i 帧倒退：$prev -> $shown（$p）")
                prev = shown
            }
        }
    }

    @Test fun clockStaysWithinTheSnapDistanceOfTheEngine() = runBlocking<Unit> {
        checkAll(500, playbacks) { p ->
            val clock = LyricClock()
            for ((i, fr) in frames(p).withIndex()) {
                val shown = clock.tick(fr.first, fr.second)
                // 显示值最多领先引擎采样「外推上限 + 一帧」，落后不超过跳转阈值加一帧的追赶量
                val lead = shown - fr.second
                assertTrue(lead <= 500 + p.frameMs + p.hitchMs, "第 $i 帧领先引擎 $lead ms（$p）")
                assertTrue(lead >= -(600 + p.frameMs + p.hitchMs), "第 $i 帧落后引擎 ${-lead} ms（$p）")
            }
        }
    }

    @Test fun seekingJumpsStraightToTheNewPosition() = runBlocking<Unit> {
        checkAll(300, playbacks, Arb.long(0L..600_000L)) { p, target ->
            val clock = LyricClock()
            var last = Triple(0L, 0L, 0L)
            for (fr in frames(p).take(30)) { clock.tick(fr.first, fr.second); last = fr }
            val shown = clock.tick(last.first + p.frameMs, target)
            // 离当前位置超过跳转阈值的拖动要立刻到位；近距离的拖动允许按 2 倍速追
            if (abs(target - last.second) > 600 + 500 + p.frameMs) assertEquals(target, shown, "拖动到 $target 没有立刻跳过去（$p）")
        }
    }

    private val lineSets = Arb.list(Arb.long(0L..300_000L), 0..40).let { a ->
        Arb.bind(a, Arb.long(-5_000L..320_000L)) { ts, pos -> ts.sorted().map { LyricLine(it, "x", null) } to pos }
    }

    @Test fun indexAtMatchesALinearScan() = runBlocking<Unit> {
        checkAll(2000, lineSets) { (lines, pos) ->
            val expected = lines.indexOfLast { it.t <= pos }.coerceAtLeast(0)
            assertEquals(expected, Lrc.indexAt(lines, pos), "lines=${lines.map { it.t }} pos=$pos")
        }
    }

    @Test fun parsedLrcIsSortedAndKeepsEveryTimestamp() = runBlocking<Unit> {
        val stamp = Arb.bind(Arb.int(0..99), Arb.int(0..59), Arb.int(0..999), Arb.int(1..3)) { m, s, f, digits ->
            val frac = when (digits) { 1 -> (f / 100).toString(); 2 -> "%02d".format(f / 10); else -> "%03d".format(f) }
            val ms = m * 60_000L + s * 1000L + when (digits) { 1 -> f / 100 * 100; 2 -> f / 10 * 10; else -> f }.toLong()
            "[%02d:%02d.%s]".format(m, s, frac) to ms
        }
        checkAll(500, Arb.list(stamp, 1..30)) { stamps ->
            val text = stamps.mapIndexed { i, (tag, _) -> "${tag}line$i" }.joinToString("\n")
            val lines = Lrc.parse(text, null)
            assertEquals(lines.map { it.t }.sorted(), lines.map { it.t }, "解析结果没按时间排序：$text")
            assertEquals(stamps.map { it.second }.sorted(), lines.map { it.t }, "时间戳丢了或算错：$text")
        }
    }
}
