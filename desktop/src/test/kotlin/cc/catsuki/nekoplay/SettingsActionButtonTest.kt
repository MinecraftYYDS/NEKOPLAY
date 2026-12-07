package cc.catsuki.nekoplay

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** plugins#5：设置页 action 项改成行内按钮，开关浮窗的按钮文字跟着浮窗真实状态走 */
class SettingsActionButtonTest {
    @Test fun buttonTextFollowsTheAction() {
        val open = setOf("card")
        fun b(action: String, button: String = "") = PluginView.actionButton(action, button) { it in open }
        assertEquals("隐藏" to true, b("overlay.toggle:card"))
        assertEquals("显示" to false, b("overlay.toggle:other"))
        assertEquals("显示" to false, b(" overlay.toggle : other "))
        assertEquals("显示" to false, b("overlay.show:card"))
        assertEquals("隐藏" to false, b("overlay.hide:card"))
        // 没写浮窗 id 的、其它动作：执行
        assertEquals("执行" to false, b("overlay.toggle"))
        assertEquals("执行" to false, b("player.next"))
        assertEquals("执行" to false, b("refresh"))
        // 插件自己写的按钮文字优先，实心状态仍按真实状态
        assertEquals("关掉" to true, b("overlay.toggle:card", "关掉"))
        assertEquals("清空缓存" to false, b("clear", " 清空缓存 "))
    }

    @Test fun overlayVisibleReadsTheRealStateWhicheverWayItWasChanged() = runBlocking<Unit> {
        TestEnv.init()
        val s = Plugins.importAll("""
            // @id _action_btn
            // @name _action_btn
            // @type feature
            // @version 1.0.0
            // @api 4
            // @permissions storage, overlay
            nk.registerFeature({ overlays: [{ id: 'card', title: 'card', layout: { type: 'text', text: 'x' } }],
              settings: [{ section: 'desktop', key: 'toggle', type: 'action', title: '正在播放小卡片', action: 'overlay.toggle:card', button: '开关这个很长的按钮文字超过十二个字' }] });
        """.trimIndent())
        Plugins.set(s.id, true)
        try {
            assertEquals(12, PluginExtV4.settingsOf(s).single().button.length, "按钮文字要截到 12 个字")
            PluginExtV4.setOverlayVisible(s.id, "card", false)
            assertFalse(PluginExtV4.overlayVisible(s.id, "card"))
            // 设置页按钮、托盘、插件脚本都走同一个开关
            PluginExtV4.runBuiltinCommand("overlay.toggle:card", s.id)
            assertTrue(PluginExtV4.overlayVisible(s.id, "card"))
            // 用户直接关窗
            PluginExtV4.setOverlayVisible(s.id, "card", false)
            assertFalse(PluginExtV4.overlayVisible(s.id, "card"))
            assertEquals("显示", PluginView.actionButton("overlay.toggle:card", "") { PluginExtV4.overlayVisible(s.id, it) }.first)
        } finally { PluginExtV4.setOverlayVisible(s.id, "card", false); Plugins.delete(s.id) }
    }
}
