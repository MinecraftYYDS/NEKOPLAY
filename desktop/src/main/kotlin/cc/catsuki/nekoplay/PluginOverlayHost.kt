package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window as AwtWindow
import kotlin.math.abs

// Win32 分层窗口完全透明像素（alpha=0）会被跳过命中测试，未锁定时按需铺 1/255 极微命中层防止缝隙丢 hover
internal val overlayHitTint = Color(0x01000000)
private val isWindowsHost = System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)

/** 跨屏 DPI / 拔屏可见边界保护（泛化自 PR #12）：确保浮窗至少保留 40px 在可见屏内，并支持 12px 边缘吸附 */
internal fun visibleOverlayBounds(window: Rectangle, screen: Rectangle, snap: Boolean = true): Rectangle {
    fun clampAxis(v: Int, size: Int, start: Int, span: Int): Int {
        val keep = minOf(40, size, span)
        val endAligned = start + span - size
        val snapped = when {
            snap && abs(v - start) <= 12 -> start
            snap && abs(v - endAligned) <= 12 -> endAligned
            else -> v
        }
        val minV = start - size + keep
        val maxV = start + span - keep
        return snapped.coerceIn(minOf(minV, maxV), maxOf(minV, maxV))
    }
    return Rectangle(
        clampAxis(window.x, window.width, screen.x, screen.width),
        clampAxis(window.y, window.height, screen.y, screen.height),
        window.width,
        window.height,
    )
}

internal fun screenBoundsAt(point: Point?): Rectangle {
    val ge = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment() }.getOrNull() ?: return Rectangle(0, 0, 1920, 1080)
    val screens = runCatching { ge.screenDevices.map { it.defaultConfiguration.bounds } }.getOrDefault(emptyList())
    if (screens.isEmpty()) return Rectangle(0, 0, 1920, 1080)
    if (point == null) return runCatching { ge.defaultScreenDevice.defaultConfiguration.bounds }.getOrDefault(screens.first())
    return screens.firstOrNull { it.contains(point) } ?: screens.minBy { r ->
        val dx = (point.x - point.x.coerceIn(r.x, r.x + r.width)).toDouble()
        val dy = (point.y - point.y.coerceIn(r.y, r.y + r.height)).toDouble()
        dx * dx + dy * dy
    }
}

private fun defaultOverlayPos(w: Int, h: Int, ref: Point? = null): WindowPosition {
    val u = if (ref != null) WinFrame.usable(ref) else WinFrame.usable()
    return WindowPosition((u.x + (u.width - w) / 2).dp, (u.y + u.height - h - 140).dp)
}

private fun colorToHex6(col: Color): String {
    val r = (col.red * 255f + 0.5f).toInt().coerceIn(0, 255)
    val g = (col.green * 255f + 0.5f).toInt().coerceIn(0, 255)
    val b = (col.blue * 255f + 0.5f).toInt().coerceIn(0, 255)
    return "#%02X%02X%02X".format(r, g, b)
}

/** 驱动 PluginOverlayRuntime 会话并订阅 7 种重算时机（刻意排除 hovered / locked） */
@Composable
private fun rememberOverlayTreeState(spec: PluginExtV4.OverlaySpec, widthDp: Int, heightDp: Int): OverlayTreeState {
    val p = c
    val st by Engine.state.collectAsState()
    val pos by Engine.position.collectAsState()
    val track = st.current
    val lines by rememberLyricLines(track?.id)
    val l = lines ?: emptyList()
    val offset = track?.let { LyricOffset.of(it.id) } ?: 0L
    // 第一句开始之前 index = -1（5.2），和渲染器一致
    val curIdx = remember(l, pos, offset) { if (l.isEmpty() || pos + offset < l[0].t) -1 else Lrc.indexAt(l, pos + offset) }
    val theme = remember(p.dark, p.p) { PluginOverlayRuntime.ThemeInfo(p.dark, colorToHex6(p.p)) }
    val snap = PluginOverlayRuntime.Snapshot(widthDp, heightDp, st.playing, track, l, curIdx, pos + offset, theme)

    val session = remember(spec.fullKey) { PluginOverlayRuntime.session(spec) }
    LaunchedEffect(spec) { session.updateSpec(spec) }
    DisposableEffect(spec.fullKey) { onDispose { PluginOverlayRuntime.release(spec.fullKey) } }

    LaunchedEffect(spec.fullKey) { session.trigger("init", snap) }
    LaunchedEffect(track?.id, l.size) { session.trigger("track", snap) }
    LaunchedEffect(curIdx) { session.trigger("line", snap) }
    // 只在本插件的设置值变了才重算：别的插件（或 layout 自己）写存储不触发
    val settingsKey = remember(spec.pid, PluginExtV4.storeRev) { PluginExtV4.settingValues(spec.pid).toString() }
    LaunchedEffect(settingsKey) { session.trigger("settings", snap) }
    LaunchedEffect(st.playing) { session.trigger("play", snap) }
    LaunchedEffect(theme) { session.trigger("theme", snap) }
    LaunchedEffect(widthDp, heightDp) { session.triggerResize(snap) }

    val state by session.state.collectAsState()
    return state
}

