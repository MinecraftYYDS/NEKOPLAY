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
