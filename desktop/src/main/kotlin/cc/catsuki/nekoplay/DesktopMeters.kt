package cc.catsuki.nekoplay

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState

/** 仪表条窗口：吸附在当前屏幕的上 / 下边缘、铺满宽度、置顶、不抢焦点（MiniMeters 式） */
@Composable
fun ApplicationScope.MeterBarWindow(appIcon: androidx.compose.ui.graphics.painter.Painter) {
    val screen = remember { java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }
    val h = MeterBar.height
    val y = if (MeterBar.bottom) screen.y + screen.height - h else screen.y
    val ws = rememberWindowState(size = DpSize(screen.width.dp, h.dp), position = WindowPosition(screen.x.dp, y.dp))
    LaunchedEffect(h, MeterBar.bottom) {
        ws.size = DpSize(screen.width.dp, h.dp)
        ws.position = WindowPosition(screen.x.dp, (if (MeterBar.bottom) screen.y + screen.height - h else screen.y).dp)
    }
    Window(onCloseRequest = { MeterBar.show(false) }, state = ws, title = "NEKOPLAY Meters", icon = appIcon, undecorated = true,
        alwaysOnTop = true, focusable = false, resizable = false) {
        LaunchedEffect(Unit) { ClickThrough.hideFromTaskbar(window) }
        NekoTheme {
            val specs = Meters.specs()
            val presets = Meters.presets()
            val preset = presets.firstOrNull { it.key == MeterBar.preset } ?: presets.firstOrNull()
            ContextMenuArea(items = {
                presets.map { pr -> ContextMenuItem((if (pr.key == preset?.key) "✓ " else "    ") + pr.title) { MeterBar.choose(pr.key) } } + listOfNotNull(
                    preset?.let { pr -> ContextMenuItem("    恢复默认宽度") { MeterBar.resetWeights(pr); MeterBar.choose(""); MeterBar.choose(pr.key) } },
                    ContextMenuItem(if (MeterBar.bottom) "    吸附到屏幕顶部" else "    吸附到屏幕底部") { MeterBar.dock(!MeterBar.bottom) },
                    ContextMenuItem("    关闭仪表条") { MeterBar.show(false) },
                )
            }) {
                Box(Modifier.fillMaxSize().background(c.page)) {
                    if (preset == null) T(tr("没有启用仪表插件：到 设置 → 插件 导入一个 @type meter 插件"), 12, c.s, modifier = Modifier.align(Alignment.Center))
                    else key(preset.key) { MeterBarView(preset, specs, Modifier.fillMaxSize().padding(bottom = if (MeterBar.bottom) 0.dp else 4.dp, top = if (MeterBar.bottom) 4.dp else 0.dp)) }
                    // 贴着屏幕内侧的那条边：上下拖调高度
                    var drag by remember { mutableFloatStateOf(0f) }
                    Box(Modifier.fillMaxWidth().height(5.dp).align(if (MeterBar.bottom) Alignment.TopCenter else Alignment.BottomCenter)
                        .background(c.l2).pointerInput(MeterBar.bottom) {
                            detectVerticalDragGestures(onDragEnd = { MeterBar.resize(MeterBar.height + drag.toInt()); drag = 0f }) { _, dy ->
                                drag += if (MeterBar.bottom) -dy / density else dy / density
                            }
                        })
                }
            }
        }
    }
}
