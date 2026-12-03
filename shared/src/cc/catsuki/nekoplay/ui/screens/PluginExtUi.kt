package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            .onSuccess { r -> nav?.let { applyPluginResult(it, r) }; Plugins.bump() }
            .onFailure { e -> nav?.let { it.toast = "${e.message}" } }
    }
}

/** 将已启用插件声明在指定分区的设置项自动挂载到设置页（零本体改动） */
fun LazyListScope.pluginSettingsSection(section: String, p: Pal, nav: Nav) {
    PluginExtV4.storeRev
    val items = PluginExtV4.settings(section)
    if (items.isEmpty()) return
    val grouped = items.groupBy { it.pid }
    grouped.forEach { (pid, list) ->
        val pluginName = Plugins.get(pid)?.name ?: pid
        item(key = "v4_sec_h_${section}_$pid") {
            Column(Modifier.padding(top = 18.dp, bottom = 2.dp)) {
                TagRow(pluginName.uppercase(), 10.dp) {}
            }
        }
        list.forEach { spec ->
            val ctx = PluginBindings.Ctx(pid = pid)
            if (!PluginBindings.evalBool(spec.visibleWhen, ctx)) return@forEach
            item(key = "v4_sec_${section}_${pid}_${spec.key}") {
                when (spec.type) {
                    "switch" -> {
                        val def = spec.defaultRaw?.lowercase() == "true"
                        val v = PluginExtV4.readStoreBool(pid, spec.key, def)
                        SwitchRow(spec.title, spec.desc, v) { nv ->
                            PluginExtV4.writeStore(pid, spec.key, nv)
                            if (spec.action.isNotEmpty()) {
                                dispatchPluginExtAction(pid, spec.action, nav, payload = JSONObject().put("key", spec.key).put("value", nv))
                            }
                        }
                    }
                    "slider" -> {
                        val def = spec.defaultRaw?.toFloatOrNull() ?: spec.min
                        val v = PluginExtV4.readStoreFloat(pid, spec.key, def).coerceIn(spec.min, spec.max)
                        SetLine(spec.title, spec.desc) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) {
                                    NSlider(v, spec.min..spec.max, onDone = {
                                        if (spec.action.isNotEmpty()) {
                                            dispatchPluginExtAction(pid, spec.action, nav, payload = JSONObject().put("key", spec.key).put("value", v))
                                        }
                                    }) { nv -> PluginExtV4.writeStore(pid, spec.key, nv) }
                                }
                                Spacer(Modifier.width(10.dp))
                                T(if (spec.step >= 1f) "${v.toInt()}" else "%.2f".format(v), 13, p.p, 700, mono = true)
                            }
                        }
                    }
                    "select" -> if (spec.options.isNotEmpty()) {
                        val def = spec.defaultRaw?.trim('"').orEmpty()
                        val cur = PluginExtV4.readStoreString(pid, spec.key, def)
                        val idx = spec.options.indexOf(cur).coerceAtLeast(0)
                        SetLine(spec.title, spec.desc) {
                            ChipRow(spec.options, idx) { i ->
                                val chosen = spec.options[i]
                                PluginExtV4.writeStore(pid, spec.key, chosen)
                                if (spec.action.isNotEmpty()) {
                                    dispatchPluginExtAction(pid, spec.action, nav, payload = JSONObject().put("key", spec.key).put("value", chosen))
                                }
                            }
                        }
                    }
                    "action" -> NavRow(spec.title, spec.desc, null) {
                        dispatchPluginExtAction(pid, spec.action.ifEmpty { spec.key }, nav)
                    }
                }
            }
        }
    }
}

/** 声明式悬浮窗内容渲染器：60fps 原生驱动歌词与进度绑定，鼠标移开自动跳过底板与工具栏绘制 */
@Composable
fun PluginOverlayContent(spec: PluginExtV4.OverlaySpec, hovered: Boolean, locked: Boolean, onAction: (String) -> Unit) =
    PluginOverlayTreeContent(spec, spec.layout, hovered, locked, onAction)

