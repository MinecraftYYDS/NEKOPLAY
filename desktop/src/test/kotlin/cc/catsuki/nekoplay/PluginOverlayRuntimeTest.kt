package cc.catsuki.nekoplay

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Plugin API v4 运行时与桌面宿主测试：layout(ctx)、护栏降级、surface 互斥、跨屏边界、全局快捷键 */
class PluginOverlayRuntimeTest {
    private fun plugin(id: String, perms: String, body: String) = """
        // @id $id
        // @name $id
        // @type feature
        // @version 1.0.0
        // @api 4
        // @permissions $perms
        $body
    """.trimIndent()

    @Test fun dynamicLayoutBuildsCtxAndProducesTree() = runBlocking {
        TestEnv.init()
        PluginOverlayRuntime.clearAll()
        val s = Plugins.importAll(plugin("_rt_dyn", "storage, overlay, player.read", """
            nk.registerFeature({
              overlays: [{
                id: 'qq', surface: 'desklyric', title: '动态歌词测试', defaultSize: [860, 170], minSize: [460, 132],
                layout(ctx) {
                  return {
                    type: 'column',
                    children: [
                      { type: 'text', text: ctx.reason + ':' + ctx.index + '/' + ctx.total + ':' + (ctx.line ? ctx.line.text : ctx.fallback) },
                      { type: 'text', text: ctx.theme.accent + ':' + ctx.settings.scale },
                    ]
                  };
                }
              }],
              settings: [{ section: 'lyric', key: 'scale', type: 'slider', title: '缩放', min: 0.8, max: 1.2, default: 1.0 }],
            });
        """.trimIndent()))
        try {
            val ovs = PluginExtV4.deskLyricOverlays().filter { it.pid == s.id }
            assertEquals(1, ovs.size)
            assertTrue(ovs[0].dynamicLayout)
            assertEquals("desklyric", ovs[0].surface)
            assertTrue(PluginExtV4.standaloneOverlays().none { it.pid == s.id })

            DeskLyric.styleKey = ovs[0].fullKey
            assertEquals(ovs[0].fullKey, DeskLyric.activePluginOverlay()?.fullKey)

            val session = PluginOverlayRuntime.session(ovs[0])
            assertNull(session.state.value.tree)
            assertFalse(session.state.value.fallback)

            val snap = PluginOverlayRuntime.Snapshot(
                widthDp = 860, heightDp = 170, playing = true,
                track = Track("t1", "晴天", "周杰伦", "叶惠美", 260_000L, null),
                lines = listOf(LyricLine(0L, "故事的小黄花", "Little yellow flower"), LyricLine(4000L, "从出生那年就飘着", null)),
                index = 0, posMs = 1200L, theme = PluginOverlayRuntime.ThemeInfo(true, "#31C27C"),
            )
            session.evaluate("init", snap)
            val st = session.state.value
            assertFalse(st.fallback)
            assertNotNull(st.tree)
            val kids = st.tree.getJSONArray("children")
            assertEquals("init:0/2:故事的小黄花", kids.getJSONObject(0).getString("text"))
            assertEquals("#31C27C:1", kids.getJSONObject(1).getString("text"))
        } finally {
            DeskLyric.styleKey = ""
            PluginOverlayRuntime.clearAll()
            Plugins.delete(s.id)
        }
    }

