package cc.catsuki.nekoplay

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 画面插件扩展（docs/plugin-api-v4.md 第 5 节）的纯逻辑：颜色、lyricLine 别名、扫色、间奏、同组字号、设置项 */
class PluginViewTest {
    private val lines = listOf(
        LyricLine(1_000, "第一句", "one"),
        LyricLine(3_000, "第二句", null, listOf(Word(3_000, 500, "第二"), Word(3_500, 500, "句"))),
        LyricLine(9_000, "", null),
        LyricLine(12_000, "第四句", null),
    )

    @Test fun colorsAreRrggbbaa() {
        assertEquals(0xFF112233L, PluginView.parseRgba("#112233"))
        assertEquals(0x80112233L, PluginView.parseRgba("#11223380"))
        assertNull(PluginView.parseRgba("#12345"))
        assertNull(PluginView.parseRgba("#GG2233"))
        assertTrue(PluginView.isColor("\$accent"))
        assertFalse(PluginView.isColor("\$nope"))
    }

    @Test fun fillParsesSolidAndGradient() {
        assertEquals(listOf("#FFFFFF"), PluginView.parseFill("#FFFFFF")?.colors)
        val g = PluginView.parseFill(JSONObject().put("gradient", "horizontal").put("colors", JSONArray(listOf("#000000", "bad", "\$accent"))))
        assertEquals(listOf("#000000", "\$accent"), g?.colors)
        assertEquals(true, g?.horizontal)
        assertNull(PluginView.parseFill(JSONObject().put("colors", JSONArray())))
    }

    @Test fun lyricLineExpandsToEquivalentText() {
        val node = JSONObject().put("type", "lyricLine").put("bind", "\$lyric.slot(odd)").put("size", 30).put("color", "#CCFFFFFF").put("align", "end")
        // 当前第 0 句：奇数槽显示下一句（第 1 句）
        val t = PluginView.expandLyricLine(node, lines, 0, "歌名")!!
        assertEquals("text", t.getString("type"))
        assertEquals("第二句", t.getString("text"))
        assertEquals("end", t.getString("align"))
        assertEquals("#FFFFFFCC", t.getString("fill"), "v4 首版的 #AARRGGBB 转成规范的 #RRGGBBAA")
        assertEquals(1, t.getJSONObject("sweep").getInt("line"))
        assertEquals("#000000CC", t.getJSONObject("stroke").getString("color"))

        val trNode = JSONObject().put("bind", "\$lyric.translation")
        val tr = PluginView.expandLyricLine(trNode, lines, 0, "歌名")!!
        assertEquals("one", tr.getString("text"))
        assertFalse(tr.has("sweep"))
        assertNull(PluginView.expandLyricLine(trNode, lines, 1, "歌名"), "没有译文的句子不占内容")
        assertEquals("歌名", PluginView.expandLyricLine(JSONObject(), emptyList(), -1, "歌名")!!.getString("text"))
    }

    @Test fun sweepProgressFollowsLineOrder() {
        assertEquals(1f, PluginView.sweepProgress(lines, 0, 1, 3_200))
        assertEquals(0f, PluginView.sweepProgress(lines, 3, 1, 3_200))
        // 第 1 句有逐字：3_250 时第一个字唱了一半，2/3 字数里占 1/3 → 1/3
        assertEquals(1f / 3f, PluginView.sweepProgress(lines, 1, 1, 3_250), 0.001f)
        // 第 0 句没有逐字：auto 按整句时长匀速，words 直接点亮
        assertEquals(0.5f, PluginView.sweepProgress(lines, 0, 0, 2_000), 0.001f)
        assertEquals(1f, PluginView.sweepProgress(lines, 0, 0, 2_000, "words"))
        assertEquals(0f, PluginView.sweepProgress(lines, 0, -1, 500))
    }

    @Test fun interludeDotsCountDownBeforeNextLine() {
        assertEquals(1, PluginView.interludeDots(lines, -1, 500), "第一句前 0.5 秒")
        assertEquals(0, PluginView.interludeDots(lines, 1, 3_200), "正在唱，不是间奏")
        assertEquals(0, PluginView.interludeDots(lines, 1, 4_500), "逐字唱完但离下一句还远")
        assertEquals(3, PluginView.interludeDots(lines, 1, 6_500), "逐字唱完，离下一句 2.5 秒")
        assertEquals(2, PluginView.interludeDots(lines, 2, 10_500), "空行")
        assertEquals(0, PluginView.interludeDots(lines, 3, 20_000), "最后一句之后没有下一句")
        assertEquals("1:05", PluginView.formatPosition(65_400))
    }

    @Test fun idleMatchesInstrumentalRules() {
        assertTrue(PluginView.isIdle(emptyList(), -1, 0), "没有歌词")
        assertTrue(PluginView.isIdle(lines, -1, 500), "第一句之前")
        assertFalse(PluginView.isIdle(lines, 1, 3_200), "逐字正在唱")
        assertTrue(PluginView.isIdle(lines, 1, 4_500), "逐字已唱完")
        assertTrue(PluginView.isIdle(lines, 2, 10_000), "空行")
        // 没有逐字：到下一句 ≥ 8 秒且已过 4 秒才算
        val plain = listOf(LyricLine(0, "前奏后第一句", null), LyricLine(10_000, "第二句", null))
        assertFalse(PluginView.isIdle(plain, 0, 3_000))
        assertTrue(PluginView.isIdle(plain, 0, 5_000))
        assertFalse(PluginView.isIdle(lines, 0, 2_500), "间隔不足 8 秒")
    }

