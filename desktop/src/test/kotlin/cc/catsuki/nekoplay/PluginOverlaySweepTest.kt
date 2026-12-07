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
import kotlin.test.assertTrue

/**
 * #27 画面插件的桌面歌词扫色有阶梯感：节点树直接用引擎进度（桌面端约 50~250ms 才更新一次），扫色前沿一格一格跳。
 * 这里按 60 帧渲染真实的 PluginOverlayTree，引擎进度每 200ms 才更新一次，量每一帧扫色前沿的位置。
 */
class PluginOverlaySweepTest {
    private val track = Track("_sweep27", "歌", "人", "专辑", 300_000L, null)

    private fun putLyrics(lines: List<LyricLine>) {
        val m = LyricCache::class.java.getDeclaredMethod("put", String::class.java, List::class.java)
        m.isAccessible = true
        m.invoke(LyricCache, track.id, lines)
    }

    /** 最右边一列红色像素的位置：扫色前沿 */
    private fun front(bmp: Bitmap): Int {
        for (x in bmp.width - 1 downTo 0) for (y in 0 until bmp.height) {
            val c = bmp.getColor(x, y)
            if ((c shr 16 and 0xFF) > 180 && (c shr 8 and 0xFF) < 90 && (c and 0xFF) < 90) return x
        }
        return -1
    }

    private fun fronts(lines: List<LyricLine>, sampleMs: Long, startMs: Long, frames: Int): List<Int> {
        putLyrics(lines)
        Engine.position.value = startMs
        Engine.state.value = PlayState(queue = listOf(track), index = 0, playing = true)
        val tree = JSONObject("""{ "type": "text", "text": "WWWWWWWWWWWWWWWWWW", "size": 30, "weight": 900, "fill": "#000000", "sweep": { "line": "current", "fill": "#FF0000" } }""")
        val state = OverlayTreeState(tree, rev = 1)
        val scene = ImageComposeScene(720, 60, Density(1f)) {
            CompositionLocalProvider(LocalPal provides Dark) {
                Box(Modifier.fillMaxSize().background(Color.White)) { PluginOverlayTree(state, "_sweep27", false, false, {}, Modifier.fillMaxSize()) }
            }
        }
        try {
            val out = mutableListOf<Int>()
            var t = 0L
            repeat(frames) {
                // 引擎进度只在采样点更新，和桌面端轮询一样
                if (t % sampleMs == 0L) Engine.position.value = startMs + t
                out += front(Bitmap.makeFromImage(scene.render(t * 1_000_000L)))
                t += 16
            }
            return out
        } finally {
            scene.close()
            Engine.state.value = PlayState()
            Engine.position.value = 0L
        }
    }

    private fun assertSmooth(fr: List<Int>, what: String) {
        // 第一个采样周期在校准，跳过
        val steady = fr.drop(20)
        val moves = steady.zipWithNext { a, b -> b - a }
        val stalls = moves.count { it <= 0 }
        assertTrue(moves.all { it >= 0 }, "$what 扫色往回退：$steady")
        assertTrue(stalls <= moves.size / 5, "$what 扫色前沿有 $stalls/${moves.size} 帧不动（阶梯感）：$steady")
        val avg = (steady.last() - steady.first()).toDouble() / moves.size
        assertTrue(moves.max() <= avg * 4 + 2, "$what 单帧跳了 ${moves.max()} 像素，平均每帧 $avg：$steady")
    }

    @Test fun lineLyricsSweepAdvancesEveryFrame() {
        TestEnv.init()
        // 逐行歌词：第一句 0~6s，按整句时长匀速扫
        val lines = listOf(LyricLine(0L, "整句", null), LyricLine(6000L, "下一句", null))
        assertSmooth(fronts(lines, sampleMs = 208, startMs = 1000L, frames = 120), "逐行")
    }

    @Test fun wordLyricsSweepAdvancesEveryFrame() {
        TestEnv.init()
        val words = List(18) { i -> Word(i * 300L, 300L, "W") }
        val lines = listOf(LyricLine(0L, "W".repeat(18), null, words), LyricLine(6000L, "下一句", null))
        assertSmooth(fronts(lines, sampleMs = 208, startMs = 1000L, frames = 120), "逐字")
    }
}
