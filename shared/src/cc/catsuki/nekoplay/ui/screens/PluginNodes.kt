package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.json.JSONArray
import org.json.JSONObject

/**
 * 声明式页面的原生控件（Plugin API v2 + v3）。
 * 带值的控件（switch / slider / select / input）把用户选的值放进 payload.value 再派发 onAction。
 */
private fun withValue(payload: JSONObject?, v: Any): JSONObject = JSONObject((payload ?: JSONObject()).toString()).put("value", v)
private fun JSONArray.objs() = (0 until length()).mapNotNull { optJSONObject(it) }

@Composable private fun Children(node: JSONObject, pid: String, dispatch: (String, JSONObject?) -> Unit) {
    val ch = node.optJSONArray("children") ?: return
    for (i in 0 until ch.length()) ch.optJSONObject(i)?.let { PluginNodeView(it, pid, dispatch) }
}

@Composable private fun Label(node: JSONObject) {
    val l = node.optString("label")
    if (l.isNotEmpty()) T(l, 14, w = 700)
    node.optString("sub").takeIf { it.isNotEmpty() }?.let { T(it, 12, c.s, lines = 3, lh = 1.4f) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun PluginNodeView(node: JSONObject, pid: String, dispatch: (String, JSONObject?) -> Unit) {
    val p = c
    val nav = LocalNav.current
    val pad = node.optInt("pad", 0).coerceIn(0, 48).dp
    val gap = node.optInt("gap", 8).coerceIn(0, 32).dp
    val act = node.optString("action").takeIf { it.isNotEmpty() }
    val payload = node.optJSONObject("payload")
    val clickMod = if (act != null) Modifier.press { dispatch(act, payload) } else Modifier
    when (node.optString("type", "column").lowercase()) {
        "column" -> Column(Modifier.fillMaxWidth().then(clickMod).padding(pad), verticalArrangement = Arrangement.spacedBy(gap)) { Children(node, pid, dispatch) }
        "flow" -> FlowRow(Modifier.fillMaxWidth().then(clickMod).padding(pad), horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
            Children(node, pid, dispatch)
        }
        "row" -> {
            val children = node.optJSONArray("children") ?: JSONArray()
            val hasGrow = children.objs().any { it.optBoolean("grow") }
            // 不含 grow 子项时默认自动换行，避免窄屏被裁切；wrap: false 强制单行
            if (if (node.has("wrap")) node.optBoolean("wrap") else !hasGrow) {
                FlowRow(Modifier.fillMaxWidth().then(clickMod).padding(pad), horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                    Children(node, pid, dispatch)
                }
            } else Row(Modifier.fillMaxWidth().then(clickMod).padding(pad), horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                children.objs().forEach { Box(if (it.optBoolean("grow")) Modifier.weight(1f) else Modifier) { PluginNodeView(it, pid, dispatch) } }
            }
        }
        "card" -> Column(Modifier.fillMaxWidth().cascadeEnter().background(p.sheet.copy(alpha = 0.85f)).nbf(1.dp, p.l2).then(clickMod).padding(if (pad.value > 0) pad else 14.dp),
            verticalArrangement = Arrangement.spacedBy(gap)) { Children(node, pid, dispatch) }
        "tag" -> Tag(node.optString("text"))
        "text" -> T(node.optString("text"), node.optInt("size", 14).coerceIn(10, 36),
            when (node.optString("tone")) { "primary" -> p.p; "sub" -> p.s; "bad" -> p.bad; else -> p.k },
            node.optInt("weight", 500).coerceIn(400, 900), lines = node.optInt("lines", 10).coerceIn(1, 30), mono = node.optBoolean("mono", false), lh = 1.45f)
        "button" -> {
            val primary = node.optBoolean("primary", false)
            // input：点按钮先弹输入框（如 API Key、模型名），确认后把输入值放进 payload.value 再派发
            val inp = node.optJSONObject("input")
            Box(Modifier.press {
                act?.let { a ->
                    if (inp == null) dispatch(a, payload)
                    else nav.input = InputSpec(inp.optString("title", "输入"), inp.optString("hint")) { v -> dispatch(a, withValue(payload, v)) }
                }
            }.then(if (primary) Modifier.background(p.p) else Modifier.nbf(1.dp, p.k)).padding(horizontal = 14.dp, vertical = 8.dp)) {
                T(node.optString("text", "按钮"), 12, if (primary) Color.White else p.k, 700, lines = 2, lh = 1.3f)
            }
        }
        "cover" -> {
            val u = node.optString("url").takeIf { it.isNotEmpty() }
            val sz = node.optInt("size", 64).coerceIn(28, 280).dp
            val rk = node.optString("revealKey").takeIf { it.isNotEmpty() }
            if (rk != null) CoverRevealSwitch(u, sz, node.optString("title"), revealKey = rk, forceCfg = if (node.optBoolean("geomPreview")) MotionEffects.geom ?: GeomRevealConfig() else null)
            else Box(clickMod) { Cover(u, sz, node.optString("title"), border = true) }
        }
        "divider" -> Rule()
        "spacer" -> Spacer(Modifier.height(node.optInt("size", 12).coerceIn(2, 64).dp))
        // ---------- v3 ----------
        "switch" -> {
            var on by remember(node.optBoolean("value")) { mutableStateOf(node.optBoolean("value")) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Label(node) }
                NSwitch(on) { v -> on = v; act?.let { dispatch(it, withValue(payload, v)) } }
            }
        }
        "slider" -> {
            val min = node.optDouble("min", 0.0).toFloat(); val max = node.optDouble("max", 1.0).toFloat().let { if (it <= min) min + 1f else it }
            val step = node.optDouble("step", 0.0).toFloat()
            var v by remember(node.optDouble("value")) { mutableFloatStateOf(node.optDouble("value", min.toDouble()).toFloat().coerceIn(min, max)) }
            fun snap(x: Float) = if (step > 0f) (min + kotlin.math.round((x - min) / step) * step).coerceIn(min, max) else x
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Label(node) }
                    val num = if (step >= 1f || step == 0f && max - min > 10f) v.toInt().toString() else ((v * 100).toInt() / 100f).toString()
                    T(num + node.optString("unit"), 13, p.s, mono = true)
                }
                NSlider(v, min..max, onDone = { act?.let { dispatch(it, withValue(payload, if (step >= 1f) v.toInt() else v.toDouble())) } }) { v = snap(it) }
            }
        }
        "select" -> {
            val opts = node.optJSONArray("options") ?: JSONArray()
            val values = (0 until opts.length()).map { i -> opts.optJSONObject(i)?.optString("value") ?: opts.optString(i) }
            val labels = (0 until opts.length()).map { i -> opts.optJSONObject(i)?.let { it.optString("label", it.optString("value")) } ?: opts.optString(i) }
            var sel by remember(node.optString("value")) { mutableIntStateOf(values.indexOf(node.optString("value")).coerceAtLeast(0)) }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(node)
                ChipRow(labels, sel) { i -> sel = i; act?.let { dispatch(it, withValue(payload, values[i])) } }
            }
        }
        "input" -> {
            var text by remember(node.optString("value")) { mutableStateOf(node.optString("value")) }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(node)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).height(44.dp).nbf(1.dp, p.k).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) T(node.optString("hint"), 13, p.s, mono = true)
                        BasicTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
                            textStyle = TextStyle(color = p.k, fontSize = 13.sp, fontFamily = Mono), cursorBrush = SolidColor(p.p))
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlineBtn(node.optString("submit", "确定"), height = 44.dp, size = 14, pad = 14.dp) { act?.let { dispatch(it, withValue(payload, text)) } }
                }
            }
        }
        "image" -> {
            val ratio = node.optDouble("aspect", 1.6).toFloat().coerceIn(0.3f, 4f)
            Box(Modifier.fillMaxWidth().aspectRatio(ratio).clipToBounds().background(p.l3).nbf(1.dp, p.l2).then(clickMod)) {
                AsyncImage(node.optString("url"), node.optString("alt").ifEmpty { null }, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            }
        }
        "item" -> Row(Modifier.fillMaxWidth().bottomLine().then(clickMod).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            node.optString("cover").takeIf { it.isNotEmpty() }?.let { Cover(it, 48.dp, node.optString("title")); Spacer(Modifier.width(12.dp)) }
                ?: node.optString("icon").takeIf { it.isNotEmpty() }?.let { IconCover(pluginIcon(it), 48.dp, iconSize = 20.dp); Spacer(Modifier.width(12.dp)) }
            Column(Modifier.weight(1f)) {
                T(node.optString("title"), 15, w = 700, lines = 2)
                node.optString("sub").takeIf { it.isNotEmpty() }?.let { T(it, 12, p.s, lines = 3, lh = 1.4f) }
            }
            node.optString("trailing").takeIf { it.isNotEmpty() }?.let { Spacer(Modifier.width(10.dp)); T(it, 12, p.s, mono = true) }
            if (act != null) { Spacer(Modifier.width(6.dp)); NIcon(NIcons.chevronRight, 14.dp, p.s) }
        }
        "progress" -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Label(node)
            val f = node.optDouble("value", 0.0).toFloat().coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(6.dp).nbf(1.dp, p.k)) { Box(Modifier.fillMaxHeight().fillMaxWidth(f).background(p.p)) }
        }
        // 曲目列表：点一首直接从这首开始播放整列（用户主动操作，不需要 player.control 权限）；长按出曲目菜单
        "tracks" -> {
            val src = Plugins.get(pid)
            val list = remember(node.toString()) { (node.optJSONArray("tracks") ?: JSONArray()).objs().take(500).mapNotNull { o -> src?.let { PluginBridge.trackFrom(it, o) } } }
            val cur by Engine.state.collectAsState()
            Column(Modifier.fillMaxWidth()) {
                list.forEachIndexed { i, t ->
                    TrackRow(t, cur.current?.id == t.id, onLong = { trackActions(nav, t) }) {
                        if (act != null) dispatch(act, withValue(payload, i)) else Engine.playList(list, i)
                    }
                }
            }
        }
    }
}

/** 插件入口 / 控件的图标：内置图标名（home、disc、chart…），或直接给一段图标路径数据（与内置图标同格式） */
fun pluginIcon(name: String): String = when (name.lowercase()) {
    "home" -> NIcons.home; "library" -> NIcons.library; "search" -> NIcons.search; "radio" -> NIcons.radio; "chart" -> NIcons.chart
    "disc", "" -> NIcons.disc; "heart" -> NIcons.heartLine; "clock" -> NIcons.clock; "moon" -> NIcons.moon; "cloud" -> NIcons.cloud
    "download" -> NIcons.download; "user" -> NIcons.user; "gear", "settings" -> NIcons.gear; "image" -> NIcons.image; "comment" -> NIcons.comment
    "queue", "list" -> NIcons.queue; "play" -> NIcons.play; "folder" -> NIcons.folder; "send" -> NIcons.send; "plus" -> NIcons.plus
    else -> if (Regex("""^[a-z][0-9.]*\|M""").containsMatchIn(name)) name else NIcons.disc
}