    @Test fun fitScaleTakesGroupMinimumWithinBounds() {
        assertEquals(0.9f, PluginView.fitScale(listOf(1f, 0.9f), 0.8f))
        assertEquals(0.8f, PluginView.fitScale(listOf(0.5f, 1f), 0.8f))
        assertEquals(1f, PluginView.fitScale(emptyList(), 0.8f))
    }

    @Test fun settingOptionsAndConditions() {
        val opts = PluginView.parseOptions(JSONArray("""["a", 2, {"value": 0, "label": "经典绿"}, {"value": "x"}, {"label": "坏"}]"""))
        assertEquals(listOf("a", "2", "0", "x"), opts.map { it.key })
        assertEquals("经典绿", opts[2].label)
        assertEquals("x", opts[3].label)
        val store = mapOf("palette" to "4", "single" to "true")
        assertTrue(PluginView.whenMatches(JSONObject("""{"palette": 4}""")) { store[it] })
        assertFalse(PluginView.whenMatches(JSONObject("""{"palette": 4, "single": false}""")) { store[it] })
        assertTrue(PluginView.whenMatches(null) { null })
        assertEquals(listOf("#FFFFFF", "#00000080"), PluginView.parseColors("""["#FFFFFF", "bad", "#00000080"]""", 5))
    }

    @Test fun sliderRangeAndStepSnapping() {
        assertEquals(0f to 10f, PluginView.sliderRange(10f, 0f), "上下限写反时交换")
        assertEquals(5f to 6f, PluginView.sliderRange(5f, 5f), "相等时上限加 1")
        assertEquals(0.95f, PluginView.snapStep(0.9634f, 0.8f, 1.2f, 0.05f))
        assertEquals(1.2f, PluginView.snapStep(1.19f, 0.8f, 1.2f, 0.05f))
        assertEquals(0.8f, PluginView.snapStep(0.2f, 0.8f, 1.2f, 0.05f), "越界先夹回范围")
        assertEquals(0.9235f, PluginView.snapStep(0.92347f, 0.8f, 1.2f, 1f), "step 不小于范围时只去尾数")
        assertEquals(40f, PluginView.snapStep(41.4f, 0f, 100f, 5f))
        assertTrue(PluginView.sliderWhole(0f, 100f, 5f))
        assertFalse(PluginView.sliderWhole(0.8f, 1.2f, 1f), "没写 step 的小数范围要显示小数")
    }

    @Test fun settingValuesAreValidatedWithDefaults() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll("""
            // @id _v4_view_settings
            // @name view settings
            // @type feature
            // @api 4
            // @version 1.0.0
            // @permissions storage
            nk.registerFeature({ settings: [
              { section: 'lyric', key: 'palette', type: 'select', options: [{ value: 0, label: '绿' }, { value: 1, label: '蓝' }], default: 1 },
              { section: 'lyric', key: 'tint', type: 'color', default: '#11223344' },
              { section: 'lyric', key: 'grad', type: 'colors', count: 2, default: ['#FFFFFF', '#000000'], when: { palette: 1 } },
              { section: 'lyric', key: 'name', type: 'text', maxLength: 3 },
              { section: 'lyric', key: 'scale', type: 'slider', min: 0.8, max: 1.2, default: 1 },
              { section: 'lyric', key: 'reset', type: 'action', title: '回正', action: 'overlay.reset:x' },
            ]});
        """.trimIndent())
        Plugins.set(s.id, true)
        var v = PluginExtV4.settingValues(s.id)
        assertEquals(1, v.get("palette"))
        assertEquals("#11223344", v.getString("tint"))
        assertEquals(listOf("#FFFFFF", "#000000"), v.getJSONArray("grad").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals(1.0, v.getDouble("scale"), 0.001)
        assertFalse(v.has("reset"), "动作按钮没有值，不进 ctx.settings")
        val spec = PluginExtV4.settingsOf(s).first { it.key == "grad" }
        assertNotNull(spec.whenCond)

        PluginExtV4.writeStore(s.id, "palette", 0)
        PluginExtV4.writeStore(s.id, "tint", "not a color")
        PluginExtV4.writeStore(s.id, "name", "abcdef")
        PluginExtV4.writeStore(s.id, "scale", 5)
        v = PluginExtV4.settingValues(s.id)
        assertEquals(0, v.get("palette"))
        assertEquals("#11223344", v.getString("tint"), "非法颜色回落默认值")
        assertEquals("abc", v.getString("name"))
        assertEquals(1.2, v.getDouble("scale"), 0.001)
        PluginExtV4.writeStore(s.id, "scale", 0.92)
        assertEquals(0.92, PluginExtV4.settingValues(s.id).getDouble("scale"), "滑块值原样交给插件，不带单精度的尾数")
        Plugins.delete(s.id)
    }
}
