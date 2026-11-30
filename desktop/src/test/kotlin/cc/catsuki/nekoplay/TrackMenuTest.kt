package cc.catsuki.nekoplay

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** 曲目菜单的插件扩展：before / after 定位、sources 过滤、menu.hide 隐藏内置项 */
class TrackMenuTest {
    private val script = """
        // @id _test_menu
        // @name Test Menu
        // @type feature
        // @feature _menu
        // @version 1.0.0
        // @api 3
        nk.registerFeature({
          manifest() { return { type: 'feature', feature: '_menu' }; },
          actions: [
            { id: 'a1', title: 'A1', after: 'comments' },
            { id: 'a2', title: 'A2', after: 'comments' },
            { id: 'b1', title: 'B1', before: 'next' },
            { id: 'tail', title: 'TAIL' },
            { id: 'lost', title: 'LOST', after: 'nope' },
            { id: 'onlyLocal', title: 'LOCAL', sources: ['local'] },
          ],
          menu: { hide: ['similar', 'notABuiltin'] },
          async onAction() { return {}; },
        });
    """.trimIndent()

    private fun item(label: String) = SheetItem(label) {}

    @Test fun pluginActionsArePlacedFilteredAndCanHideBuiltins() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll(script)
        try {
            s.start() // 跑一次才会记住 contrib
            val online = Track("123", "t", "a", "", 0, null)
            val builtin = listOf("next", "comments", "wiki", "similar").map { it to item(it) }
            val labels = withPluginMenu(Nav(), online, builtin).map { it.label }
            assertEquals(listOf("B1", "next", "comments", "A1", "A2", "wiki", "TAIL", "LOST"), labels)

            val local = Track("local:1", "t", "a", "", 0, null, src = "file:///x.mp3")
            val localLabels = withPluginMenu(Nav(), local, listOf("next" to item("next"))).map { it.label }
            assertEquals(listOf("B1", "next", "A1", "A2", "TAIL", "LOST", "LOCAL"), localLabels)

            assertEquals(setOf("similar"), PluginBridge.menuHiddenOf(s))
        } finally { Plugins.delete(s.id) }
    }
}
