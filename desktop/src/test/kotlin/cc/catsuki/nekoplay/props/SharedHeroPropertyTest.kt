package cc.catsuki.nekoplay.props

import androidx.compose.ui.geometry.Rect
import cc.catsuki.nekoplay.AnimStyle
import cc.catsuki.nekoplay.HeroAnchorEntry
import cc.catsuki.nekoplay.SharedHero
import cc.catsuki.nekoplay.TestEnv
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 跨页封面飞跃的属性测试。
 * - 0.6.8「播放页内切歌时左上角闪出小封面重影」：没有用户点击（capture）时，锚点落位 / 卸载 / 切歌都不能起飞
 */
class SharedHeroPropertyTest {
    private sealed class Op {
        /** 一个封面锚点出现（源卡片或目标大封面） */
        data class Place(val key: String, val target: Boolean, val tag: String, val prio: Int, val x: Int) : Op()
        data class Remove(val nth: Int) : Op()
        /** 用户点击了某个源卡片 / 播放条 */
        data class Capture(val key: String, val tag: String) : Op()
        data class FlyBack(val key: String) : Op()
        data object Finish : Op()
    }

    private val keys = Arb.element("now:t1", "now:t2", "al:9")
    private val tags = Arb.element("", "home", "mini", "bar")
    private val ops: Arb<Op> = Arb.choice(
        Arb.bind(keys, Arb.boolean(), tags, Arb.int(0..2), Arb.int(0..30)) { k, t, tag, p, x -> Op.Place(k, t, tag, p, x) },
        Arb.bind(keys, Arb.boolean(), tags, Arb.int(0..2), Arb.int(0..30)) { k, t, tag, p, x -> Op.Place(k, t, tag, p, x) },
        Arb.int(0..9).map { Op.Remove(it) },
        Arb.bind(keys, tags) { k, tag -> Op.Capture(k, tag) },
        keys.map { Op.FlyBack(it) },
        Arb.element(listOf(Op.Finish)),
    )

    @Test fun flightsStartOnlyFromAnExplicitTapOrClose() = runBlocking<Unit> {
        TestEnv.init()
        val prevStyle = AnimStyle.style
        AnimStyle.style = 0
        try {
            checkAll(2000, Arb.list(ops, 1..40)) { script ->
                SharedHero.resetForTest()
                val live = mutableListOf<Pair<Int, Op.Place>>()
                val rects = HashMap<Int, Rect>()
                // 模型：最近一次有效点击武装的 key 和起飞点；目标大封面落位时消费掉
                var pendingKey: String? = null
                var pendingFrom: Rect? = null
                for ((n, op) in script.withIndex()) {
                    val before = SharedHero.flight
                    var expectFrom: Rect? = null
                    var allowed = false
                    when (op) {
                        is Op.Place -> {
                            val tok = SharedHero.allocToken()
                            // 目标大封面在页面中央、尺寸大；源封面是底部一排小方块，x 决定位置
                            val r = if (op.target) Rect(28f, 165f, 358f, 495f) else Rect(10f + op.x * 50f, 700f, 50f + op.x * 50f, 740f)
                            rects[tok] = r
                            SharedHero.register(HeroAnchorEntry(tok, op.key, "u", "S", true, isTarget = op.target, tag = op.tag, priority = op.prio) { rects[tok] })
                            live += tok to op
                            if (op.target && pendingKey == op.key) { allowed = true; expectFrom = pendingFrom; pendingKey = null; pendingFrom = null }
                            SharedHero.onAnchorFirstPlaced(tok, op.key, "u", "S", true, isTarget = op.target, destRect = r)
                        }
                        is Op.Remove -> live.getOrNull(op.nth)?.let { (tok, _) -> SharedHero.unregister(tok); live.removeAt(op.nth) }
                        is Op.Capture -> {
                            SharedHero.capture(op.key, tag = op.tag)
                            val cands = live.filter { it.second.key == op.key && !it.second.target }
                            val pick = (if (op.tag.isNotEmpty()) cands.lastOrNull { it.second.tag == op.tag } else null) ?: cands.lastOrNull()
                            if (pick != null) { pendingKey = op.key; pendingFrom = rects[pick.first] }
                        }
                        is Op.FlyBack -> { allowed = true; SharedHero.flyBack(op.key) }
                        Op.Finish -> SharedHero.flight?.let { SharedHero.finish(it.seq) }
                    }
                    val after = SharedHero.flight
                    if (after != null && after !== before) {
                        assertTrue(allowed, "第 ${n + 1} 步 $op 没有点击就起飞了：$after\nscript=$script")
                        if (expectFrom != null) assertEquals(expectFrom, after.from, "起飞点不是被点击的那个封面\nscript=$script")
                    }
                }
            }
        } finally {
            SharedHero.resetForTest()
            AnimStyle.style = prevStyle
        }
    }
}
