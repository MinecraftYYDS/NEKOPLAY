package cc.catsuki.nekoplay

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Plugin API v4：通用声明式浮窗、设置分区挂载、托盘、命令、布局 Token、60fps 数据绑定与旧版清理 */
class PluginApiV4Test {
    private fun plugin(id: String, perms: String, body: String, api: Int = 4) = """
        // @id $id
        // @name $id
        // @type feature
        // @version 1.0.0
        // @api $api
        // @permissions $perms
        $body
    """.trimIndent()

    @Test fun v4ContributionsAndOverlayLifecycle() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll(plugin("_v4_qq", "storage, overlay, tray, layout, player.read, player.control", """
            nk.registerFeature({
              overlays: [{
                id: 'qq', title: '类 QQ 歌词', defaultSize: [860, 170], minSize: [460, 132], resizable: true,
                layout: { type: 'column', children: [
                  { type: 'lyricLine', bind: '${'$'}lyric.slot(even)', align: 'start' },
                  { type: 'lyricLine', bind: '${'$'}lyric.slot(odd)', align: 'end' },
                ]}
              }],
              settings: [
                { section: 'lyric', key: 'showTr', type: 'switch', title: '显示译文', default: true },
                { section: 'lyric', key: 'scale', type: 'slider', title: '字号缩放', min: 0.8, max: 1.2, step: 0.05, default: 1.0 },
              ],
              tray: [{ id: 'toggle_qq', title: '开关类 QQ 歌词', action: 'overlay.toggle:qq' }],
              commands: [{ id: 'lock_qq', title: '锁定歌词', defaultHotkey: 'Ctrl+Alt+L', action: 'overlay.toggleLock:qq' }],
              layoutTokens: { 'player.lyrics.topMinDp': 64 },
              probe() {
                nk.overlay.show('qq');
                nk.overlay.lock('qq', true);
                return { api: nk.host.api, hasOv: nk.host.has('overlay.window'), st: nk.overlay.state('qq') };
              }
            });
        """.trimIndent()))
        try {
            val ovs = PluginExtV4.overlaysOf(s)
            assertEquals(1, ovs.size)
            assertEquals("qq", ovs[0].id)
            assertEquals(860, ovs[0].defaultWidth)
            assertEquals(132, ovs[0].minHeight)

            val sets = PluginExtV4.settings("lyric").filter { it.pid == s.id }
            assertEquals(2, sets.size)
            assertEquals("showTr", sets[0].key)

            assertEquals(1, PluginExtV4.trayItems().count { it.pid == s.id })
            assertEquals(1, PluginExtV4.commands().count { it.pid == s.id })
            assertEquals(64f, PluginExtV4.layoutTokenFloat("player.lyrics.topMinDp", 90f))

            val res = s.call("probe") as JSONObject
            assertEquals(4, res.getInt("api"))
            assertTrue(res.getBoolean("hasOv"))
            val st = res.getJSONObject("st")
            assertTrue(st.getBoolean("visible"))
            assertTrue(st.getBoolean("locked"))

            PluginExtV4.writeStore(s.id, "showTr", false)
            assertFalse(PluginExtV4.readStoreBool(s.id, "showTr", true))
            assertTrue(PluginExtV4.runBuiltinCommand("overlay.hide:qq", s.id))
            assertFalse(PluginExtV4.overlayState(ovs[0]).visible)
        } finally {
            Plugins.delete(s.id)
            PluginExtV4.purgeOrphanPrefs()
        }
    }

    @Test fun lyricParitySlotsAndBindings() {
        // 偶数句(0)固定在 even 槽，odd 槽预载下一句(1)
        assertEquals(0, PluginBindings.lyricSlotIndex(0, 4, 0))
        assertEquals(1, PluginBindings.lyricSlotIndex(0, 4, 1))
        // 奇数句(1)固定在 odd 槽，even 槽预载下一句(2)
        assertEquals(2, PluginBindings.lyricSlotIndex(1, 4, 0))
        assertEquals(1, PluginBindings.lyricSlotIndex(1, 4, 1))
        // 末句(3)在 odd 槽，even 槽清空为 null
        assertNull(PluginBindings.lyricSlotIndex(3, 4, 0))
        assertEquals(3, PluginBindings.lyricSlotIndex(3, 4, 1))

        val ctx = PluginBindings.Ctx(
            pid = "_bind", hovered = true, locked = false, playing = true, hasTranslation = true,
            track = Track("1", "夜曲", "周杰伦", "十一月的萧邦", 200_000L, null),
            lyricCurrent = "为你弹奏萧邦的夜曲",
        )
        assertTrue(PluginBindings.evalBool("\$window.hovered && !\$window.locked", ctx))
        assertFalse(PluginBindings.evalBool("\$window.locked || !\$player.playing", ctx))
        assertEquals("夜曲 - 周杰伦", PluginBindings.evalText("{{\$track.title}} - {{\$track.artist}}", ctx))
    }

    @Test fun legacyApiV1NoLongerGetsImplicitLanPermission() {
        TestEnv.init()
        val v1 = """
            // @id _legacy_v1
            // @name legacy
            // @version 1.0.0
            nk.register({ search() { return []; } });
        """.trimIndent()
        val inspect = PluginPerms.inspect(v1)
        assertTrue("network" in inspect.declared)
        assertFalse("lan" in inspect.declared, "v1 legacy scripts must not receive implicit lan permission")
    }
    @Test fun hostDoesNotAdvertiseUnwiredCapabilities() {
        // nk.host.has(x) 返回 true 必须真实生效：未接上的 ui.slots 不对外声明，已接上的能力正常声明
        assertFalse("ui.slots" in PluginBridge.FEATURES)
        assertTrue("commands" in PluginBridge.FEATURES)
        assertTrue("overlay.surface" in PluginBridge.FEATURES)
        assertTrue("overlay.layoutFn" in PluginBridge.FEATURES)
        assertTrue(PluginPerms.ALL.any { it.id == "hotkeys" })
        assertTrue("overlay.window" in PluginBridge.FEATURES)
        assertTrue(listOf("view.style", "view.fit", "view.sweep", "view.toolbarColor", "settings.color").all { it in PluginBridge.FEATURES })
    }

    @Test fun onlyApiV1IsMarkedLegacy() {
        TestEnv.init()
        val dir = kotlin.io.path.createTempDirectory("nk_legacy").toFile()
        fun src(api: Int) = JsSource(java.io.File(dir, "p$api.js").apply {
            writeText("// @id _legacy_$api\n// @name p$api\n// @type feature\n// @api $api\n// @permissions storage\nnk.registerFeature({});")
        })
        try {
            assertTrue(src(1).legacyApi)
            assertFalse(src(2).legacyApi)
            assertFalse(src(4).legacyApi)
        } finally {
            dir.deleteRecursively()
        }
    }
}
