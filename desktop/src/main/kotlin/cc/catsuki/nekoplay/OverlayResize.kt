package cc.catsuki.nekoplay

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.awt.Cursor

/** 缩放方向：dx / dy 取 -1（左 / 上）、0、1（右 / 下） */
internal data class ResizeZone(val dx: Int, val dy: Int) {
    val cursor: Int get() = when (dx to dy) {
        -1 to 0 -> Cursor.W_RESIZE_CURSOR; 1 to 0 -> Cursor.E_RESIZE_CURSOR
        0 to -1 -> Cursor.N_RESIZE_CURSOR; 0 to 1 -> Cursor.S_RESIZE_CURSOR
        -1 to -1 -> Cursor.NW_RESIZE_CURSOR; 1 to -1 -> Cursor.NE_RESIZE_CURSOR
        -1 to 1 -> Cursor.SW_RESIZE_CURSOR; else -> Cursor.SE_RESIZE_CURSOR
    }
}

/**
 * 按下的位置落在哪个缩放热区（#28）；null 表示正文，交给拖动。
 * 四条边各留 [edge]；角上沿两条边各延伸 [corner]，比边更好按中。窗口太小时热区收窄，正中间总能拖动。
 */
internal fun overlayResizeZone(x: Float, y: Float, w: Float, h: Float, edge: Float, corner: Float): ResizeZone? {
    if (w <= 0f || h <= 0f || x < 0f || y < 0f || x > w || y > h) return null
    val ex = minOf(edge, w / 4f); val ey = minOf(edge, h / 4f)
    val cx = minOf(corner, w / 3f); val cy = minOf(corner, h / 3f)
    fun side(v: Float, len: Float, band: Float) = when { v < band -> -1; v > len - band -> 1; else -> 0 }
    var dx = side(x, w, ex); var dy = side(y, h, ey)
    if (dx != 0 && dy == 0) dy = side(y, h, cy)
    if (dy != 0 && dx == 0) dx = side(x, w, cx)
    return if (dx == 0 && dy == 0) null else ResizeZone(dx, dy)
}

/**
 * 浮窗的八向缩放（#28）：按下时就按位置判定，落在边角热区就整段手势都算缩放，
 * 在 Initial 阶段消费按下和移动，外层 WindowDraggableArea（Main 阶段、只认未消费的按下）不会再把它当成移动。
 * 热区不依赖悬停：鼠标从窗外直接按下快速拖也一样。[hitRing] 为 true 时给边框铺一圈肉眼不可见的命中层（Windows 分层窗口透明像素不响应点击）。
 */
internal fun Modifier.overlayResize(
    enabled: Boolean, hitRing: Boolean,
    onStart: (ResizeZone) -> Unit, onDrag: () -> Unit, onEnd: () -> Unit,
    edge: Dp = 8.dp, corner: Dp = 16.dp,
): Modifier = if (!enabled) this else composed {
    var hoverZone by remember { mutableStateOf<ResizeZone?>(null) }
    val icon = hoverZone?.let { PointerIcon(Cursor.getPredefinedCursor(it.cursor)) }
    (if (hitRing) drawBehind {
        val e = edge.toPx()
        drawRect(overlayHitTint, Offset.Zero, Size(size.width, e)); drawRect(overlayHitTint, Offset(0f, size.height - e), Size(size.width, e))
        drawRect(overlayHitTint, Offset(0f, e), Size(e, size.height - 2 * e)); drawRect(overlayHitTint, Offset(size.width - e, e), Size(e, size.height - 2 * e))
    } else Modifier)
        .then(if (icon != null) Modifier.pointerHoverIcon(icon, overrideDescendants = true) else Modifier)
        .pointerInput(edge, corner) {
            awaitEachGesture {
                // 悬停时只换光标
                var ev = awaitPointerEvent(PointerEventPass.Initial)
                while (ev.type != PointerEventType.Press) {
                    ev.changes.firstOrNull()?.let { c -> hoverZone = overlayResizeZone(c.position.x, c.position.y, size.width.toFloat(), size.height.toFloat(), edge.toPx(), corner.toPx()) }
                    if (ev.type == PointerEventType.Exit) hoverZone = null
                    ev = awaitPointerEvent(PointerEventPass.Initial)
                }
                val down = ev.changes.firstOrNull { it.pressed } ?: return@awaitEachGesture
                val zone = overlayResizeZone(down.position.x, down.position.y, size.width.toFloat(), size.height.toFloat(), edge.toPx(), corner.toPx())
                    ?: return@awaitEachGesture
                hoverZone = zone
                down.consume()
                onStart(zone)
                try {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        e.changes.forEach { it.consume() }
                        if (e.changes.none { it.pressed }) break
                        onDrag()
                    }
                } finally { onEnd() }
            }
        }
}
