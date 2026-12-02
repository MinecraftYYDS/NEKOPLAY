package cc.catsuki.nekoplay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LyricClockTest {
    /** 模拟桌面端：真实进度匀速走，引擎每 200ms 才更新一次，帧率 60fps */
    @Test fun neverGoesBackwardsWithStaleSamples() {
        val clock = LyricClock()
        var prev = Long.MIN_VALUE
        var engine = 0L
        var f = 1000L
        repeat(60 * 20) { n ->
            f += 16 + (n % 3) // 16~18ms 一帧
            val real = f - 1000L
            if (real - engine >= 200) engine = real - (n % 5) * 10 // 采样本身也有点抖
            val shown = clock.tick(f, engine)
            assertTrue(shown >= prev, "frame $n went back: $prev -> $shown")
            prev = shown
        }
    }

    @Test fun staysCloseToRealPlayback() {
        val clock = LyricClock()
        var engine = 0L
        var f = 0L
        var maxErr = 0L
        repeat(60 * 20) { n ->
            f += 16
            if (f - engine >= 200) engine = f
            val shown = clock.tick(f, engine)
            if (n > 60) maxErr = maxOf(maxErr, kotlin.math.abs(shown - f))
        }
        assertTrue(maxErr < 250, "drifted $maxErr ms")
    }

    @Test fun seekJumpsImmediatelyBothWays() {
        val clock = LyricClock()
        var f = 0L
        repeat(30) { f += 16; clock.tick(f, f) }
        f += 16
        assertEquals(60_000L, clock.tick(f, 60_000L))
        f += 16
        assertEquals(5_000L, clock.tick(f, 5_000L))
    }

    @Test fun stallDoesNotRunAway() {
        val clock = LyricClock()
        var f = 0L
        repeat(30) { f += 16; clock.tick(f, 480) }
        var shown = 0L
        repeat(200) { f += 16; shown = clock.tick(f, 480) } // 缓冲 3 秒，引擎进度不动
        assertTrue(shown <= 480 + 500, "ran to $shown while engine was stalled")
    }
}
