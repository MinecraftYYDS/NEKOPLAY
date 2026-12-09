package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val extUiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** 派发插件扩展动作：优先执行内置命令（player.* / overlay.* / lyric.offset:*），否则回调插件 onAction */
fun dispatchPluginExtAction(pid: String, action: String, nav: Nav? = null, overlayId: String = "", payload: JSONObject = JSONObject()) {
    if (action.isEmpty()) return
    if (PluginExtV4.runBuiltinCommand(action, pid, overlayId)) return
    extUiScope.launch {
        runCatching { Plugins.dispatchMenuAction(pid, action, payload) }
            .onSuccess { r -> nav?.let { applyPluginResult(it, r, pid) }; Plugins.bump() }
            .onFailure { e -> nav?.let { it.toast = "${e.message}" } }
    }
}

/**
 * 一帧里节点需要的播放数据：渲染器逐帧读它，不回调 JS。
 * [clock] 是平滑后的歌词时间；扫色在绘制阶段读 [posMs]，只重画不重组（#27）
 */
internal class OverlayFrame(
    val ctx: PluginBindings.Ctx, val lines: List<LyricLine>, val curIdx: Int, val clock: LongState,
    val onAction: (String) -> Unit, val fits: FitGroups,
) { val posMs: Long get() = clock.longValue }

/** 同组自适应字号（5.5）的登记处：每个 text 报告自己放得下需要的比例，组内取最小 */
internal class FitGroups {
    private val ratios = mutableStateMapOf<String, Map<Any, Float>>()
    fun report(group: String, owner: Any, ratio: Float) {
        val cur = ratios[group].orEmpty()
        if (cur[owner] != ratio) ratios[group] = cur + (owner to ratio)
    }
    fun drop(group: String, owner: Any) { ratios[group]?.let { ratios[group] = it - owner } }
    fun scale(group: String, min: Float): Float = PluginView.fitScale(ratios[group].orEmpty().values, min)
}

/** 每棵新树一个序号，同组字号按它重新登记（只在界面线程改） */
private var treeSeq = 0L

/** 窗口宿主用的入口：渲染 PluginOverlayRuntime 产出的一棵节点树（PluginOverlayHost 调用） */
@Composable
fun PluginOverlayTreeContent(spec: PluginExtV4.OverlaySpec, tree: JSONObject, hovered: Boolean, locked: Boolean, onAction: (String) -> Unit) {
    val state = remember(tree) { OverlayTreeState(tree, rev = ++treeSeq) }
    PluginOverlayTree(state, spec.pid, hovered, locked, onAction, Modifier.fillMaxSize())
}

/** 画面插件渲染入口（规范 5.3–5.6）：tree 为 null 或已降级时不画 */
@Composable
fun PluginOverlayTree(state: OverlayTreeState, pid: String, hovered: Boolean, locked: Boolean, onAction: (String) -> Unit, modifier: Modifier) {
    val tree = state.tree
    if (tree == null || state.fallback) return
    PluginExtV4.storeRev
    val st by Engine.state.collectAsState()
    val track = st.current
    val lines = rememberLyricLines(track?.id).value.orEmpty()
    // 和经典桌面歌词同一个时钟：采样之间按帧插值，扫色不再一格一格跳（#27）；只有换句才重组
    val now = rememberLyricNow(track?.id, st.playing, track?.let { LyricOffset.of(it.id) } ?: 0L, smooth = remember(tree) { PluginView.usesClock(tree) })
    val curIdx by remember(lines) { derivedStateOf { now.longValue.let { p -> if (lines.isEmpty() || p < lines[0].t) -1 else Lrc.indexAt(lines, p) } } }
    val cur = lines.getOrNull(curIdx)
    val ctx = PluginBindings.Ctx(
        pid = pid, hovered = hovered, locked = locked, playing = st.playing, hasTranslation = remember(lines) { lines.any { !it.tr.isNullOrBlank() } },
        track = track, lyricCurrent = cur?.text.orEmpty(), lyricNext = lines.getOrNull(curIdx + 1)?.text.orEmpty(), lyricTranslation = cur?.tr.orEmpty(),
    )
    val fits = remember(state.rev) { FitGroups() }
    OverlayNodeView(tree, OverlayFrame(ctx, lines, curIdx, now, onAction, fits), modifier)
}