/** 渲染由 PluginOverlayRuntime 产出的单棵节点树（静态 JSON 与 layout(ctx) 统一入口） */
@Composable
fun PluginOverlayTreeContent(
    spec: PluginExtV4.OverlaySpec, tree: JSONObject, hovered: Boolean, locked: Boolean, onAction: (String) -> Unit,
) {
    PluginExtV4.storeRev
    val st by Engine.state.collectAsState()
    val pos by Engine.position.collectAsState()
    val track = st.current
    val lines by rememberLyricLines(track?.id)
    val l = lines ?: emptyList()
    val offset = track?.let { LyricOffset.of(it.id) } ?: 0L
    val effPos = pos + offset
    val curIdx = remember(l, effPos) { if (l.isEmpty()) -1 else Lrc.indexAt(l, effPos) }
    val curLine = l.getOrNull(curIdx)
    val nextLine = l.getOrNull(curIdx + 1)
    val hasTr = remember(l) { l.any { !it.tr.isNullOrBlank() } }
    val ctx = PluginBindings.Ctx(
        pid = spec.pid, hovered = hovered, locked = locked, playing = st.playing, hasTranslation = hasTr,
        track = track, lyricCurrent = curLine?.text.orEmpty(), lyricNext = nextLine?.text.orEmpty(),
        lyricTranslation = curLine?.tr.orEmpty(),
    )
    OverlayNodeView(tree, ctx, l, curIdx, effPos, onAction, Modifier.fillMaxSize())
}

@Composable
private fun OverlayNodeView(
    node: JSONObject, ctx: PluginBindings.Ctx, lines: List<LyricLine>, curIdx: Int, effPos: Long,
    onAction: (String) -> Unit, modifier: Modifier = Modifier,
) {
    val visExpr = node.optString("visibleWhen")
    if (visExpr.isNotEmpty() && !PluginBindings.evalBool(visExpr, ctx)) return
    val pad = node.optDouble("padding", 0.0).toFloat().coerceAtLeast(0f).dp
    val bgSpec = node.optJSONObject("bgWhen")
    val bgColor = when {
        bgSpec != null && PluginBindings.evalBool(bgSpec.optString("cond"), ctx) -> parseHexColor(bgSpec.optString("color"), Color(0xAA14181F))
        node.has("bg") -> parseHexColor(node.optString("bg"), Color.Transparent)
        else -> Color.Transparent
    }
    val mod = modifier.drawBehind { if (bgColor.alpha > 0f) drawRect(bgColor) }.padding(pad)
    when (node.optString("type").lowercase()) {
        "column" -> Column(mod, verticalArrangement = Arrangement.spacedBy(node.optDouble("gap", 4.0).toFloat().dp)) {
            val arr = node.optJSONArray("children") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { OverlayNodeView(it, ctx, lines, curIdx, effPos, onAction, Modifier.fillMaxWidth()) }
        }
        "row" -> Row(mod, horizontalArrangement = Arrangement.spacedBy(node.optDouble("gap", 6.dp.value.toDouble()).toFloat().dp), verticalAlignment = Alignment.CenterVertically) {
            val arr = node.optJSONArray("children") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { OverlayNodeView(it, ctx, lines, curIdx, effPos, onAction) }
        }
        "spacer" -> Spacer(Modifier.height(node.optDouble("height", 4.0).toFloat().dp).width(node.optDouble("width", 4.0).toFloat().dp))
        "toolbar" -> Row(mod.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            val items = node.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                if (!PluginBindings.evalBool(it.optString("visibleWhen"), ctx)) continue
                val act = it.optString("action")
                val active = it.optString("activeWhen").takeIf { e -> e.isNotEmpty() }?.let { e -> PluginBindings.evalBool(e, ctx) } ?: false
                val label = PluginBindings.evalText(it.optString("label"), ctx)
                Box(Modifier.height(26.dp).padding(horizontal = 3.dp).background(if (active) c.p.copy(alpha = .35f) else Color.Transparent)
                    .press(.92f) { onAction(act) }.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                    T(label, 11, Color.White, 700, mono = true)
                }
            }
        }
        "text" -> {
            val txt = PluginBindings.evalText(node.optString("text"), ctx)
            val sz = node.optDouble("size", 14.0).toFloat().coerceIn(10f, 72f)
            val col = parseHexColor(node.optString("color"), Color.White)
            T(txt, sz.toInt(), col, node.optInt("weight", 600), lines = node.optInt("maxLines", 1))
        }
        "lyricline" -> OverlayLyricLine(node, ctx, lines, curIdx, effPos, mod)
        else -> Box(mod) {
            val arr = node.optJSONArray("children") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { OverlayNodeView(it, ctx, lines, curIdx, effPos, onAction) }
        }
    }
}

