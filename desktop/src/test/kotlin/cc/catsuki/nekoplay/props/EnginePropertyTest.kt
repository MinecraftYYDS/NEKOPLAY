package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.Audio
import cc.catsuki.nekoplay.Engine
import cc.catsuki.nekoplay.Fx
import cc.catsuki.nekoplay.Mode
import cc.catsuki.nekoplay.Plat
import cc.catsuki.nekoplay.PlatImpl
import cc.catsuki.nekoplay.Store
import cc.catsuki.nekoplay.TestEnv
import cc.catsuki.nekoplay.Track
import io.kotest.property.Arb
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 播放引擎的状态机属性测试：随机组合用户操作和播放器事件，每一步之后检查引擎和播放器对得上。
 *
 * 覆盖的历史 bug（见 docs/testing/bug-properties.md）：
 * - 0.7.0「无缝播放排错下一首」：取下一首地址途中改了队列 / 模式，回来后排进过期的那首；放最后一首时往队尾加歌，下一首绕回开头
 * - 0.6.7 #1「切歌进度继承」：新歌还没打开时读到上一首残留的播放器进度
 * - 0.6.2「未播放时拖进度后再播放从头开始」
 * - 0.6.8「连续失败无法暂停」：连续 3 首失败要停下，不能一直自动跳
 */
class EnginePropertyTest {
    /** 假播放器：记下正在放哪首、排好的下一首、进度；出声 / 出错 / 播完由测试触发 */
    private class FakeAudio : Audio {
        override var listener: Audio.Listener? = null
        var current: Track? = null
        var next: Track? = null
        var opens = 0
        override var isPlaying = false
        override var idle = true
        override var position = 0L
        override fun open(url: String?, cacheKey: String, startMs: Long, autoplay: Boolean, meta: Track) {
            current = meta; next = null; position = startMs; idle = false; opens++
        }
        override fun play() {}
        override fun pause() {}
        override fun seek(ms: Long) { position = ms }
        override val buffered = 0L
        override fun isCached(key: String) = false
        override fun cacheBytes() = 0L
        override fun clearCache() {}
        override var volume = 1f
        override fun applyFx(fx: Fx) {}
        override fun queueNext(url: String?, cacheKey: String, meta: Track) { next = meta }
        override fun clearNext() { next = null }
        /** 播放器自己接上了排好的下一首（无缝播放） */
        fun advance(): Boolean { val n = next ?: return false; current = n; next = null; position = 0; listener?.onAdvanced(); return true }
    }

    private sealed class Op {
        /** 一批操作在同一帧里发生：中间不让引擎里排队的协程运行（模拟取地址途中用户又点了别的） */
        data object Flush : Op()
        data object QueueNext : Op()
        data object Advance : Op()
        data object Ended : Op()
        data object Next : Op()
        data object Prev : Op()
        data object CycleMode : Op()
        data class PlayAt(val i: Int) : Op()
        data class RemoveAt(val i: Int) : Op()
        data class Enqueue(val k: Int) : Op()
        data class EnqueueNext(val k: Int) : Op()
        data class Seek(val ms: Long) : Op()
        /** 播放器里还留着某个进度时，定时任务来读进度 */
        data class Poll(val stale: Long) : Op()
    }

    private val ops: Arb<Op> = Arb.choice(
        Arb.constant(Op.Flush), Arb.constant(Op.Flush), Arb.constant(Op.Flush), Arb.constant(Op.QueueNext), Arb.constant(Op.QueueNext),
        Arb.constant(Op.Advance), Arb.constant(Op.Ended), Arb.constant(Op.Next), Arb.constant(Op.Prev), Arb.constant(Op.CycleMode),
        Arb.int(0..7).map { Op.PlayAt(it) }, Arb.int(0..7).map { Op.RemoveAt(it) },
        Arb.int(0..9).map { Op.Enqueue(it) }, Arb.int(0..9).map { Op.EnqueueNext(it) },
        Arb.long(0L..200_000L).map { Op.Seek(it) }, Arb.long(0L..200_000L).map { Op.Poll(it) },
    )

    private fun track(id: String) = Track(id, "T$id", "A", "Al", 180_000L, null, src = "file:///nonexistent/$id.mp3")
    private val fake = FakeAudio()
    private lateinit var real: PlatImpl

    @BeforeTest fun setUp() = runBlocking {
        TestEnv.init()
        real = Plat.impl
        Plat.impl = object : PlatImpl by real { override val audio: Audio = fake }
        withContext(Dispatchers.Main) { Store.init(); Engine.init(); Engine.gapless = true }
    }

    @AfterTest fun tearDown() { Plat.impl = real }

    /** 让引擎里已经排队的协程跑完（桌面端 Main 是 Swing 事件队列，来回几趟就排空了） */
    private suspend fun flush() = repeat(4) { withContext(Dispatchers.Main) { } }

