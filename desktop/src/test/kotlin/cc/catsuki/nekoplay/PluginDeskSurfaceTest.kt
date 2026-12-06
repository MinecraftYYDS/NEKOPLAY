package cc.catsuki.nekoplay

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** desklyric 样式的浮窗操作落到共用的桌面歌词窗口（规范 5.1），降级错误留给详情页（5.2） */
class PluginDeskSurfaceTest {
    private fun plugin(id: String, body: String) = """
        // @id $id
        // @name $id
        // @type feature
        // @version 1.2.3
        // @api 4
        // @permissions storage, overlay
        $body
    """.trimIndent()

    @Test fun overlayOpsOnDeskLyricStyleDriveTheSharedWindow() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll(plugin("_desk_route", """
            nk.registerFeature({ overlays: [
              { id: 'd', surface: 'desklyric', title: 'D', layout(ctx) { return { type: 'text', text: 'x' }; } },
              { id: 'w', title: 'W', layout: { type: 'text', text: 'w' } },
            ] });
        """.trimIndent()))
        val prevSurface = PluginExtV4.deskSurface
        val saved = listOf(DeskLyric.on, DeskLyric.locked, DeskLyric.styleKey)
        PluginExtV4.deskSurface = DeskLyric.pluginSurface
        try {
            DeskLyric.on = false; DeskLyric.locked = false; DeskLyric.styleKey = ""
            val key = "${s.id}:d"
            // 没选中这个样式时，锁定 / 回正不动窗口
            PluginExtV4.runBuiltinCommand("overlay.lock:d", s.id)
            assertFalse(DeskLyric.locked)
            // 开关：选中这个样式并打开桌面歌词
            PluginExtV4.runBuiltinCommand("overlay.toggle:d", s.id)
            assertTrue(DeskLyric.on)
            assertEquals(key, DeskLyric.styleKey)
            val st = JSONObject(assertNotNull(PluginExtV4.handleOverlayOp(s.id, "state", "d", null)))
            assertTrue(st.getBoolean("visible"))
            assertEquals("desklyric", st.getString("surface"))
            PluginExtV4.runBuiltinCommand("overlay.lock:d", s.id)
            assertTrue(DeskLyric.locked)
            PluginExtV4.runBuiltinCommand("overlay.unlock:d", s.id)
            assertFalse(DeskLyric.locked)
            PluginExtV4.runBuiltinCommand("overlay.toggle:d", s.id)
            assertFalse(DeskLyric.on)
            // 经典样式开着时，插件关自己的样式不影响经典样式
            DeskLyric.styleKey = ""; DeskLyric.on = true
            PluginExtV4.runBuiltinCommand("overlay.hide:d", s.id)
            assertTrue(DeskLyric.on)
            assertEquals("", DeskLyric.styleKey)
            // 普通浮窗照旧按自己的状态开关
            PluginExtV4.runBuiltinCommand("overlay.show:w", s.id)
            assertTrue(PluginExtV4.overlayState(PluginExtV4.overlaysOf(s).first { it.id == "w" }).visible)
            assertEquals("", DeskLyric.styleKey)
        } finally {
            DeskLyric.on = saved[0] as Boolean; DeskLyric.locked = saved[1] as Boolean; DeskLyric.styleKey = saved[2] as String
            DeskLyric.save()
            PluginExtV4.deskSurface = prevSurface
            PluginExtV4.setOverlayVisible(s.id, "w", false)
            Plugins.delete(s.id)
        }
    }

    @Test fun disabledStyleFallsBackAndStaysClassic() = runBlocking {
        TestEnv.init()
        val src = """
            nk.registerFeature({ overlays: [{ id: 'd', surface: 'desklyric', title: 'D', layout(ctx) { return { type: 'text', text: 'x' }; } }] });
        """.trimIndent()
        val s = Plugins.importAll(plugin("_desk_off", src))
        val other = Plugins.importAll(plugin("_desk_other", src))
        val prevSurface = PluginExtV4.deskSurface
        val saved = DeskLyric.styleKey
        PluginExtV4.deskSurface = DeskLyric.pluginSurface
        val key = "${s.id}:d"
        try {
            // 停用：回落经典样式，重新启用也不自动切回
            DeskLyric.styleKey = key
            Plugins.set(other.id, false)
            assertEquals(key, DeskLyric.styleKey, "停用别的插件不影响")
            Plugins.set(s.id, false)
            assertEquals("", DeskLyric.styleKey)
            Plugins.set(s.id, true)
            assertEquals("", DeskLyric.styleKey)
            assertNull(DeskLyric.activePluginOverlay())
            // 收回 overlay 权限
            DeskLyric.styleKey = key
            PluginPerms.set(s.id, "storage", false)
            assertEquals(key, DeskLyric.styleKey, "收回别的权限不影响")
            PluginPerms.set(s.id, "overlay", false)
            assertEquals("", DeskLyric.styleKey)
            PluginPerms.set(s.id, "overlay", true)
            // 更新：新版本还有这个样式就保留，没有了就回落
            DeskLyric.styleKey = key
            Plugins.importAll(plugin("_desk_off", src))
            assertEquals(key, DeskLyric.styleKey)
            Plugins.importAll(plugin("_desk_off", src.replace("id: 'd'", "id: 'e'")))
            assertEquals("", DeskLyric.styleKey)
            // 卸载
            DeskLyric.styleKey = "${s.id}:e"
            Plugins.delete(s.id)
            assertEquals("", DeskLyric.styleKey)
        } finally {
            DeskLyric.styleKey = saved; DeskLyric.save()
            PluginExtV4.deskSurface = prevSurface
            Plugins.delete(s.id); Plugins.delete(other.id)
        }
    }

    @Test fun layoutCtxHidesPlaybackWithoutPlayerRead() = runBlocking {
        TestEnv.init()
        val src = """
            nk.registerFeature({ overlays: [{ id: 'c', title: 'C', layout(ctx) { return { type: 'text', text: 'x' }; } }] });
        """.trimIndent()
        val blind = Plugins.importAll(plugin("_ctx_blind", src))
        val reader = Plugins.importAll(plugin("_ctx_reader", src).replace("storage, overlay", "storage, overlay, player.read"))
        try {
            val snap = PluginOverlayRuntime.Snapshot(
                playing = true, track = Track("t1", "晴天", "周杰伦", "叶惠美", 260_000L, null),
                lines = listOf(LyricLine(0L, "故事的小黄花", "tr"), LyricLine(4000L, "从出生那年就飘着", null)), index = 1, posMs = 4500L,
            )
            val b = PluginOverlayRuntime.buildCtx(PluginExtV4.overlaysOf(blind).first(), "init", snap)
            assertTrue(b.isNull("track"))
            assertTrue(b.isNull("line"))
            assertEquals(-1, b.getInt("index"))
            assertEquals(0, b.getInt("total"))
            assertFalse(b.getBoolean("playing"))
            assertFalse("晴天" in b.toString(), "没有 player.read 不能拿到歌名")
            val r = PluginOverlayRuntime.buildCtx(PluginExtV4.overlaysOf(reader).first(), "init", snap)
            assertEquals("晴天", r.getJSONObject("track").getString("title"))
            assertEquals(1, r.getInt("index"))
            assertEquals("从出生那年就飘着", r.getJSONObject("line").getString("text"))
        } finally {
            Plugins.delete(blind.id); Plugins.delete(reader.id)
        }
    }

    @Test fun asyncLayoutFallsBackWithAClearMessage() = runBlocking {
        TestEnv.init()
        PluginOverlayRuntime.clearAll()
        val s = Plugins.importAll(plugin("_desk_async", """
            nk.registerFeature({ overlays: [{ id: 'a', title: 'A', async layout(ctx) { return { type: 'text', text: 'x' }; } }] });
        """.trimIndent()))
        try {
            val spec = PluginExtV4.overlaysOf(s).first()
            assertTrue(spec.dynamicLayout)
            PluginOverlayRuntime.session(spec).evaluate("init", PluginOverlayRuntime.Snapshot())
            assertTrue(PluginOverlayRuntime.session(spec).state.value.fallback, "async 要直接降级，不能悄悄当成空树")
            val err = assertNotNull(PluginOverlayRuntime.fallbackErrors.value[spec.fullKey])
            assertTrue("async" in err.message, err.message)
        } finally {
            PluginOverlayRuntime.clearAll()
            Plugins.delete(s.id)
        }
    }

    @Test fun fallbackErrorOutlivesTheSessionAndClearsOnRecovery() = runBlocking {
        TestEnv.init()
        PluginOverlayRuntime.clearAll()
        val s = Plugins.importAll(plugin("_desk_err", """
            let bad = true;
            nk.registerFeature({
              overlays: [{ id: 'e', surface: 'desklyric', title: 'E', layout(ctx) { if (bad) throw new Error('boom'); return { type: 'text', text: 'ok' }; } }],
              heal() { bad = false; return true; },
            });
        """.trimIndent()))
        try {
            val spec = PluginExtV4.overlaysOf(s).first()
            val snap = PluginOverlayRuntime.Snapshot()
            PluginOverlayRuntime.session(spec).evaluate("init", snap)
            assertTrue(PluginOverlayRuntime.session(spec).state.value.fallback)
            // 桌面歌词宿主降级后会释放会话，错误要留下来给详情页
            PluginOverlayRuntime.release(spec.fullKey)
            val err = assertNotNull(PluginOverlayRuntime.fallbackErrors.value[spec.fullKey])
            assertEquals("1.2.3", err.version)
            assertTrue("boom" in err.message, err.message)
            // 同一个浮窗再次算出合法节点树后清掉
            s.call("heal")
            PluginOverlayRuntime.session(spec).evaluate("track", snap)
            assertFalse(PluginOverlayRuntime.session(spec).state.value.fallback)
            assertNull(PluginOverlayRuntime.fallbackErrors.value[spec.fullKey])
        } finally {
            PluginOverlayRuntime.clearAll()
            Plugins.delete(s.id)
        }
    }
}
