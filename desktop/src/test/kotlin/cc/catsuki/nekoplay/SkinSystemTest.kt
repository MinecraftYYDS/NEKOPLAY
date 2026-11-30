package cc.catsuki.nekoplay

import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 皮肤系统单元测试：JSON 往返、四边边框、切角/圆角、三级按钮合并、节点定位与层级、旧版主题兼容 */
class SkinSystemTest {
    @AfterTest fun tearDown() {
        TestEnv.init()
        SkinStore.select("")
    }

    @Test fun skinPackRoundTripPreservesBordersButtonsNodesAndLayers() {
        TestEnv.init()
        val orig = SkinStore.BUILTINS.first { it.id == "skin_cyber_cut" }
        val json = orig.toJson()
        assertEquals("nekoplay-skin-v1", json.getString("format"))
        val parsed = SkinPack.fromJson(json, builtin = false)
        assertEquals(orig.name, parsed.name)
        assertEquals(SkinBorderMode.Glow, parsed.defaultBorder?.mode)
        assertEquals(true, parsed.defaultShape?.isCut)
        assertEquals(10f, parsed.defaultShape?.tl)
        assertEquals(0f, parsed.defaultShape?.tr)
        assertEquals("floatBottom", parsed.shell.miniBarPos)
        assertEquals(46f, parsed.buttons["btn.play"]?.w)
        assertEquals(260f, parsed.buttons["btn.play"]?.zIndex)
        assertEquals(1, parsed.layers.size)
        assertEquals("player", parsed.layers[0].page)
        assertEquals(340f, parsed.layers[0].zIndex)
    }

    @Test fun legacyThemeJsonImportsAsSkinPack() {
        TestEnv.init()
        val legacy = JSONObject()
            .put("format", "nekoplay-theme-v1")
            .put("id", "legacy_sakura")
            .put("name", "旧版樱花")
            .put("dark", false)
            .put("flat", false)
            .put("page", "#F6E9EE")
            .put("accent", "#D9386A")
        val imported = SkinStore.importJson(legacy.toString())
        try {
            assertEquals("旧版樱花", imported.name)
            assertTrue(imported.paletteOnly)
            assertNotNull(SkinStore.activePal())
            // 只换配色：不当作皮肤结构，控件仍按「界面风格」绘制
            assertEquals(null, SkinStore.active())
        } finally {
            SkinStore.deleteCustom(imported.id)
        }
    }

    @Test fun builtinThemesArePaletteOnlySkins() {
        TestEnv.init()
        val sakura = SkinStore.BUILTINS.first { it.id == "builtin_sakura" }
        assertTrue(sakura.paletteOnly)
        assertFalse(SkinStore.BUILTINS.first { it.id == "skin_cyber_cut" }.paletteOnly)
        SkinStore.select("builtin_sakura")
        assertEquals(sakura, SkinStore.selected())
        assertEquals(null, SkinStore.active())
        assertEquals(Color(0xFFD9386A), SkinStore.activePal()?.p)
    }

    @Test fun frutigerAeroSkinRoundTripsAndStaysDecorative() {
        val aero = SkinStore.BUILTINS.first { it.id == "skin_frutiger_aero" }
        assertFalse(aero.paletteOnly)
        assertFalse(aero.palette!!.dark)
        val parsed = SkinPack.fromJson(aero.toJson())
        assertEquals(aero.layers.size, parsed.layers.size)
        assertEquals(3, parsed.buttons["btn.play"]?.surface?.gradient?.size)
        assertEquals(SkinBorderMode.GlassRim, parsed.defaultBorder?.mode)
        // 装饰层都在内容下面、不挡点击
        assertTrue(parsed.layers.all { !it.hitTest && it.zIndex < 100f })
    }

    @Test fun legacyCustomThemesMigrateToSkins() {
        val raw = org.json.JSONArray()
            .put(JSONObject().put("id", "custom_1").put("name", "我的").put("page", "#101010").put("accent", "#FF0000").put("dark", true))
            .put(JSONObject().put("id", "builtin_sakura").put("name", "撞名"))
            .put("garbage")
            .toString()
        val out = SkinStore.legacyThemesToSkins(raw, setOf("builtin_sakura"))
        assertEquals(listOf("custom_1"), out.map { it.id })
        assertTrue(out[0].paletteOnly)
        assertEquals(true, out[0].palette?.dark)
        assertEquals("#FF0000", out[0].palette?.accent)
        assertEquals(emptyList(), SkinStore.legacyThemesToSkins(null, emptySet()))
    }