    @Test fun playerAlwaysPlaysWhatTheEngineShowsAndQueuesTheRightNextTrack() = runBlocking<Unit> {
        checkAll(1000, Arb.int(2..6), Arb.list(ops, 1..40)) { n, script ->
            var fresh = 0
            var expectPos = 0L
            withContext(Dispatchers.Main) {
                Engine.playList((0 until n).map { track("q$it") }, 0)
                Engine.state.value = Engine.state.value.copy(mode = Mode.LOOP_ALL)
            }
            flush()
            // 两个 Flush 之间的操作放进同一次主线程调度里执行，引擎 launch 的协程要等这一批做完才轮到
            val batches = (script + Op.Flush).fold(mutableListOf(mutableListOf<Op>())) { acc, op ->
                if (op == Op.Flush) acc.add(mutableListOf()) else acc.last().add(op); acc
            }.dropLast(1)
            for (batch in batches) {
                withContext(Dispatchers.Main) { for (op in batch) {
                    val s = Engine.state.value
                    when (op) {
                        Op.QueueNext -> { fake.isPlaying = true; fake.position = 175_000L; Engine.maybeQueueNext(); fake.isPlaying = false; fake.position = expectPos }
                        Op.Advance -> if (fake.advance()) expectPos = 0
                        Op.Ended -> { fake.listener?.onEnded(); expectPos = 0 }
                        Op.Next -> { Engine.next(); expectPos = 0 }
                        Op.Prev -> { Engine.prev(); expectPos = 0 }
                        Op.CycleMode -> Engine.cycleMode()
                        is Op.PlayAt -> if (op.i in s.queue.indices) { Engine.playAt(op.i); expectPos = 0 }
                        is Op.RemoveAt -> Engine.removeAt(op.i)
                        is Op.Enqueue -> Engine.enqueue(if (op.k < 5) track("q${op.k}") else track("n${fresh++}"))
                        is Op.EnqueueNext -> Engine.enqueueNext(if (op.k < 5) track("q${op.k}") else track("n${fresh++}"))
                        is Op.Seek -> { Engine.seek(op.ms); expectPos = op.ms }
                        is Op.Poll -> {
                            // 只在新歌还没打开时制造「播放器里残留着别的进度」
                            val saved = fake.position
                            if (Engine.state.value.loading) fake.position = op.stale
                            Engine.pollPosition()
                            fake.position = saved
                            assertEquals(expectPos, Engine.position.value, "定时任务读到了播放器里残留的进度（#1）\nscript=$script")
                        }
                        Op.Flush -> Unit
                    }
                } }
                flush()
                check(script, expectPos)
            }
        }
    }

    private fun check(script: List<Op>, expectPos: Long) {
        val s = Engine.state.value
        val ctx = "script=$script\nstate: index=${s.index} mode=${s.mode} queue=${s.queue.map { it.id }}" +
            "\nplayer: current=${fake.current?.id} next=${fake.next?.id} queuedIndex=${Engine.queuedNextIndex}"
        assertTrue(s.index in s.queue.indices, "当前序号越界\n$ctx")
        assertEquals(s.current?.id, fake.current?.id, "播放器里放的不是界面上显示的那首\n$ctx")
        val qi = Engine.queuedNextIndex
        if (fake.next == null) assertEquals(-1, qi, "引擎以为排好了下一首，播放器里却没有\n$ctx")
        else {
            assertTrue(qi in s.queue.indices, "排好的下一首序号越界\n$ctx")
            assertEquals(s.queue[qi].id, fake.next?.id, "播放器排的下一首和引擎记的不一致\n$ctx")
            assertFalse(s.mode == Mode.LOOP_ONE, "单曲循环不应排下一首\n$ctx")
            if (s.mode == Mode.LOOP_ALL) assertEquals((s.index + 1) % s.queue.size, qi, "顺序播放时排的不是紧接着的那首\n$ctx")
        }
        assertEquals(expectPos, fake.position, "播放器的进度不是用户最后要的位置\n$ctx")
        assertEquals(expectPos, Engine.position.value, "界面进度不是用户最后要的位置\n$ctx")
    }

    @Test fun threeFailuresInARowStopAutoSkipping() = runBlocking<Unit> {
        // 事件：0 = 播放出错，1 = 开始出声，2 = 用户点下一首
        checkAll(200, Arb.list(Arb.int(0..2), 1..30)) { events ->
            withContext(Dispatchers.Main) {
                Engine.playList((0 until 8).map { track("f$it") }, 0)
                Engine.state.value = Engine.state.value.copy(mode = Mode.LOOP_ALL)
            }
            flush()
            var streak = 0
            var want = true
            for (e in events) {
                val opensBefore = fake.opens
                withContext(Dispatchers.Main) {
                    when (e) {
                        0 -> fake.listener?.onError("decode")
                        1 -> fake.listener?.onPlaying(true)
                        else -> Engine.next()
                    }
                }
                flush()
                when (e) {
                    0 -> if (want) { streak++; if (streak >= 3) want = false }
                    1 -> streak = 0
                    else -> { streak = 0; want = true }
                }
                val skipped = fake.opens > opensBefore
                val ctx = "events=$events streak=$streak"
                assertEquals(want, Engine.state.value.want, "该停没停或不该停却停了\n$ctx")
                if (e == 0) assertEquals(want, skipped, "出错后是否自动跳下一首不对\n$ctx")
            }
        }
    }
}
