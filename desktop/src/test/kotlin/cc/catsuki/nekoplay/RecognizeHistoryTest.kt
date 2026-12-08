package cc.catsuki.nekoplay

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #44 识曲记录、连续识别的节奏、结果卡片的同步歌词 */
class RecognizeHistoryTest {
    private fun track(id: String, dur: Long = 200_000) = Track(id, "t$id", "a$id", "al", dur, "https://x/$id.jpg", listOf("9" to "a$id"), "7")
    private fun entry(id: String, at: Long, s: Long = 0) = RecognizeHistory.Entry(track(id), at, s)
    private fun found(id: String, startMs: Long = 0, dur: Long = 200_000) = ListenResult.Found(listOf(AudioMatch.Hit(track(id, dur), startMs, null)))

    @Test fun theSameSongSoonAfterOnlyRefreshesTheNewestEntry() {
        val l = listOf(entry("1", 1_000), entry("2", 500))
        assertEquals(listOf(entry("1", 61_000), entry("2", 500)), RecognizeHistory.added(l, entry("1", 61_000)))
        // 隔得久了、或者中间夹着别的歌，都是新的一条
        val later = 1_000 + RecognizeHistory.SAME_MS
        assertEquals(3, RecognizeHistory.added(l, entry("1", later)).size)
        assertEquals(3, RecognizeHistory.added(l, entry("2", 2_000)).size)
        // 时钟往回拨不算同一次
        assertEquals(3, RecognizeHistory.added(l, entry("1", 999)).size)
    }

    @Test fun historyIsNewestFirstAndCapped() = runBlocking<Unit> {
        checkAll(300, Arb.list(Arb.int(0..5), 0..40), Arb.long(0L..3 * RecognizeHistory.SAME_MS)) { ids, step ->
            var l = emptyList<RecognizeHistory.Entry>(); var at = 0L
            for (id in ids) { at += step; l = RecognizeHistory.added(l, entry(id.toString(), at)) }
            assertTrue(l.size <= RecognizeHistory.MAX)
            assertTrue(l.zipWithNext().all { (a, b) -> a.at >= b.at })
            if (ids.isNotEmpty()) assertEquals(ids.last().toString(), l.first().track.id)
            // 相邻两条是同一首时一定隔得够久
            assertTrue(l.zipWithNext().all { (a, b) -> a.track.id != b.track.id || a.at - b.at >= RecognizeHistory.SAME_MS })
        }
        var l = emptyList<RecognizeHistory.Entry>()
        repeat(RecognizeHistory.MAX + 7) { l = RecognizeHistory.added(l, entry("$it", it.toLong())) }
        assertEquals(RecognizeHistory.MAX, l.size); assertEquals("${RecognizeHistory.MAX + 6}", l.first().track.id)
    }

    @Test fun entriesSurviveASaveAndLoad() {
        val l = listOf(entry("1", 1_700_000_000_000, 42_000), entry("2", 1_600_000_000_000))
        assertEquals(l, RecognizeHistory.decode(RecognizeHistory.encode(l)))
        // 坏掉的条目跳过，不影响别的
        val broken = "[{\"t\":{\"id\":\"3\",\"t\":\"x\"},\"at\":5},{\"oops\":1},7]"
        assertEquals(listOf("3"), RecognizeHistory.decode(broken).map { it.track.id })
    }

    @Test fun theSongPositionRunsOnFromWhereTheClipStarted() {
        assertEquals(42_000L + 3_500, RecognizeClock.songPos(42_000, 10_000, 13_500))
        // 时钟往回拨时不倒退到片段之前
        assertEquals(42_000L, RecognizeClock.songPos(42_000, 10_000, 9_000))
    }

    @Test fun continuousModeWaitsForTheRestOfTheSongAtMostHalfAMinute() {
        assertEquals(10_000L, RecognizeClock.waitAfterHit(200_000, 190_000))
        assertEquals(RecognizeClock.MAX_WAIT_MS, RecognizeClock.waitAfterHit(200_000, 10_000))
        assertEquals(0L, RecognizeClock.waitAfterHit(200_000, 260_000))
        assertEquals(RecognizeClock.MAX_WAIT_MS, RecognizeClock.waitAfterHit(0, 10_000))
    }

    @Test fun continuousModeStopsOnErrorsAndSilenceAndRetriesMisses() {
        assertNull(RecognizeClock.next(false, found("1"), false, 0, 0))
        assertNull(RecognizeClock.next(true, ListenResult.Failed("x"), false, 0, 0))
        assertNull(RecognizeClock.next(true, ListenResult.NotFound, quiet = true, recAt = 0, now = 0))
        assertEquals(RecognizeClock.RETRY_MS, RecognizeClock.next(true, ListenResult.NotFound, false, 0, 0))
        // 片段从 190 秒开始、录音开始后过了 4 秒：这首还剩 6 秒
        assertEquals(6_000L, RecognizeClock.next(true, found("1", 190_000), false, recAt = 1_000, now = 5_000))
    }

