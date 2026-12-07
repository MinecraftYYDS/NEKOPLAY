package cc.catsuki.nekoplay

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.float
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #28 插件桌面歌词快速拖边缘误触发移动。
 * 外层的 WindowDraggableArea 在 Main 阶段等一个未消费的按下就开始移动窗口；缩放必须在按下那一刻就判定并消费，不能依赖悬停。
 */
@OptIn(ExperimentalComposeUiApi::class)
class OverlayResizeTest {
    @Test fun zonesAreDecidedByPositionAloneAtAnyScale() = runBlocking<Unit> {
        checkAll(5000, Arb.int(460..1600), Arb.int(132..400), Arb.float(0f..1f), Arb.float(0f..1f), Arb.element(1f, 1.25f, 1.5f, 2f)) { w, h, fx, fy, s ->
            val x = fx * w; val y = fy * h
            val z = overlayResizeZone(x, y, w.toFloat(), h.toFloat(), 8f, 16f)
            val at = "($x, $y) in ${w}x$h → $z"
            val nearX = x < 8f || x > w - 8f; val nearY = y < 8f || y > h - 8f
            if (nearX || nearY) assertTrue(z != null, "边上 8 像素内应该是缩放：$at") else if (!((x < 16f || x > w - 16f) && (y < 16f || y > h - 16f))) assertNull(z, "正文应该交给拖动：$at")
            if (z != null) {
                // 方向朝最近的那条边
                if (z.dx != 0) assertEquals(if (x < w / 2f) -1 else 1, z.dx, at)
                if (z.dy != 0) assertEquals(if (y < h / 2f) -1 else 1, z.dy, at)
            }
            // 角上：沿任一条边 16 像素内都算角
            if (x < 8f && y < 16f) assertEquals(ResizeZone(-1, -1), z, at)
            if (x > w - 16f && y > h - 8f) assertEquals(ResizeZone(1, 1), z, at)
            // 换 DPI（坐标、尺寸、热区一起缩放）结果不变
            assertEquals(z, overlayResizeZone(x * s, y * s, w * s, h * s, 8f * s, 16f * s), "缩放 $s 倍后不同：$at")
        }
    }

    @Test fun theCenterOfATinyWindowStillDrags() {
        assertNull(overlayResizeZone(20f, 10f, 40f, 20f, 8f, 16f))
    }

    private class Log { var resizeStarts = 0; var resizeDrags = 0; var resizeEnds = 0; var windowDrags = 0; var clicks = 0 }

    /** 和桌面歌词窗口同样的结构：外层拖动（WindowDraggableArea 的写法）包着带缩放热区的正文，正文里有个按钮 */
    private fun scene(log: Log) = ImageComposeScene(600, 140, Density(1f)) {
        Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); log.windowDrags++ } }) {
            Box(Modifier.fillMaxSize().overlayResize(true, false, { log.resizeStarts++ }, { log.resizeDrags++ }, { log.resizeEnds++ })) {
                Box(Modifier.padding(start = 280.dp, top = 10.dp).size(40.dp, 26.dp).clickable { log.clicks++ })
            }
        }
    }

    private fun ImageComposeScene.pressDragRelease(from: Offset, to: Offset, hoverFirst: Boolean) {
        render()
        if (hoverFirst) sendPointerEvent(PointerEventType.Move, from)
        // 没有悬停，直接按下、一帧之内拖远
        sendPointerEvent(PointerEventType.Press, from)
        sendPointerEvent(PointerEventType.Move, to)
        sendPointerEvent(PointerEventType.Move, to + Offset(30f, 30f))
        sendPointerEvent(PointerEventType.Release, to + Offset(30f, 30f))
        render()
    }

    @Test fun pressingAnEdgeOrCornerResizesEvenWithoutHoverAndNeverMovesTheWindow() {
        val presses = listOf(Offset(1f, 70f), Offset(598f, 70f), Offset(300f, 1f), Offset(300f, 138f), Offset(2f, 12f), Offset(590f, 139f), Offset(14f, 2f))
        for (hover in listOf(false, true)) for (p in presses) {
            val log = Log()
            val s = scene(log)
            try { s.pressDragRelease(p, p + Offset(-120f, 60f), hover) } finally { s.close() }
            assertEquals(0, log.windowDrags, "在 $p 按下（悬停 $hover）却移动了窗口")
            assertEquals(1, log.resizeStarts, "在 $p 按下没有开始缩放")
            assertTrue(log.resizeDrags >= 2, "在 $p 按下后拖动没有跟着缩放")
            assertEquals(1, log.resizeEnds)
        }
    }

    @Test fun theBodyStillDragsAndButtonsStillClick() {
        val log = Log()
        val s = scene(log)
        try { s.pressDragRelease(Offset(150f, 80f), Offset(260f, 100f), hoverFirst = false) } finally { s.close() }
        assertEquals(1, log.windowDrags, "正文按下应该移动窗口")
        assertEquals(0, log.resizeStarts)

        val log2 = Log()
        val s2 = scene(log2)
        try {
            s2.render()
            s2.sendPointerEvent(PointerEventType.Press, Offset(300f, 22f))
            s2.sendPointerEvent(PointerEventType.Release, Offset(300f, 22f))
            s2.render()
        } finally { s2.close() }
        assertEquals(1, log2.clicks, "工具栏按钮点不动")
        assertEquals(0, log2.resizeStarts)
    }
}