@Composable
internal fun OverlayNodeView(node: JSONObject, f: OverlayFrame, modifier: Modifier = Modifier) {
    val visExpr = node.optString("visibleWhen")
    if (visExpr.isNotEmpty() && !PluginBindings.evalBool(visExpr, f.ctx)) return
    val bg = node.optJSONObject("bgWhen")?.takeIf { PluginBindings.evalBool(it.optString("cond"), f.ctx) }?.optString("color") ?: node.optString("bg")
    val bgColor = if (bg.isNotEmpty()) nodeColor(bg, Color.Transparent) else Color.Transparent
    val mod = modifier.sized(node).drawBehind { if (bgColor.alpha > 0f) drawRect(bgColor) }.padding(dp(node, "padding"))
    when (node.optString("type").lowercase()) {
        "column" -> Column(mod, verticalArrangement = vArrangement(node), horizontalAlignment = crossH(node.optString("align"))) {
            children(node).forEach { c -> OverlayNodeView(c, f, if (c.has("weight")) Modifier.weight(weightOf(c)) else Modifier.fillMaxWidth()) }
        }
        "row" -> Row(mod, horizontalArrangement = hArrangement(node), verticalAlignment = crossV(node.optString("align"))) {
            children(node).forEach { c -> OverlayNodeView(c, f, if (c.has("weight")) Modifier.weight(weightOf(c)) else Modifier) }
        }
        "spacer" -> Spacer(modifier.height(dp(node, "h", dp(node, "height", 4.dp))).width(dp(node, "w", dp(node, "width", 4.dp))))
        "rect" -> {
            val fill = fillBrush(PluginView.parseFill(node.opt("fill")), Color.Transparent)
            Box(mod.alpha(alphaOf(node)).clip(RoundedCornerShape(dp(node, "radius"))).background(fill))
        }
        "toolbar" -> OverlayToolbar(node, f, mod)
        "text" -> OverlayTextNode(node, f, mod)
        "lyricline" -> {
            // v4 首版在第一句之前也把第一句当作当前句显示，别名保持这个行为
            val cur = if (f.lines.isNotEmpty()) maxOf(f.curIdx, 0) else f.curIdx
            val expanded = PluginView.expandLyricLine(node, f.lines, cur, f.ctx.track?.title.orEmpty())
            if (expanded == null) Spacer(Modifier.height(4.dp)) else OverlayTextNode(expanded, f, mod)
        }
        else -> Box(mod, contentAlignment = boxAlign(node.optString("align"))) { children(node).forEach { OverlayNodeView(it, f) } }
    }
}

@Composable private fun OverlayToolbar(node: JSONObject, f: OverlayFrame, mod: Modifier) {
    // 按钮文字默认白色；toolbar 和单个按钮都可以写 color（颜色或主题变量，能力名 view.toolbarColor）
    val barColor = nodeColor(node.optString("color"), Color.White)
    Row(mod.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        for (it in children(node, "items")) {
            if (!PluginBindings.evalBool(it.optString("visibleWhen"), f.ctx)) continue
            val act = it.optString("action")
            val active = it.optString("activeWhen").takeIf { e -> e.isNotEmpty() }?.let { e -> PluginBindings.evalBool(e, f.ctx) } ?: false
            val enabled = PluginBindings.evalBool(it.optString("enabledWhen"), f.ctx)
            val label = PluginBindings.evalText(it.optString("label"), f.ctx)
            val base = Modifier.height(26.dp).padding(horizontal = 3.dp).background(if (active) c.p.copy(alpha = .35f) else Color.Transparent)
            Box((if (enabled) base.press(.92f) { f.onAction(act) } else base.alpha(.35f)).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                T(label, 11, nodeColor(it.optString("color"), barColor), 700, mono = true)
            }
        }
    }
}