/**
 * 桌面歌词统一窗口宿主（Plugin API v4 5.1）：
 * 本体经典样式与所有声明 surface: 'desklyric' 的插件样式共用同一个窗口、位置、尺寸、八向缩放与锁定穿透。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ApplicationScope.UnifiedDeskLyricWindow(appIcon: androidx.compose.ui.graphics.painter.Painter) {
    Plugins.rev
    val pluginSpec = DeskLyric.activePluginOverlay()
    val minW = pluginSpec?.minWidth ?: 420
    val minH = pluginSpec?.minHeight ?: 110
    val initW = DeskLyric.width.coerceAtLeast(minW)
    val initH = DeskLyric.height.coerceAtLeast(minH)
    val initPos = remember {
        if (DeskLyric.x >= 0) {
            val scr = screenBoundsAt(Point(DeskLyric.x + initW / 2, DeskLyric.y + initH / 2))
            val safe = visibleOverlayBounds(Rectangle(DeskLyric.x, DeskLyric.y, initW, initH), scr, snap = false)
            WindowPosition(safe.x.dp, safe.y.dp)
        } else defaultOverlayPos(initW, initH)
    }
    val ws = rememberWindowState(size = DpSize(initW.dp, initH.dp), position = initPos)

    // 切到 minSize 更大的插件样式时自动放大窗口
    LaunchedEffect(minW, minH) {
        val nw = ws.size.width.value.toInt().coerceAtLeast(minW)
        val nh = ws.size.height.value.toInt().coerceAtLeast(minH)
        if (nw != ws.size.width.value.toInt() || nh != ws.size.height.value.toInt()) {
            ws.size = DpSize(nw.dp, nh.dp)
            DeskLyric.width = nw; DeskLyric.height = nh; DeskLyric.save()
        }
    }

    Window(
        onCloseRequest = { DeskLyric.on = false; DeskLyric.save() },
        state = ws, title = pluginSpec?.title ?: "NEKOPLAY Lyrics", icon = appIcon,
        undecorated = true, transparent = true, alwaysOnTop = true, focusable = false, resizable = false,
    ) {
        var hover by remember { mutableStateOf(false) }
        var unlockReady by remember { mutableStateOf(false) }
        var unlockProgress by remember { mutableFloatStateOf(0f) }

        LaunchedEffect(Unit) { ClickThrough.hideFromTaskbar(window) }
        LaunchedEffect(DeskLyric.locked, unlockReady) { ClickThrough.set(window, DeskLyric.locked && !unlockReady) }
        LaunchedEffect(DeskLyric.resetRev) {
            if (DeskLyric.resetRev > 0) {
                val centerPt = runCatching { Point(window.x + window.width / 2, window.y + window.height / 2) }.getOrNull()
                val rw = (pluginSpec?.defaultWidth ?: 860).coerceAtLeast(minW)
                val rh = (pluginSpec?.defaultHeight ?: 140).coerceAtLeast(minH)
                val target = defaultOverlayPos(rw, rh, centerPt)
                ws.size = DpSize(rw.dp, rh.dp); ws.position = target
                if (target is WindowPosition.Absolute) runCatching { window.setBounds(target.x.value.toInt(), target.y.value.toInt(), rw, rh) }
            }
        }
        LaunchedEffect(DeskLyric.locked) {
            if (!DeskLyric.locked) { unlockReady = false; unlockProgress = 0f; return@LaunchedEffect }
            var hoverMs = 0L; var leaveMs = 0L
            while (true) {
                kotlinx.coroutines.delay(100L)
                val inside = runCatching {
                    if (!window.isShowing) return@runCatching false
                    val pt = MouseInfo.getPointerInfo()?.location ?: return@runCatching false
                    val loc = window.locationOnScreen
                    pt.x in loc.x..(loc.x + window.width) && pt.y in loc.y..(loc.y + window.height)
                }.getOrDefault(false)
                if (inside) {
                    leaveMs = 0L
                    if (!unlockReady) {
                        hoverMs = (hoverMs + 100L).coerceAtMost(3000L); unlockProgress = hoverMs / 3000f
                        if (hoverMs >= 3000L) unlockReady = true
                    }
                } else {
                    if (unlockReady) { leaveMs += 100L; if (leaveMs >= 1200L) { unlockReady = false; hoverMs = 0L; unlockProgress = 0f; leaveMs = 0L } }
                    else if (hoverMs > 0L) { hoverMs = 0L; unlockProgress = 0f }
                }
            }
        }
        LaunchedEffect(Unit) {
            snapshotFlow { Triple(ws.position, ws.size.width.value.toInt(), ws.size.height.value.toInt()) }.collect { (p, w, h) ->
                if (p is WindowPosition.Absolute) {
                    val scr = screenBoundsAt(Point(p.x.value.toInt() + w / 2, p.y.value.toInt() + h / 2))
                    val safe = visibleOverlayBounds(Rectangle(p.x.value.toInt(), p.y.value.toInt(), w, h), scr, snap = false)
                    DeskLyric.x = safe.x; DeskLyric.y = safe.y
                    DeskLyric.width = w.coerceAtLeast(minW); DeskLyric.height = h.coerceAtLeast(minH)
                    DeskLyric.save()
                }
            }
        }
        NekoTheme {
            val wDp = ws.size.width.value.toInt().coerceAtLeast(minW)
            val hDp = ws.size.height.value.toInt().coerceAtLeast(minH)
            val hitMod = if (isWindowsHost && !DeskLyric.locked && hover) Modifier.background(overlayHitTint) else Modifier
            val body: @Composable () -> Unit = {
                Box(Modifier.fillMaxSize().then(hitMod)
                    .onPointerEvent(PointerEventType.Enter) { hover = true }
                    .onPointerEvent(PointerEventType.Exit) { hover = false }) {
                    if (pluginSpec == null) {
                        DeskLyricView(hover, unlockReady, unlockProgress) { DeskLyric.on = false; DeskLyric.save() }
                    } else {
                        val treeState = rememberOverlayTreeState(pluginSpec, wDp, hDp)
                        LaunchedEffect(treeState.fallback) {
                            if (treeState.fallback && DeskLyric.styleKey == pluginSpec.fullKey) {
                                // 5.1 回落：切回经典样式，插件恢复后不自动切回
                                DeskLyric.styleKey = ""; DeskLyric.save()
                            }
                        }
                        when {
                            treeState.fallback -> DeskLyricView(hover, unlockReady, unlockProgress) { DeskLyric.on = false; DeskLyric.save() }
                            // overlay.lock / hide / reset 经 PluginExtV4.deskSurface 落到这个共用窗口
                            treeState.tree != null -> {
                                PluginOverlayTreeContent(pluginSpec, treeState.tree, hover, DeskLyric.locked) { act ->
                                    dispatchPluginExtAction(pluginSpec.pid, act, Keys.nav, pluginSpec.id)
                                }
                                // 锁定后和经典样式一样：悬停 3 秒在窗口里出现解锁按钮，插件不用自己画
                                if (DeskLyric.locked && (unlockReady || unlockProgress > 0.1f)) {
                                    Row(Modifier.align(Alignment.TopCenter).padding(top = 6.dp).height(30.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        DeskUnlockControls(unlockReady, unlockProgress)
                                    }
                                }
                            }
                        }
                    }
                    if (!DeskLyric.locked && hover && (pluginSpec == null || pluginSpec.resizable)) {
                        OverlayResizeHandles(window, minW, minH, ws)
                    }
                }
            }
            if (DeskLyric.locked) body() else WindowDraggableArea { body() }
        }
    }
}

/** 独立插件浮窗宿主（仅渲染未声明 surface 的普通挂件 overlays） */
@Composable
fun ApplicationScope.PluginOverlayWindows(appIcon: androidx.compose.ui.graphics.painter.Painter) {
    Plugins.rev
    PluginExtV4.overlayRev
    PluginExtV4.standaloneOverlays().forEach { spec ->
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
        if (st.visible) key(spec.fullKey) { StandaloneOverlayWindow(appIcon, spec) }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ApplicationScope.StandaloneOverlayWindow(appIcon: androidx.compose.ui.graphics.painter.Painter, spec: PluginExtV4.OverlaySpec) {
    val st = PluginExtV4.overlayState(spec)
    val initPos = remember {
        if (st.x != Int.MIN_VALUE) {
            val scr = screenBoundsAt(Point(st.x + st.width / 2, st.y + st.height / 2))
            val safe = visibleOverlayBounds(Rectangle(st.x, st.y, st.width, st.height), scr, snap = false)
            WindowPosition(safe.x.dp, safe.y.dp)
        } else defaultOverlayPos(st.width, st.height)
    }
    val ws = rememberWindowState(size = DpSize(st.width.dp, st.height.dp), position = initPos)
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
                ws.size = DpSize(spec.defaultWidth.dp, spec.defaultHeight.dp); ws.position = target
                if (target is WindowPosition.Absolute) runCatching { window.setBounds(target.x.value.toInt(), target.y.value.toInt(), spec.defaultWidth, spec.defaultHeight) }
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
            val wDp = ws.size.width.value.toInt().coerceAtLeast(spec.minWidth)
            val hDp = ws.size.height.value.toInt().coerceAtLeast(spec.minHeight)
            val treeState = rememberOverlayTreeState(spec, wDp, hDp)
            val hitMod = if (isWindowsHost && !st.locked && hovered) Modifier.background(overlayHitTint) else Modifier
            val content: @Composable () -> Unit = {
                Box(Modifier.fillMaxSize().then(hitMod)
                    .onPointerEvent(PointerEventType.Enter) { hovered = true }
                    .onPointerEvent(PointerEventType.Exit) { hovered = false }) {
                    if (!treeState.fallback && treeState.tree != null) {
                        PluginOverlayTreeContent(spec, treeState.tree, hovered, st.locked) { act ->
                            dispatchPluginExtAction(spec.pid, act, Keys.nav, spec.id)
                        }
                    }
                    if (spec.resizable && !st.locked && hovered) OverlayResizeHandles(window, spec.minWidth, spec.minHeight, ws)
                }
            }
            if (st.locked) content() else WindowDraggableArea { content() }
        }
    }
}

