package cc.catsuki.nekoplay

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import java.awt.Cursor
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Window as AwtWindow

/**
 * 桌面端通用插件浮窗宿主（Plugin API v4）：
 * 为所有声明了 overlays 的已启用插件提供统一的透明置顶浮窗、点击穿透、八向缩放、多屏边界保护与位置记忆。
 */
@Composable
fun ApplicationScope.PluginOverlayWindows(appIcon: androidx.compose.ui.graphics.painter.Painter) {
    Plugins.rev
    PluginExtV4.overlayRev
    val specs = PluginExtV4.overlays()
    specs.forEach { spec ->
        val st = PluginExtV4.overlayState(spec)
        if (spec.autoShowOnPlay) {
            LaunchedEffect(spec.fullKey) {
                var wasPlaying = Engine.state.value.playing
                Engine.state.collect { ps ->
                    if (ps.playing && !wasPlaying && !PluginExtV4.overlayState(spec).visible) {
                        PluginExtV4.setOverlayVisible(spec.pid, spec.id, true)
                    }
                    wasPlaying = ps.playing
                }
            }
        }
        if (st.visible) {
            key(spec.fullKey) { PluginOverlayWindow(appIcon, spec) }
        }
    }
}

private fun defaultOverlayPos(w: Int, h: Int, ref: Point? = null): WindowPosition {
    val u = if (ref != null) WinFrame.usable(ref) else WinFrame.usable()
    return WindowPosition((u.x + (u.width - w) / 2).dp, (u.y + u.height - h - 140).dp)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ApplicationScope.PluginOverlayWindow(
    appIcon: androidx.compose.ui.graphics.painter.Painter,
    spec: PluginExtV4.OverlaySpec,
) {
    val st = PluginExtV4.overlayState(spec)
    val ws = rememberWindowState(
        size = DpSize(st.width.dp, st.height.dp),
        position = if (st.x != Int.MIN_VALUE) WindowPosition(st.x.dp, st.y.dp) else defaultOverlayPos(st.width, st.height),
    )
    Window(
        onCloseRequest = { PluginExtV4.setOverlayVisible(spec.pid, spec.id, false) },
        state = ws, title = spec.title, icon = appIcon,
        undecorated = true, transparent = true, alwaysOnTop = true, focusable = false, resizable = false,
    ) {
        var hovered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { ClickThrough.hideFromTaskbar(window) }
        LaunchedEffect(st.locked) { ClickThrough.set(window, st.locked && spec.clickThroughWhenLocked) }
        LaunchedEffect(st.resetRev) {
            if (st.resetRev > 0) {
                val center = runCatching { Point(window.x + window.width / 2, window.y + window.height / 2) }.getOrNull()
                val target = defaultOverlayPos(spec.defaultWidth, spec.defaultHeight, center)
                ws.size = DpSize(spec.defaultWidth.dp, spec.defaultHeight.dp)
                ws.position = target
                if (target is WindowPosition.Absolute) {
                    runCatching { window.setBounds(target.x.value.toInt(), target.y.value.toInt(), spec.defaultWidth, spec.defaultHeight) }
                }
            }
        }
        LaunchedEffect(Unit) {
            snapshotFlow { Triple(ws.position, ws.size.width.value.toInt(), ws.size.height.value.toInt()) }.collect { (pos, w, h) ->
                if (pos is WindowPosition.Absolute && w >= spec.minWidth && h >= spec.minHeight) {
                    PluginExtV4.setOverlayBounds(spec.pid, spec.id, pos.x.value.toInt(), pos.y.value.toInt(), w, h)
                }
            }
        }
        NekoTheme {
            val content: @Composable () -> Unit = {
                Box(Modifier.fillMaxSize()
                    .onPointerEvent(PointerEventType.Enter) { hovered = true }
                    .onPointerEvent(PointerEventType.Exit) { hovered = false }) {
                    PluginOverlayContent(spec, hovered, st.locked) { act ->
                        dispatchPluginExtAction(spec.pid, act, Keys.nav, spec.id)
                    }
                    if (spec.resizable && !st.locked && hovered) {
                        OverlayResizeHandles(window, spec, ws)
                    }
                }
            }
            if (st.locked) content() else WindowDraggableArea { content() }
        }
    }
}

@Composable
private fun BoxScope.OverlayResizeHandles(
    window: AwtWindow,
    spec: PluginExtV4.OverlaySpec,
    ws: androidx.compose.ui.window.WindowState,
) {
    val edge = 6.dp
    val corner = 12.dp
    @Composable
    fun Handle(dx: Int, dy: Int, cursor: Int, mod: Modifier) {
        Box(mod.pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(cursor))).pointerInput(dx, dy) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                val startPt = MouseInfo.getPointerInfo()?.location ?: return@awaitEachGesture
                val sx = window.x; val sy = window.y; val sw = window.width; val sh = window.height
                while (true) {
                    val ev = awaitPointerEvent()
                    if (ev.changes.none { it.pressed }) break
                    val pt = MouseInfo.getPointerInfo()?.location ?: continue
                    val mx = pt.x - startPt.x; val my = pt.y - startPt.y
                    var nx = sx; var ny = sy; var nw = sw; var nh = sh
                    if (dx < 0) { nw = (sw - mx).coerceAtLeast(spec.minWidth); nx = sx + (sw - nw) }
                    if (dx > 0) { nw = (sw + mx).coerceAtLeast(spec.minWidth) }
                    if (dy < 0) { nh = (sh - my).coerceAtLeast(spec.minHeight); ny = sy + (sh - nh) }
                    if (dy > 0) { nh = (sh + my).coerceAtLeast(spec.minHeight) }
                    ws.position = WindowPosition(nx.dp, ny.dp)
                    ws.size = DpSize(nw.dp, nh.dp)
                    window.setBounds(nx, ny, nw, nh)
                }
            }
        })
    }
    Handle(-1, 0, Cursor.W_RESIZE_CURSOR, Modifier.align(Alignment.CenterStart).fillMaxHeight().width(edge))
    Handle(1, 0, Cursor.E_RESIZE_CURSOR, Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(edge))
    Handle(0, -1, Cursor.N_RESIZE_CURSOR, Modifier.align(Alignment.TopCenter).fillMaxWidth().height(edge))
    Handle(0, 1, Cursor.S_RESIZE_CURSOR, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(edge))
    Handle(-1, -1, Cursor.NW_RESIZE_CURSOR, Modifier.align(Alignment.TopStart).size(corner))
    Handle(1, -1, Cursor.NE_RESIZE_CURSOR, Modifier.align(Alignment.TopEnd).size(corner))
    Handle(-1, 1, Cursor.SW_RESIZE_CURSOR, Modifier.align(Alignment.BottomStart).size(corner))
    Handle(1, 1, Cursor.SE_RESIZE_CURSOR, Modifier.align(Alignment.BottomEnd).size(corner))
}