    @Test fun validateTreeLimitsAndThreeStrikeFallback() = runBlocking {
        TestEnv.init()
        PluginOverlayRuntime.clearAll()
        // 超过 500 字文本不合法
        assertNotNull(PluginOverlayRuntime.validateTree(JSONObject().put("type", "text").put("text", "a".repeat(501))))
        // 超过深度 8 不合法
        var deep = JSONObject().put("type", "text").put("text", "leaf")
        repeat(8) { deep = JSONObject().put("type", "column").put("children", JSONArray().put(deep)) }
        assertNotNull(PluginOverlayRuntime.validateTree(deep))

        // 连续 3 次返回不合法树：前 2 次保留上一帧，第 3 次降级，换歌重试恢复
        val s = Plugins.importAll(plugin("_rt_fail", "storage, overlay", """
            let mode = 'ok';
            nk.registerFeature({
              overlays: [{
                id: 'f', title: 'fail test',
                layout(ctx) {
                  if (mode === 'bad') return { type: 'text', text: 'x'.repeat(600) };
                  return { type: 'text', text: 'good:' + ctx.reason };
                }
              }],
              setMode(m) { mode = m; return mode; }
            });
        """.trimIndent()))
        try {
            val spec = PluginExtV4.overlaysOf(s).first()
            val session = PluginOverlayRuntime.session(spec)
            val snap = PluginOverlayRuntime.Snapshot()
            session.evaluate("init", snap)
            assertEquals("good:init", session.state.value.tree?.getString("text"))

            s.call("setMode", "bad")
            session.evaluate("line", snap)
            assertFalse(session.state.value.fallback)
            assertEquals("good:init", session.state.value.tree?.getString("text")) // 第 1 次保留上一帧
            session.evaluate("line", snap)
            assertFalse(session.state.value.fallback)
            assertEquals("good:init", session.state.value.tree?.getString("text")) // 第 2 次保留上一帧
            session.evaluate("line", snap)
            assertTrue(session.state.value.fallback) // 第 3 次降级
            assertNull(session.state.value.tree)

            // 恢复正常后，换歌触发重试可恢复
            s.call("setMode", "ok")
            session.evaluate("track", snap)
            assertFalse(session.state.value.fallback)
            assertEquals("good:track", session.state.value.tree?.getString("text"))
        } finally {
            PluginOverlayRuntime.clearAll()
            Plugins.delete(s.id)
        }
    }

    @Test fun visibleOverlayBoundsProtectsOffscreenAndSnaps() {
        val screen = Rectangle(0, 0, 1920, 1080)
        val offRight = visibleOverlayBounds(Rectangle(5000, 200, 600, 140), screen, snap = false)
        assertTrue(offRight.x <= 1920 - 40)
        val nearLeft = visibleOverlayBounds(Rectangle(8, 200, 600, 140), screen, snap = true)
        assertEquals(0, nearLeft.x)
    }

    @Test fun hotkeysParsePermissionGateAndConflictDetection() = runBlocking {
        TestEnv.init()
        val c = PluginHotkeys.parse("Ctrl+Alt+D")
        assertNotNull(c)
        assertEquals(PluginHotkeys.MOD_CTRL or PluginHotkeys.MOD_ALT, c.modifiers)
        assertEquals('D'.code, c.vk)
        assertNull(PluginHotkeys.parse("D")) // 缺少修饰键

        val noPerm = Plugins.importAll(plugin("_hk_no", "storage", """
            nk.registerFeature({ commands: [{ id: 'a', title: 'A', defaultHotkey: 'Ctrl+Alt+D', action: 'player.toggle' }] });
        """.trimIndent()))
        val p1 = Plugins.importAll(plugin("_hk_1", "storage, hotkeys", """
            nk.registerFeature({ commands: [{ id: 'a', title: 'A', defaultHotkey: 'Ctrl+Alt+D', action: 'player.toggle' }] });
        """.trimIndent()))
        val p2 = Plugins.importAll(plugin("_hk_2", "storage, hotkeys", """
            nk.registerFeature({ commands: [{ id: 'b', title: 'B', defaultHotkey: 'Ctrl+Alt+D', action: 'player.next' }] });
        """.trimIndent()))
        try {
            val (bindings, errs) = PluginHotkeys.activeBindings()
            assertTrue(bindings.none { it.pid == noPerm.id })
            assertEquals(1, bindings.count { it.chord.normalized == "Ctrl+Alt+D" })
            assertTrue(errs.keys.any { it.startsWith("_hk_") })
            assertEquals(PluginHotkeys.ST_CONFLICT, errs["${p2.id}:b"])
            // 详情页的状态：没权限、平台不支持（测试环境没有热键线程）
            assertEquals(PluginHotkeys.ST_NO_PERM, PluginHotkeys.statusOf(noPerm, PluginExtV4.commandsOf(noPerm).first()))
            val prevAvail = PluginHotkeys.available
            PluginHotkeys.available = false
            assertEquals(PluginHotkeys.ST_UNSUPPORTED, PluginHotkeys.statusOf(p1, PluginExtV4.commandsOf(p1).first()))
            PluginHotkeys.available = true
            PluginHotkeys.statuses = mapOf("${p1.id}:a" to PluginHotkeys.ST_OK)
            assertEquals(PluginHotkeys.ST_OK, PluginHotkeys.statusOf(p1, PluginExtV4.commandsOf(p1).first()))
            PluginHotkeys.available = prevAvail; PluginHotkeys.statuses = emptyMap()
        } finally {
            Plugins.delete(noPerm.id); Plugins.delete(p1.id); Plugins.delete(p2.id)
        }
    }

