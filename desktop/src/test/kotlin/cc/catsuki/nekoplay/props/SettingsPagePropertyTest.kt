package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.PluginExtV4
import cc.catsuki.nekoplay.PluginExtV4.SettingSpec
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.set
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #26 桌面歌词设置收进独立子页：插件设置项该出现在哪一页。
 * - 提供桌面歌词样式的插件写在 lyric 的设置（旧写法）归到桌面歌词子页，歌词页不再显示
 * - 桌面歌词子页只显示选中样式所属插件的设置；没提供样式的插件照常显示
 * - 其它分区不受影响
 */
class SettingsPagePropertyTest {
    private val pids = listOf("a", "b", "c", "d")
    private val sections = listOf("lyric", "desklyric", "look", "adv")
    private val spec = Arb.bind(Arb.element(pids), Arb.element(sections), Arb.element("k1", "k2", "k3")) { pid, sec, key ->
        SettingSpec(pid, sec, key, "switch", key, "", null)
    }

    @Test fun everySettingLandsOnExactlyTheRightPage() = runBlocking<Unit> {
        checkAll(3000, Arb.list(spec, 0..12), Arb.set(Arb.element(pids), 0..4), Arb.element(pids + "")) { all, styled, selected0 ->
            val selected = if (selected0 in styled) selected0 else ""
            val pages = sections.associateWith { cc.catsuki.nekoplay.PluginView.settingsOnPage(it, all, styled, selected) }
            val at = "styled=$styled selected=$selected all=$all"
            for (s in all) {
                val on = pages.filterValues { s in it }.keys
                val styleOwner = s.pid in styled
                val expected = when {
                    s.section == "lyric" && styleOwner || s.section == "desklyric" -> if (!styleOwner || s.pid == selected) setOf("desklyric") else emptySet()
                    else -> setOf(s.section)
                }
                assertEquals(expected, on, "$s 出现在 $on\n$at")
            }
            assertTrue(pages.getValue("lyric").none { it.pid in styled }, "提供桌面歌词样式的插件设置留在了歌词页\n$at")
            // 大小写不影响
            assertEquals(pages.getValue("desklyric"), cc.catsuki.nekoplay.PluginView.settingsOnPage("DeskLyric", all, styled, selected))
        }
    }
}
