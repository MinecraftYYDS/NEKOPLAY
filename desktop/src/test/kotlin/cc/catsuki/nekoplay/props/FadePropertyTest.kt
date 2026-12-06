package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.Audio
import cc.catsuki.nekoplay.EngineFade
import cc.catsuki.nekoplay.Fx
import cc.catsuki.nekoplay.TestEnv
import cc.catsuki.nekoplay.Track
import cc.catsuki.nekoplay.Vol
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 淡入淡出的属性测试：出声期间音量每一步的变化不超过一个渐变步长，不会「啪」地跳一下。
 * - 0.7.0「淡出音量跳变」：淡入途中按暂停，先跳回满音量再降
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FadePropertyTest {
    /** 假播放器：记下出声期间每次改音量的跳变幅度 */
    private class FakeAudio : Audio {
        override var listener: Audio.Listener? = null
        var playing = false
        var worstJump = 0f
        var worstAt = ""
        override var volume = 1f
            set(v) { if (playing && abs(v - field) > worstJump) { worstJump = abs(v - field); worstAt = "$field -> $v" }; field = v }
        override fun open(url: String?, cacheKey: String, startMs: Long, autoplay: Boolean, meta: Track) {}
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun seek(ms: Long) {}
        override val isPlaying get() = playing
        override val idle = false
        override val position = 0L
        override val buffered = 0L
        override fun isCached(key: String) = false
        override fun cacheBytes() = 0L
        override fun clearCache() {}
        override fun applyFx(fx: Fx) {}
    }

    private sealed class Op {
        /** 用户点播放 / 暂停（和 Engine.toggle 一样：在放就淡出，停着就淡入） */
        data object Toggle : Op()
        /** 切歌：先停掉上一首，再准备新歌；autoplay 时新歌打开后开始出声并淡入 */
        data class Load(val autoplay: Boolean) : Op()
        /** 加载中点暂停：立刻停 */
        data object CancelNow : Op()
        data class Wait(val ms: Long) : Op()
    }

    private val ops = Arb.choice(
        Arb.constant(Op.Toggle), Arb.constant(Op.CancelNow), Arb.boolean().map { Op.Load(it) }, Arb.long(1L..900L).map { Op.Wait(it) },
        Arb.long(1L..120L).map { Op.Wait(it) },
    )

    @Test fun audibleVolumeOnlyMovesInRampSteps() = runBlocking<Unit> {
        TestEnv.init()
        val cases = Arb.bind(Arb.int(100..3000), Arb.int(5..100).map { it / 100f }, Arb.list(ops, 1..30)) { fade, vol, script -> Triple(fade, vol, script) }
        checkAll(400, cases) { (fadeMs, vol, script) ->
            Vol.v = vol
            val audio = FakeAudio().apply { volume = vol }
            val scope = TestScope()
            val fade = EngineFade(scope) { audio }
            fade.fadeMs = fadeMs
            for (op in script) {
                when (op) {
                    Op.Toggle -> if (audio.playing) fade.fadePause() else fade.fadePlay()
                    is Op.Load -> {
                        audio.pause(); fade.prepareLoad(op.autoplay)
                        if (op.autoplay) { audio.play(); fade.startRampIn() }
                    }
                    Op.CancelNow -> { audio.pause(); fade.cancelImmediate() }
                    is Op.Wait -> scope.advanceTimeBy(op.ms)
                }
                scope.runCurrent()
            }
            scope.advanceTimeBy(10_000); scope.runCurrent()
            // 渐变每 16ms 一步、步数向下取整；从半路开始淡出时步数更少，一步最多约「总音量 × 32ms / 渐变时长」
            val step = vol * 32f / fadeMs + 1e-4f
            assertTrue(audio.worstJump <= step, "出声时音量跳变 ${audio.worstJump}（${audio.worstAt}），一步最多 $step\nfade=$fadeMs vol=$vol script=$script")
            assertTrue(audio.playing || audio.volume == vol, "停下后音量没有复原：${audio.volume}，应为 $vol\nscript=$script")
        }
    }
}