    @Test fun aMissInContinuousModeKeepsTheLastSongOnScreen() {
        assertFalse(RecognizeClock.replaces(true, ListenResult.NotFound, found("1")))
        assertTrue(RecognizeClock.replaces(true, ListenResult.NotFound, null))
        assertTrue(RecognizeClock.replaces(true, found("2"), found("1")))
        assertTrue(RecognizeClock.replaces(true, ListenResult.Failed("x"), found("1")))
        assertTrue(RecognizeClock.replaces(false, ListenResult.NotFound, found("1")))
    }

    @Test fun theLiveLyricFollowsThePosition() {
        val lines = listOf(LyricLine(5_000, "a", null), LyricLine(9_000, "b", null), LyricLine(20_000, "c", null))
        assertEquals(-1, liveLine(lines, 4_999, 60_000))
        assertEquals(0, liveLine(lines, 5_000, 60_000))
        assertEquals(1, liveLine(lines, 19_999, 60_000))
        assertEquals(2, liveLine(lines, 59_000, 60_000))
        assertEquals(LIVE_DONE, liveLine(lines, 60_001, 60_000))
        // 不知道时长就一直停在最后一句
        assertEquals(2, liveLine(lines, 600_000, 0))
        assertEquals(-1, liveLine(emptyList(), 10_000, 60_000))
    }

    /** 假麦克风：8 kHz 噪声，按 10 倍速给（真麦克风是实时的，太快的话命中前五次请求就都发出去了） */
    private class Noise : MicStream {
        override val sampleRate = 8000
        @Volatile var closed = false
        private val r = Random(3)
        override fun read(out: FloatArray): Int {
            if (closed) return -1
            Thread.sleep(out.size * 100L / sampleRate)
            for (i in out.indices) out[i] = (r.nextFloat() - .5f) * .2f
            return out.size
        }
        override fun close() { closed = true }
    }

    @Test fun continuousModeLogsSongAfterSongUntilStopped() = runBlocking<Unit> {
        TestEnv.init(); RecognizeHistory.load(); RecognizeHistory.clear()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // 每次会话第一次请求就命中：第 1 次是歌 A，之后是歌 B；两首都只剩一点点，几乎不用等
        val sessions = Collections.synchronizedList(mutableListOf<String>())
        val opened = Collections.synchronizedList(mutableListOf<Noise>())
        val ui = ListenUi(scope) { _, session, _ ->
            if (session !in sessions) sessions += session
            val id = if (sessions.indexOf(session) == 0) "A" else "B"
            listOf(AudioMatch.Hit(track(id, 1_000), 999_000, null))
        }
        try {
            ui.start(auto = true) { Noise().also { opened += it } }
            withTimeout(20_000) { while (sessions.size < 3) delay(10) }
            assertTrue(ui.active)
            ui.stop()
            delay(200)
            assertFalse(ui.active); assertFalse(ui.recording)
            assertTrue(opened.all { it.closed }, "每次录音都关掉")
            // A 一条、B 连着认出几次只记一条
            assertEquals(listOf("B", "A"), RecognizeHistory.list.value.map { it.track.id })
            assertEquals("B", (ui.result as ListenResult.Found).hits.first().track.id)
        } finally { scope.cancel(); RecognizeHistory.clear() }
    }

    @Test fun restartingRightAfterStopKeepsTheNewRun() = runBlocking<Unit> {
        TestEnv.init()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ui = ListenUi(scope) { _, _, _ -> emptyList() }
        try {
            val first = Noise(); ui.start { first }
            withTimeout(5_000) { while (ui.meter.seconds < .3f) delay(5) }
            // 停了马上再开（切换来源、改连续识别开关都这样）：上一次收尾时不能把新的这次也标成结束
            val second = Noise(); ui.stop(); ui.start { second }
            delay(300)
            assertTrue(first.closed)
            assertTrue(ui.active && ui.recording, "新的这次被上一次的收尾停掉了")
            assertFalse(second.closed)
            ui.stop(); delay(100); assertTrue(second.closed)
        } finally { scope.cancel() }
    }

    @Test fun withoutContinuousModeOneHitEndsTheRun() = runBlocking<Unit> {
        TestEnv.init(); RecognizeHistory.load(); RecognizeHistory.clear()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var calls = 0
        val ui = ListenUi(scope) { _, _, _ -> calls++; listOf(AudioMatch.Hit(track("C", 1_000), 999_000, null)) }
        try {
            ui.start { Noise() }
            withTimeout(20_000) { while (ui.active) delay(10) }
            assertIs<ListenResult.Found>(ui.result)
            assertEquals(1, calls)
            assertTrue(ui.resultRecAt > 0)
            assertEquals(listOf("C"), RecognizeHistory.list.value.map { it.track.id })
        } finally { scope.cancel(); RecognizeHistory.clear() }
    }
}
