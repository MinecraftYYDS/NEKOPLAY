package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.PluginExtV4
import cc.catsuki.nekoplay.PluginOverlayRuntime
import cc.catsuki.nekoplay.Plugins
import cc.catsuki.nekoplay.TestEnv
import cc.catsuki.nekoplay.importAll
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 画面插件 layout(ctx) 会话在任意触发节奏下的性质。
 * - 8046b7a「连续触发时被取消的求值算成脚本异常，三次后降级」：取消不能记成失败
 * - 14cc228「首次显示各时机同一帧触发、互相取消，插件拿到的 ctx.reason 是 theme」：第一次成功之前一律按 init
 */
class OverlaySessionPropertyTest {
    private val reasons = Arb.element("init", "track", "line", "settings", "play", "theme")
    /** 一串触发：原因 + 触发前等待的毫秒数（0 表示同一帧） */
    private val bursts = Arb.list(Arb.bind(reasons, Arb.int(0..12)) { r, d -> r to d }, 1..14)

    @Test fun anyTriggerRhythmSettlesOnTheLastReasonWithoutFallingBack() = runBlocking<Unit> {
        TestEnv.init()
        PluginOverlayRuntime.clearAll()
        val prevTimeout = PluginOverlayRuntime.timeoutMs
        PluginOverlayRuntime.timeoutMs = 2000L
        val s = Plugins.importAll("""
            // @id _prop_session
            // @name _prop_session
            // @type feature
            // @version 1.0.0
            // @api 4
            // @permissions storage, overlay, player.read
            nk.registerFeature({ overlays: [{ id: 's', title: 's',
              layout(ctx) { let x = 0; for (let i = 0; i < 40000; i++) x += i; return { type: 'text', text: ctx.reason }; } }] });
        """.trimIndent())
        try {
            checkAll(25, bursts) { script ->
                PluginOverlayRuntime.clearAll()
                val session = PluginOverlayRuntime.session(PluginExtV4.overlaysOf(s).first())
                val snap = PluginOverlayRuntime.Snapshot()
                val trees = Collections.synchronizedList(mutableListOf<String>())
                val falls = Collections.synchronizedList(mutableListOf<String>())
                val col = launch {
                    session.state.collect { st ->
                        if (st.fallback) falls += "${session.lastError}"
                        st.tree?.optString("text")?.let { trees += it }
                    }
                }
                for ((r, d) in script) { if (d > 0) delay(d.toLong()); session.trigger(r, snap) }
                // 等到不再有新结果
                var last = -1L
                while (session.state.value.rev != last) { last = session.state.value.rev; delay(150) }
                col.cancel()
                val at = "script=$script trees=$trees"
                assertTrue(falls.isEmpty(), "连续触发导致降级：$falls\n$at")
                assertTrue(trees.isNotEmpty(), "一次结果都没有\n$at")
                assertEquals("init", trees.first(), "第一次交给插件的不是 init\n$at")
                val final = session.state.value.tree?.optString("text")
                // 最后一次触发总会被求值：结果是它的原因；它发生在第一次成功之前时按 init 报
                assertTrue(final == script.last().first || final == "init", "最后停在 $final，最后一次触发是 ${script.last().first}\n$at")
            }
        } finally {
            PluginOverlayRuntime.timeoutMs = prevTimeout
            PluginOverlayRuntime.clearAll()
            Plugins.delete(s.id)
        }
    }
}
