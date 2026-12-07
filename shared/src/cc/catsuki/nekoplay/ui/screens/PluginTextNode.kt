package cc.catsuki.nekoplay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

/** text 节点（规范 5.3–5.6）：字体、填充 / 渐变、描边、阴影、同组字号、扫色、实时值、换句动画 */
@Composable
internal fun OverlayTextNode(node: JSONObject, f: OverlayFrame, modifier: Modifier) {
    val key = node.optString("key")
    val tr = node.opt("transition")
    val kind = (tr as? JSONObject)?.optString("type") ?: (tr as? String) ?: "none"
    if (key.isEmpty() || kind == "none") { TextBody(node, f, modifier); return }
    val ms = ((tr as? JSONObject)?.optInt("ms", 220) ?: 220).coerceIn(0, 600)
    AnimatedContent(
        targetState = node, modifier = modifier, contentKey = { it.optString("key") },
        transitionSpec = {
            if (kind == "slideUp") (slideInVertically(tween(ms)) { it / 2 } + fadeIn(tween(ms))) togetherWith (slideOutVertically(tween(ms)) { -it / 2 } + fadeOut(tween(ms)))
            else fadeIn(tween(ms)) togetherWith fadeOut(tween(ms))
        },
    ) { n -> TextBody(n, f, Modifier) }
}

@Composable
private fun TextBody(node: JSONObject, f: OverlayFrame, modifier: Modifier) {
    // 实时值（间奏圆点、播放时间）读平滑时钟：只在显示的文字变了时重组
    val resolved = remember(node, f) { derivedStateOf { resolveText(node, f) } }
    val text = resolved.value ?: return
    val font = node.optJSONObject("font")
    val size = (font?.optDouble("size", Double.NaN)?.takeIf { !it.isNaN() } ?: node.optDouble("size", 14.0)).toFloat().coerceIn(10f, 72f)
    val weight = (font?.optInt("weight", 0)?.takeIf { it > 0 } ?: node.optInt("weight", 600)).coerceIn(100, 900)
    val family = when (font?.optString("family")) {
        "sans" -> FontFamily.SansSerif; "serif" -> FontFamily.Serif; "mono" -> Mono
        else -> Typo.family // 'app' 与暂不支持的系统字体名都跟随应用字体
    }
    val align = node.optString("align", "start")
    val (boxAlign, textAlign) = when (align) {
        "center" -> Alignment.Center to TextAlign.Center
        "end", "right" -> Alignment.CenterEnd to TextAlign.End
        else -> Alignment.CenterStart to TextAlign.Start
    }
    val fill = fillBrush(PluginView.parseFill(node.opt("fill") ?: node.optString("color").ifEmpty { null }), Color.White)
    val strokeSpec = node.optJSONObject("stroke")
    val strokeColor = nodeColor(strokeSpec?.optString("color"), Color(0xCC000000))
    val shadowSpec = node.optJSONObject("shadow")
    val density = LocalDensity.current
    // 阴影的 dx / dy / blur 单位是 dp（5.4），换成像素再交给 Shadow
    val shadow = shadowSpec?.let {
        fun px(k: String, def: Double, lo: Float, hi: Float) = with(density) { it.optDouble(k, def).toFloat().coerceIn(lo, hi).dp.toPx() }
        Shadow(nodeColor(it.optString("color"), Color(0x99000000)), Offset(px("dx", 0.0, -40f, 40f), px("dy", 1.0, -40f, 40f)), px("blur", 2.0, 0f, 40f))
    }
    val maxLines = node.optInt("maxLines", 1).coerceIn(1, 8)
    val overflow = if (node.optString("overflow", "ellipsis") == "ellipsis") TextOverflow.Ellipsis else TextOverflow.Clip
    val strokePx = strokeSpec?.let { with(density) { it.optDouble("width", 2.0).toFloat().coerceIn(0f, 20f).dp.toPx() } } ?: 0f
    val sweep = node.optJSONObject("sweep")
    val sweepFill = sweep?.let { fillBrush(PluginView.parseFill(it.opt("fill")), c.p) }

    BoxWithConstraints(modifier.alpha(alphaOf(node)), contentAlignment = boxAlign) {
        val fit = node.optJSONObject("fit")
        val scale = if (fit != null) fitScale(fit, text, size, weight, family, maxWidth.value, strokePx, f) else 1f
        val style = TextStyle(fontSize = (size * scale).sp, fontWeight = FontWeight(weight), fontFamily = family, textAlign = textAlign)
        // 字形外伸与描边的绘制余量由本体统一留出（#10 的修复对所有样式生效）
        val inset = with(density) { ((size * scale).sp.toPx() * 0.2f + strokePx / 2f).toDp() }
        var lay by remember { mutableStateOf<TextLayoutResult?>(null) }
        Box(Modifier.padding(horizontal = inset), contentAlignment = boxAlign) {
            if (strokePx > 0f) BasicText(text, style = style.copy(color = strokeColor, shadow = shadow, drawStyle = Stroke(strokePx, join = StrokeJoin.Round)),
                maxLines = maxLines, overflow = overflow)
            BasicText(text, style = style.copy(brush = fill, shadow = if (strokePx > 0f) null else shadow), maxLines = maxLines, overflow = overflow, onTextLayout = { lay = it })
            if (sweep != null && sweepFill != null) {
                val line = sweep.opt("line").let { if (it == "current") f.curIdx else (it as? Number)?.toInt() ?: -1 }
                val mode = sweep.optString("mode", "auto")
                // 进度在绘制阶段算：时钟每帧走，只重画这一层（#27）
                BasicText(text, style = style.copy(brush = sweepFill), maxLines = maxLines, overflow = overflow, modifier = Modifier.drawWithContent {
                    val progress = PluginView.sweepProgress(f.lines, line, f.curIdx, f.posMs, mode)
                    if (progress <= 0f) return@drawWithContent
                    if (progress >= 1f) { drawContent(); return@drawWithContent }
                    val lr = lay ?: return@drawWithContent
                    val left = lr.getLineLeft(0); val w = lr.getLineRight(0) - left
                    clipRect(left = -inset.toPx(), right = left + w * progress) { this@drawWithContent.drawContent() }
                })
            }
        }
    }
}