    @Test fun firstEvaluationReportsInitEvenWhenOtherTriggersFollow() = runBlocking {
        TestEnv.init()
        PluginOverlayRuntime.clearAll()
        val s = Plugins.importAll(plugin("_rt_init", "storage, overlay, player.read", """
            nk.registerFeature({ overlays: [{ id: 'i', title: 'i', layout(ctx) {
              // 记下脚本第一次收到的原因：测试读到的是最新结果，后面的求值可能已经跑完
              if (!globalThis.firstReason) globalThis.firstReason = ctx.reason;
              return { type: 'text', text: globalThis.firstReason + '|' + ctx.reason };
            } }] });
        """.trimIndent()))
        try {
            val session = PluginOverlayRuntime.session(PluginExtV4.overlaysOf(s).first())
            val snap = PluginOverlayRuntime.Snapshot()
            suspend fun next(after: Long): String {
                kotlinx.coroutines.withTimeout(3000) { session.state.first { it.rev > after && it.tree != null } }
                return session.state.value.tree!!.getString("text")
            }
            // 宿主首次组合时这几个时机同一帧一起触发
            for (r in listOf("init", "track", "line", "settings", "play", "theme")) session.trigger(r, snap)
            assertEquals("init", next(0).substringBefore('|'), "脚本第一次收到的不是 init")
            // 等前面这一批都算完，再单独触发一次
            var last = -1L
            while (session.state.value.rev != last) { last = session.state.value.rev; delay(150) }
            session.trigger("theme", snap)
            val t = next(last)
            assertEquals("theme", t.substringAfter('|'))
            assertEquals("init", t.substringBefore('|'), "脚本里记的第一次原因没保留下来")
        } finally {
            PluginOverlayRuntime.clearAll()
            Plugins.delete(s.id)
        }
    }

    @Test fun rapidTriggersDoNotFallback() = runBlocking {
        TestEnv.init()
        PluginOverlayRuntime.clearAll()
        val s = Plugins.importAll(plugin("_rt_race", "storage, overlay, player.read", """
            nk.registerFeature({ overlays: [{ id: 'r', surface: 'desklyric', title: 'r',
              layout(ctx) { let x = 0; for (let i = 0; i < 600000; i++) x += i; return { type: 'text', text: ctx.reason + x }; } }] });
        """.trimIndent()))
        try {
            val session = PluginOverlayRuntime.session(PluginExtV4.overlaysOf(s).first())
            val snap = PluginOverlayRuntime.Snapshot()
            val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
            val col = launch { session.state.collect { if (it.fallback) seen += "" + session.lastError } }
            for (r in listOf("init", "track", "line", "settings", "play", "theme")) session.trigger(r, snap)
            delay(300)
            repeat(30) { session.trigger("line", snap); delay(5) }
            delay(300)
            col.cancel()
            assertTrue(seen.isEmpty(), "seen=$seen")
        } finally {
            PluginOverlayRuntime.clearAll()
            Plugins.delete(s.id)
        }
    }
}