    @Test fun buttonCascadeMergesDefaultCategoryAndExactId() {
        TestEnv.init()
        SkinStore.select("skin_cyber_cut")
        val play = SkinStore.resolveButton("btn.play", "primary")
        assertNotNull(play)
        assertEquals(46f, play.w)
        assertEquals(260f, play.zIndex)
        assertEquals(0.94f, play.pressed?.scale) // inherited from default
        assertEquals("#FFFFFF", play.normal?.fg) // inherited from primary
    }

    @Test fun colorTokenResolverSupportsAlphaAndHex() {
        val pal = Dark
        assertEquals(pal.p, SkinPack.resolveColor("\$accent", pal, Color.Black))
        assertEquals(pal.p.copy(alpha = 0.5f), SkinPack.resolveColor("\$accent@50", pal, Color.Black))
        assertEquals(Color(0xFF00D4FF), SkinPack.resolveColor("#00D4FF", pal, Color.Black))
        assertEquals(Color.Red, SkinPack.resolveColor("", pal, Color.Red))
    }

    @Test fun zIndexClampedBelowSystemProtectionLayer() {
        val o = JSONObject()
            .put("id", "evil_layer")
            .put("page", "global")
            .put("type", "rect")
            .put("zIndex", 9999)
        val layer = SkinLayer.fromJson(o)!!
        assertTrue(layer.zIndex <= 399f, "皮肤自定义层级不得覆盖 500+ 系统保护层")

        val node = SkinNodeStyle.fromJson(JSONObject().put("zIndex", 8888).put("visible", false))!!
        assertTrue((node.zIndex ?: 0f) <= 399f)
        assertFalse(node.visible)
    }

    @Test fun imageLayerAndCustomIconSpecRoundTrip() {
        val layerJson = JSONObject()
            .put("id", "sticker_1").put("page", "player").put("type", "image")
            .put("anchor", "bottomEnd").put("x", -16).put("y", -16)
            .put("w", 80).put("h", 80).put("zIndex", 345).put("asset", "/tmp/sticker.png")
        val layer = SkinLayer.fromJson(layerJson)!!
        assertEquals("image", layer.type)
        assertEquals("/tmp/sticker.png", layer.asset)
        assertEquals("/tmp/sticker.png", layer.toJson().getString("asset"))

        val btn = SkinButtonStyle.fromJson(JSONObject().put("normal", JSONObject().put("icon", "f|M7 4l13 8-13 8z").put("iconSize", 26)))!!
        assertEquals("f|M7 4l13 8-13 8z", btn.normal?.iconSpec)
        assertEquals(26f, btn.normal?.iconSizeDp)
    }

    @Test fun importedImageLayersOnlyKeepEmbeddedImages() {
        TestEnv.init()
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        val dataUri = "data:image/png;base64," + kotlin.io.encoding.Base64.encode(png)
        fun layer(id: String, asset: String) = JSONObject().put("id", id).put("page", "player").put("type", "image").put("asset", asset)
        val raw = JSONObject().put("format", "nekoplay-skin-v1").put("id", "custom_asset_test").put("name", "贴纸测试")
            .put("layers", org.json.JSONArray().put(layer("a", dataUri)).put(layer("b", "https://tracker.example.com/p.png")).put(layer("c", "/etc/hosts")))
        val sk = SkinStore.importJson(raw.toString())
        try {
            val byId = sk.layers.associateBy { it.id }
            val f = SkinStore.assetFile(byId.getValue("a").asset)
            assertNotNull(f, "内嵌图片应解到本机皮肤目录")
            assertTrue(png.contentEquals(f.readBytes()))
            assertEquals("", byId.getValue("b").asset, "网址贴纸必须丢弃")
            assertEquals("", byId.getValue("c").asset, "皮肤目录外的本机路径必须丢弃")
            assertEquals(null, SkinStore.assetFile("/etc/hosts"))
            assertEquals(null, SkinStore.assetFile(f.parentFile.path + "/../../../etc/hosts"))
            // 导出时重新内嵌，换设备导入后仍能显示
            val exported = JSONObject(SkinStore.exportJson(sk)).getJSONArray("layers")
            val ea = (0 until exported.length()).map { exported.getJSONObject(it) }.first { it.getString("id") == "a" }
            assertEquals(dataUri, ea.getString("asset"))
        } finally { SkinStore.deleteCustom(sk.id) }
    }

    @Test fun badIconSpecIsDropped() {
        val btn = SkinButtonStyle.fromJson(JSONObject().put("normal", JSONObject().put("icon", "no-separator")))!!
        assertEquals(null, btn.normal?.iconSpec)
    }
}
