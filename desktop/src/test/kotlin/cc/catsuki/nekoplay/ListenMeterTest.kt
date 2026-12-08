package cc.catsuki.nekoplay

import io.kotest.property.Arb
import io.kotest.property.arbitrary.float
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #40 识曲页的录音读数：环形缓冲、声波高度、两格之间的插值、识别节点 */
class ListenMeterTest {
    @Test fun levelsReadBackNewestFirstAcrossTheRing() = runBlocking<Unit> {
        checkAll(800, Arb.list(Arb.float(0f..1f), 0..300), Arb.int(1..40)) { lv, size ->
            val m = ListenMeter(size)
            lv.forEachIndexed { i, v -> m.tick((i + 1) * .05f, v) }
            for (ago in -2 until size + 3) {
                // 坏读数（NaN）当成没声音
                val want = if (ago < 0 || ago >= size) 0f else lv.getOrNull(lv.size - 1 - ago)?.takeUnless { it.isNaN() } ?: 0f
                assertEquals(want, m.level(ago), "size=$size n=${lv.size} ago=$ago")
            }
            m.reset(); assertEquals(0, m.ticks); assertEquals(0f, m.level(0)); assertEquals(0f, m.seconds)
        }
    }

    @Test fun waveHeightStaysInRangeAndTheLoudestBarIsFull() = runBlocking<Unit> {
        checkAll(800, Arb.list(Arb.float(0f..1f), 1..120)) { lv ->
            val m = ListenMeter(); lv.forEach { m.tick(0f, it) }
            for (ago in 0 until minOf(lv.size, m.size)) {
                val s = m.shaped(ago); val raw = ListenMeter.shape(m.level(ago))
                assertTrue(s in 0f..1f && s <= raw + 1e-5f, "ago=$ago $s > $raw")
                // 最近 2 秒里最响的那格画满它自己的高度
                val window = (ago until minOf(ago + ListenMeter.PEAK_TICKS, lv.size, m.size)).map { m.level(it) }
                if (m.level(ago) > 0f && m.level(ago) >= window.max()) assertEquals(raw, s, 1e-5f)
                if (m.level(ago) == 0f) assertEquals(0f, s)
            }
            // 越响显示越高
            val sorted = (0..100).map { ListenMeter.shape(it / 100f) }
            assertTrue(sorted.zipWithNext().all { (a, b) -> b >= a }); assertEquals(0f, sorted.first()); assertEquals(1f, sorted.last(), 1e-6f)
        }
    }

    @Test fun phaseAndSecondsMoveSmoothlyBetweenTicks() = runBlocking<Unit> {
        checkAll(400, Arb.list(Arb.int(0..120), 1..60)) { gaps ->
            val m = ListenMeter(); var now = 1000L; var last = 0f; var sec = 0f
            assertEquals(0f, m.smoothSeconds(now))
            for (g in gaps) {
                sec += .05f; m.tick(sec, .1f)
                assertEquals(0f, m.phase(now), "新的一格从 0 开始")
                now += g
                val ph = m.phase(now)
                assertEquals((g / 50f).coerceIn(0f, 1f), ph, 1e-6f)
                val s = m.smoothSeconds(now)
                assertTrue(s >= last - 1e-5f, "秒数倒退：$last → $s"); assertTrue(s <= 15f && s >= sec && s <= sec + .05f + 1e-5f)
                last = s
            }
        }
    }

    @Test fun aQuietBarIsScaledAgainstTheRecentPeak() {
        // 整体高度看峰值，单格按相对峰值的平方：0.1 跟在 0.5 后面是 shape(0.5) × 0.04
        val m = ListenMeter(); m.tick(.05f, .5f); m.tick(.1f, .1f)
        assertEquals(ListenMeter.shape(.5f) * .04f, m.shaped(0), 1e-6f)
        assertEquals(ListenMeter.shape(.5f), m.shaped(1), 1e-6f)
    }

    @Test fun aVeryQuietLoudestBarIsStillFull() {
        // CI 上 kotest 缩出来的反例：只有一格 6.58e-5，以前被 1e-4 的下限压成 43%
        val m = ListenMeter(); m.tick(0f, 6.581495e-5f)
        assertEquals(ListenMeter.shape(6.581495e-5f), m.shaped(0), 1e-9f)
    }

    @Test fun secondsNeverRunPastTheLastCheckpoint() {
        val m = ListenMeter(); m.tick(15f, .1f)
        m.phase(0); assertEquals(15f, m.smoothSeconds(1000))
    }

    @Test fun checkpointsRememberTheirLatestState() {
        val m = ListenMeter()
        assertNull(m.attemptState(0))
        m.attempt(1, AttemptState.Sent); m.attempt(3, AttemptState.Sent); m.attempt(3, AttemptState.Hit)
        m.attempt(0, AttemptState.Hit); m.attempt(6, AttemptState.Hit)
        assertEquals(listOf(AttemptState.Sent, null, AttemptState.Hit, null, null), (0 until 5).map { m.attemptState(it) })
        assertNull(m.attemptState(5)); assertNull(m.attemptState(-1))
        m.reset(); assertEquals(List(5) { null }, (0 until 5).map { m.attemptState(it) })
    }

    @Test fun silenceNeedsAFullSecondOfNothing() {
        // 内录被拒时 AudioRecord 给全 0（#42）：录满 1 秒、最大音量低于阈值才算没声音
        val m = ListenMeter()
        repeat(19) { m.tick((it + 1) * .05f, 0f) }
        assertFalse(m.silent)
        m.tick(1f, Float.NaN); assertTrue(m.silent)
        m.tick(1.05f, 5e-5f); assertTrue(m.silent)
        m.tick(1.1f, ListenMeter.SILENT); assertFalse(m.silent)
        assertEquals(ListenMeter.SILENT, m.loudest)
        m.tick(1.15f, 3f); assertEquals(1f, m.loudest)
        m.reset(); assertEquals(0f, m.loudest); assertFalse(m.silent)
    }
}
