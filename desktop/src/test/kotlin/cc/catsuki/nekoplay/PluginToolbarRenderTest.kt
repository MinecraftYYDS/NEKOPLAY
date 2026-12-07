package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.Bitmap
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 工具栏按钮文字颜色（规范 5.3，能力名 view.toolbarColor） */
class PluginToolbarRenderTest {
    /** 灰底上渲染一个工具栏，按「偏红 / 偏蓝 / 偏白」数像素 */
    private fun render(tree: JSONObject): Triple<Int, Int, Int> {
        val scene = ImageComposeScene(240, 40, Density(1f)) {
            CompositionLocalProvider(LocalPal provides Dark) {
                Box(Modifier.fillMaxSize().background(Color(0xFF808080))) {
                    OverlayNodeView(tree, OverlayFrame(PluginBindings.Ctx(pid = "_tb"), emptyList(), -1, androidx.compose.runtime.mutableLongStateOf(0L), {}, FitGroups()), Modifier.fillMaxSize())
                }
            }
        }
        try {
            val bmp = Bitmap.makeFromImage(scene.render())
            var red = 0; var blue = 0; var white = 0
            for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
                val c = bmp.getColor(x, y)
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                when {
                    r > 200 && g < 80 && b < 80 -> red++
                    b > 200 && r < 80 && g < 80 -> blue++
                    r > 230 && g > 230 && b > 230 -> white++
                }
            }
            return Triple(red, blue, white)
        } finally { scene.close() }
    }

    private fun bar(barColor: String?, itemColor: String?) = JSONObject().put("type", "toolbar").apply { barColor?.let { put("color", it) } }
        .put("items", org.json.JSONArray()
            .put(JSONObject().put("label", "WWW").put("action", "a"))
            .put(JSONObject().put("label", "MMM").put("action", "b").apply { itemColor?.let { put("color", it) } }))

    @Test fun labelsDefaultToWhite() {
        TestEnv.init()
        val (red, blue, white) = render(bar(null, null))
        assertTrue(white > 20, "white=$white")
        assertEquals(0, red); assertEquals(0, blue)
    }

    @Test fun toolbarColorAppliesToAllAndItemColorOverrides() {
        TestEnv.init()
        val (red, blue, white) = render(bar("#FF0000", "#0000FF"))
        assertTrue(red > 20, "red=$red")
        assertTrue(blue > 20, "blue=$blue")
        assertEquals(0, white, "设了颜色就不该再有白字")
        // 不合法的颜色退回白色
        val (r2, _, w2) = render(bar("not-a-color", null))
        assertEquals(0, r2); assertTrue(w2 > 20, "white=$w2")
    }
}