// ---------- 小工具 ----------

internal fun children(node: JSONObject, key: String = "children"): List<JSONObject> {
    val arr = node.optJSONArray(key) ?: JSONArray()
    return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
}

internal fun dp(node: JSONObject, key: String, def: androidx.compose.ui.unit.Dp = 0.dp) =
    node.optDouble(key, Double.NaN).takeIf { !it.isNaN() }?.toFloat()?.coerceIn(0f, 4000f)?.dp ?: def

internal fun alphaOf(node: JSONObject) = node.optDouble("alpha", 1.0).toFloat().coerceIn(0f, 1f)
private fun weightOf(node: JSONObject) = node.optDouble("weight", 1.0).toFloat().coerceIn(0.01f, 100f)

private fun Modifier.sized(node: JSONObject): Modifier {
    var m = this
    if (node.has("w")) m = m.width(dp(node, "w"))
    if (node.has("h")) m = m.height(dp(node, "h"))
    return m
}

private fun vArrangement(node: JSONObject): Arrangement.Vertical {
    val gap = dp(node, "gap", 4.dp)
    return when (node.optString("justify")) {
        "between" -> Arrangement.SpaceBetween
        "center" -> Arrangement.spacedBy(gap, Alignment.CenterVertically)
        "end" -> Arrangement.spacedBy(gap, Alignment.Bottom)
        else -> Arrangement.spacedBy(gap)
    }
}

private fun hArrangement(node: JSONObject): Arrangement.Horizontal {
    val gap = dp(node, "gap", 6.dp)
    return when (node.optString("justify")) {
        "between" -> Arrangement.SpaceBetween
        "center" -> Arrangement.spacedBy(gap, Alignment.CenterHorizontally)
        "end" -> Arrangement.spacedBy(gap, Alignment.End)
        else -> Arrangement.spacedBy(gap)
    }
}

private fun crossH(a: String) = when (a) { "center" -> Alignment.CenterHorizontally; "end" -> Alignment.End; else -> Alignment.Start }
private fun crossV(a: String) = when (a) { "start" -> Alignment.Top; "end" -> Alignment.Bottom; else -> Alignment.CenterVertically }
private fun boxAlign(a: String) = when (a) {
    "topStart" -> Alignment.TopStart; "top", "topCenter" -> Alignment.TopCenter; "topEnd" -> Alignment.TopEnd
    "start", "centerStart" -> Alignment.CenterStart; "end", "centerEnd" -> Alignment.CenterEnd
    "bottomStart" -> Alignment.BottomStart; "bottom", "bottomCenter" -> Alignment.BottomCenter; "bottomEnd" -> Alignment.BottomEnd
    else -> Alignment.Center
}

/** 颜色：十六进制（#RRGGBB / #RRGGBBAA）或主题变量 */
@Composable internal fun nodeColor(raw: String?, fallback: Color): Color {
    val p = c
    return when (raw?.trim()) {
        null, "" -> fallback
        "\$accent" -> p.p; "\$k" -> p.k; "\$s" -> p.s; "\$l1" -> p.l1; "\$l2" -> p.l2; "\$l3" -> p.l3
        "\$bg" -> p.page; "\$sheet" -> p.sheet; "\$bad" -> p.bad
        else -> PluginView.parseRgba(raw)?.let { Color(it.toInt()) } ?: fallback
    }
}

/** 填充 → Brush：单色或上下 / 左右渐变 */
@Composable internal fun fillBrush(fill: PluginView.Fill?, fallback: Color): Brush {
    val cs = fill?.colors?.map { nodeColor(it, fallback) } ?: return androidx.compose.ui.graphics.SolidColor(fallback)
    return when {
        cs.size == 1 -> androidx.compose.ui.graphics.SolidColor(cs[0])
        fill.horizontal -> Brush.horizontalGradient(cs)
        else -> Brush.verticalGradient(cs)
    }
}