@Composable
private fun BoxScope.OverlayResizeHandles(
    window: AwtWindow, minWidth: Int, minHeight: Int, ws: androidx.compose.ui.window.WindowState,
) {
    val edge = 6.dp; val corner = 12.dp
    @Composable
    fun Handle(dx: Int, dy: Int, cursor: Int, mod: Modifier) {
        Box(mod.pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(cursor))).pointerInput(dx, dy, minWidth, minHeight) {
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
                    if (dx < 0) { nw = (sw - mx).coerceAtLeast(minWidth); nx = sx + (sw - nw) }
                    if (dx > 0) { nw = (sw + mx).coerceAtLeast(minWidth) }
                    if (dy < 0) { nh = (sh - my).coerceAtLeast(minHeight); ny = sy + (sh - nh) }
                    if (dy > 0) { nh = (sh + my).coerceAtLeast(minHeight) }
                    val scr = screenBoundsAt(Point(nx + nw / 2, ny + nh / 2))
                    val safe = visibleOverlayBounds(Rectangle(nx, ny, nw, nh), scr, snap = true)
                    ws.position = WindowPosition(safe.x.dp, safe.y.dp)
                    ws.size = DpSize(safe.width.dp, safe.height.dp)
                    window.setBounds(safe.x, safe.y, safe.width, safe.height)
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