/** 文字：字符串（支持 {{$track.title}} 这类模板），或实时值 { live: 'interlude' | 'position' }；返回 null 表示隐藏 */
private fun resolveText(node: JSONObject, f: OverlayFrame): String? {
    val raw = node.opt("text")
    if (raw is JSONObject) {
        return when (raw.optString("live")) {
            "interlude" -> PluginView.interludeDots(f.lines, f.curIdx, f.posMs, raw.optInt("max", 3).coerceIn(1, 9)).takeIf { it > 0 }?.let { "●".repeat(it) }
            "position" -> PluginView.formatPosition(f.posMs)
            else -> null
        }
    }
    val s = (raw as? String) ?: return null
    return PluginBindings.evalText(s.take(500), f.ctx).takeIf { it.isNotEmpty() }
}

/** 同组字号：按基准字号量一次单行宽度，报告放得下需要的比例，读回组内统一比例 */
@Composable
private fun fitScale(fit: JSONObject, text: String, size: Float, weight: Int, family: FontFamily, maxWidthDp: Float, strokePx: Float, f: OverlayFrame): Float {
    val group = fit.optString("group").ifEmpty { "default" }
    val min = fit.optDouble("min", 0.8).toFloat()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val owner = remember { Any() }
    val need = remember(text, size, weight, family) {
        measurer.measure(text, TextStyle(fontSize = size.sp, fontWeight = FontWeight(weight), fontFamily = family), maxLines = 1,
            constraints = Constraints()).size.width.toFloat()
    }
    // 绘制时两边各留 字号 × 0.2 + 描边一半（见 TextBody 的 inset），缩放 s 后要满足 s × (need + 0.4 × 字号) + 描边 ≤ 可用宽度
    val sizePx = with(density) { size.sp.toPx() }
    val avail = with(density) { maxWidthDp.dp.toPx() } - strokePx
    val ratio = if (need <= 0f) 1f else (avail / (need + 0.4f * sizePx)).coerceIn(0f, 1f)
    SideEffect { f.fits.report(group, owner, ratio) }
    DisposableEffect(group) { onDispose { f.fits.drop(group, owner) } }
    return f.fits.scale(group, min)
}
