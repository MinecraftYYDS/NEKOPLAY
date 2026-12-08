package cc.catsuki.nekoplay

import io.kotest.property.Arb
import io.kotest.property.arbitrary.double
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** #34 边录边识别：什么时候发请求、命中就停、结果怎么归类、麦克风一定关掉 */
class AudioListenTest {
    /** 假麦克风：8 kHz，录到 [seconds] 秒就没了（null 表示不会停） */
    private class FakeMic(val seconds: Double?, val pace: Long = 0) : MicStream {
        override val sampleRate = 8000
        var sent = 0; @Volatile var closed = false
        private val r = Random(1)
        override fun read(out: FloatArray): Int {
            if (closed) return -1
            val left = seconds?.let { (it * sampleRate).toInt() - sent } ?: Int.MAX_VALUE
            if (left <= 0) return 0
            if (pace > 0) Thread.sleep(pace)
            val n = minOf(out.size, left)
            for (i in 0 until n) out[i] = (r.nextFloat() - .5f) * .2f
            sent += n; return n
        }
        override fun close() { closed = true }
    }

    private data class Call(val duration: Int, val seconds: Double, val session: String, val times: Int)

    private fun hit(id: String) = AudioMatch.Hit(Track(id, "t$id", "a", "al", 1000, null), 0, null)

    @Test fun triesAtEachCheckpointWithOneSessionAndStopsAtTheFirstHit() = runBlocking<Unit> {
        checkAll(40, Arb.int(1..6)) { hitAt ->
            val mic = FakeMic(null)
            val calls = Collections.synchronizedList(ArrayList<Call>())
            val r = AudioListen.run(mic, matcher = { p, s, t -> calls += Call(p.duration, p.seconds, s, t); if (t == hitAt) listOf(hit("$t")) else emptyList() })
            assertTrue(mic.closed, "麦克风没关")
            val seen = calls.sortedBy { it.times }
            assertEquals(1, seen.map { it.session }.toSet().size, "同一次识别要用同一个会话")
            assertEquals((1..seen.size).toList(), seen.map { it.times })
            // 第 n 次用的是录满 3、6、9、12、15 秒时的全部录音
            seen.forEach { assertEquals(AudioMatch.ATTEMPTS[it.times - 1], it.duration); assertEquals(AudioMatch.ATTEMPTS[it.times - 1].toDouble(), it.seconds, 1e-9) }
            if (hitAt <= AudioMatch.ATTEMPTS.size) {
                assertEquals(ListenResult.Found(listOf(hit("$hitAt"))), r)
                assertTrue(seen.size >= hitAt)
            } else {
                assertEquals(ListenResult.NotFound, r)
                assertEquals(AudioMatch.ATTEMPTS.size, seen.size, "15 秒内每个检查点都要试")
                assertEquals(15 * 8000, mic.sent, "最多录 15 秒")
            }
        }
    }

    @Test fun aHitStopsTheRecordingEarly() = runBlocking<Unit> {
        val mic = FakeMic(null, pace = 5)
        val r = AudioListen.run(mic, matcher = { _, _, t -> if (t == 1) listOf(hit("x")) else emptyList() })
        assertIs<ListenResult.Found>(r)
        assertTrue(mic.sent < 6 * 8000, "第一次就命中了还在录：${mic.sent / 8000.0} 秒")
    }

    @Test fun aRecordingThatEndsEarlyStillGetsALastTry() = runBlocking<Unit> {
        // 正好停在检查点上（3、6、15 秒）不能重复再试；边界附近也算进来
        for (end in listOf(1.95, 2.0, 3.0, 6.0, 6.05, 15.0)) lastTry(end)
        checkAll(150, Arb.double(0.0..16.0)) { lastTry(it) }
    }