@Composable
private fun OverlayLyricLine(
    node: JSONObject, ctx: PluginBindings.Ctx, lines: List<LyricLine>, curIdx: Int, effPos: Long, modifier: Modifier,
) {
    val bind = node.optString("bind", "\$lyric.current")
    val targetIdx = when (bind) {
        "\$lyric.current" -> curIdx
        "\$lyric.next" -> curIdx + 1
        "\$lyric.slot(even)" -> PluginBindings.lyricSlotIndex(curIdx, lines.size, 0) ?: -1
        "\$lyric.slot(odd)" -> PluginBindings.lyricSlotIndex(curIdx, lines.size, 1) ?: -1
        else -> curIdx
    }
    val line = lines.getOrNull(targetIdx)
    val isActive = targetIdx == curIdx && line != null
    val text = when (bind) {
        "\$lyric.translation" -> lines.getOrNull(curIdx)?.tr.orEmpty()
        else -> line?.text.orEmpty()
    }.ifEmpty { if (bind == "\$lyric.current" && lines.isEmpty()) ctx.track?.title.orEmpty() else "" }
    if (text.isEmpty()) { Spacer(Modifier.height(4.dp)); return }
    val sizeSp = node.optDouble("size", 28.0).toFloat().coerceIn(12f, 72f)
    val bold = node.optBoolean("bold", true)
    val stroke = node.optBoolean("stroke", true)
    val karaoke = node.optBoolean("karaoke", true) && isActive
    val wordsOnly = node.optBoolean("karaokeWordsOnly", false)
    val baseColor = parseHexColor(node.optString("color"), Color.White)
    val activeColor = parseHexColor(node.optString("activeColor"), c.p)
    val strokeColor = parseHexColor(node.optString("strokeColor"), Color(0xCC000000))
    val align = when (node.optString("align").lowercase()) {
        "start", "left" -> Alignment.CenterStart to TextAlign.Start
        "end", "right" -> Alignment.CenterEnd to TextAlign.End
        else -> Alignment.Center to TextAlign.Center
    }
    val style = TextStyle(fontSize = sizeSp.sp, fontWeight = FontWeight(if (bold) 800 else 500), fontFamily = Typo.family, textAlign = align.second)
    val strokePx = sizeSp * 0.24f
    val inkInset = with(LocalDensity.current) { (sizeSp.sp.toPx() * 0.2f + if (stroke) strokePx / 2f else 0f).toDp() }
    val nextT = lines.getOrNull(targetIdx + 1)?.t ?: ((line?.t ?: 0L) + 4000L)
    val progress = if (karaoke) PluginBindings.wordProgress(line, effPos, nextT, wordsOnly) else 0f
    var lay by remember { mutableStateOf<TextLayoutResult?>(null) }
    Box(modifier.fillMaxWidth().padding(horizontal = inkInset), contentAlignment = align.first) {
        if (stroke) BasicText(text, style = style.copy(color = strokeColor, drawStyle = Stroke(strokePx, join = StrokeJoin.Round)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicText(text, style = style.copy(color = baseColor), maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = { lay = it })
        if (karaoke && progress > 0f) {
            BasicText(text, style = style.copy(color = activeColor), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.drawWithContent {
                if (progress >= 1f) { drawContent(); return@drawWithContent }
                val lr = lay ?: return@drawWithContent
                val left = lr.getLineLeft(0); val w = lr.getLineRight(0) - left
                clipRect(left = -inkInset.roundToPx().toFloat(), right = left + w * progress) { this@drawWithContent.drawContent() }
            })
        }
    }
}

private fun parseHexColor(raw: String, fallback: Color): Color {
    val s = raw.trim().removePrefix("#")
    if (s.isEmpty()) return fallback
    val n = s.toLongOrNull(16) ?: return fallback
    return when (s.length) {
        6 -> Color((0xFF000000L or n).toInt())
        8 -> Color(n.toInt())
        else -> fallback
    }
}