    private suspend fun lastTry(end: Double) {
        run {
            val mic = FakeMic(end)
            val calls = Collections.synchronizedList(ArrayList<Call>())
            val r = AudioListen.run(mic, matcher = { p, s, t -> calls += Call(p.duration, p.seconds, s, t); emptyList() })
            assertTrue(mic.closed)
            val got = (mic.sent / 8000.0)
            val checkpoints = AudioMatch.ATTEMPTS.filter { it <= got + 1e-9 }
            val tail = got >= 2.0 && checkpoints.size < AudioMatch.ATTEMPTS.size && got > (checkpoints.lastOrNull() ?: 0) + 1e-9
            val expect = checkpoints.map { it.toDouble() } + (if (tail) listOf(minOf(got, AudioPrint.fit(got)!!.first)) else emptyList())
            assertEquals(expect, calls.sortedBy { it.times }.map { Math.round(it.seconds * 8000) / 8000.0 }, "录了 $got 秒")
            if (calls.isEmpty()) assertIs<ListenResult.Failed>(r, "录了 $got 秒") else assertEquals(ListenResult.NotFound, r)
        }
    }

    @Test fun failsOnlyWhenEveryRequestFailed() = runBlocking<Unit> {
        val all = AudioListen.run(FakeMic(null), matcher = { _, _, t -> throw SourceError("坏了 $t") })
        assertEquals(ListenResult.Failed("坏了 5"), all)
        val some = AudioListen.run(FakeMic(null), matcher = { _, _, t -> if (t % 2 == 0) throw SourceError("坏了") else emptyList() })
        assertEquals(ListenResult.NotFound, some)
        // 出错的那次之后还有命中，照样算找到
        val later = AudioListen.run(FakeMic(null), matcher = { _, _, t -> if (t == 1) throw SourceError("坏了") else if (t == 3) listOf(hit("y")) else emptyList() })
        assertIs<ListenResult.Found>(later)
    }

    @Test fun everyAttemptReportsSentThenExactlyOneOutcome() = runBlocking<Unit> {
        checkAll(60, Arb.int(0..4), Arb.int(1..6)) { failAt, hitAt ->
            val log = Collections.synchronizedList(ArrayList<Pair<Int, AttemptState>>())
            val r = AudioListen.run(FakeMic(null), onAttempt = { n, s -> log += n to s }, matcher = { _, _, t ->
                if (t == failAt) throw SourceError("坏了") else if (t == hitAt) listOf(hit("$t")) else emptyList()
            })
            val by = log.groupBy({ it.first }, { it.second })
            assertTrue(by.isNotEmpty())
            for ((n, states) in by) {
                assertEquals(AttemptState.Sent, states.first(), "第 $n 次：$states")
                // 命中之后录音停了，还在路上的请求被取消，不报结束
                assertTrue(states.size in 1..2, "第 $n 次：$states")
                val end = states.getOrNull(1) ?: continue
                assertEquals(when (n) { failAt -> AttemptState.Failed; hitAt -> AttemptState.Hit; else -> AttemptState.Missed }, end, "第 $n 次")
            }
            assertEquals(r is ListenResult.Found, by.values.any { AttemptState.Hit in it })
        }
    }

    @Test fun stoppingClosesTheMicrophone() = runBlocking<Unit> {
        val mic = FakeMic(null, pace = 5)
        val started = CompletableDeferred<Unit>()
        val job = launch { AudioListen.run(mic, { s, _ -> if (s > .5f) started.complete(Unit) }, matcher = { _, _, _ -> emptyList() }) }
        withTimeout(5000) { started.await() }
        val atStop = mic.sent
        job.cancel(); job.join()
        delay(50)
        assertTrue(mic.closed, "停止后麦克风还开着")
        // 马上停：最多再读正在读的那一小段（以前会一直录满 15 秒才关，#44）
        assertTrue(mic.sent - atStop <= 2 * mic.sampleRate / 20, "停止后又录了 ${(mic.sent - atStop) * 1000 / mic.sampleRate} 毫秒")
    }
}
