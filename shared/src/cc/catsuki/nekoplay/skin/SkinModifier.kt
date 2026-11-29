package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 将 SkinShape 转换为 Compose Shape（支持圆角与 45° 切角、四角独立半径） */
fun SkinShape?.toComposeShape(): Shape {
    if (this == null) return RectangleShape
    if (tl <= 0f && tr <= 0f && br <= 0f && bl <= 0f) return RectangleShape
    return if (isCut) CutCornerShape(tl.dp, tr.dp, br.dp, bl.dp)
    else RoundedCornerShape(tl.dp, tr.dp, br.dp, bl.dp)
}

/** 根据角度与色标生成线性渐变 Brush */
internal fun skinGradientBrush(colors: List<Color>, angleDeg: Float, size: Size): Brush {
    if (colors.size < 2) return Brush.linearGradient(listOf(colors.firstOrNull() ?: Color.Transparent, colors.firstOrNull() ?: Color.Transparent))
    val rad = angleDeg * PI / 180.0
    val dx = cos(rad).toFloat()
    val dy = sin(rad).toFloat()
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val len = kotlin.math.hypot(size.width.toDouble(), size.height.toDouble()).toFloat() * 0.5f
    return Brush.linearGradient(colors, Offset(cx - dx * len, cy - dy * len), Offset(cx + dx * len, cy + dy * len))
}

/** 绘制精细边框：支持 6 种模式（none / solid / dashed / double / glow / glassRim）及四边独立开关 */
@Composable fun Modifier.skinBorder(
    border: SkinBorder?,
    shape: SkinShape? = null,
    pal: Pal = c,
    colorOverride: String? = null,
    colorValue: Color? = null,
): Modifier {
    if (border == null || border.mode == SkinBorderMode.None || border.widthDp <= 0f || !border.anySide) return this
    val col = colorValue ?: SkinPack.resolveColor(colorOverride ?: border.color, pal, pal.k.copy(alpha = 0.35f))
    val s = shape.toComposeShape()
    if (border.allSides && border.mode == SkinBorderMode.Solid) {
        return this.border(border.widthDp.dp, col, s)
    }
    val wDp = border.widthDp
    return this.drawWithContent {
        drawContent()
        val strokePx = wDp.dp.toPx()
        val half = strokePx * 0.5f
        val r = if (shape != null && !shape.isCut && shape.isUniform) shape.tl.dp.toPx().coerceAtMost(minOf(size.width, size.height) * 0.5f) else 0f
        if (!border.allSides) {
            val eff = if (border.mode == SkinBorderMode.Dashed) PathEffect.dashPathEffect(floatArrayOf(strokePx * 4f, strokePx * 3f), 0f) else null
            fun seg(a: Offset, b: Offset, c0: Color, sw: Float) = drawLine(c0, a, b, strokeWidth = sw, pathEffect = eff)
            fun drawSide(a: Offset, b: Offset, nx: Float, ny: Float) {
                when (border.mode) {
                    SkinBorderMode.Double -> {
                        val gap = strokePx * 1.4f
                        seg(a, b, col, strokePx * 0.6f)
                        seg(Offset(a.x + nx * gap, a.y + ny * gap), Offset(b.x + nx * gap, b.y + ny * gap), col.copy(alpha = col.alpha * 0.7f), strokePx * 0.6f)
                    }
                    SkinBorderMode.Glow -> {
                        seg(a, b, col.copy(alpha = col.alpha * 0.28f), strokePx * 3.2f)
                        seg(a, b, col, strokePx)
                    }
                    SkinBorderMode.GlassRim -> {
                        seg(a, b, Color.White.copy(alpha = if (pal.dark) 0.16f else 0.65f), strokePx)
                        seg(Offset(a.x + nx * strokePx, a.y + ny * strokePx), Offset(b.x + nx * strokePx, b.y + ny * strokePx), col.copy(alpha = col.alpha * 0.45f), strokePx * 0.7f)
                    }
                    else -> seg(a, b, col, strokePx)
                }
            }
            if (border.top) drawSide(Offset(0f, half), Offset(size.width, half), 0f, 1f)
            if (border.bottom) drawSide(Offset(0f, size.height - half), Offset(size.width, size.height - half), 0f, -1f)
            if (border.left) drawSide(Offset(half, 0f), Offset(half, size.height), 1f, 0f)
            if (border.right) drawSide(Offset(size.width - half, 0f), Offset(size.width - half, size.height), -1f, 0f)
        } else {
            val halfPx = strokePx * 0.5f
            fun drawShapeStroke(c0: Color, sw: Float, insetPx: Float = halfPx, eff: PathEffect? = null) {
                val w = size.width - insetPx * 2f
                val h = size.height - insetPx * 2f
                if (w <= 1f || h <= 1f) return
                inset(insetPx) {
                    val out = s.createOutline(this.size, layoutDirection, this)
                    drawOutline(out, color = c0, style = Stroke(sw, pathEffect = eff))
                }
            }
            when (border.mode) {
                SkinBorderMode.Dashed -> drawShapeStroke(col, strokePx, eff = PathEffect.dashPathEffect(floatArrayOf(strokePx * 4f, strokePx * 3f), 0f))
                SkinBorderMode.Double -> {
                    val sw = strokePx * 0.6f
                    drawShapeStroke(col, sw, insetPx = sw * 0.5f)
                    drawShapeStroke(col.copy(alpha = col.alpha * 0.7f), sw, insetPx = strokePx * 2.1f)
                }
                SkinBorderMode.Glow -> {
                    drawShapeStroke(col.copy(alpha = col.alpha * 0.28f), strokePx * 3.0f, insetPx = strokePx * 0.8f)
                    drawShapeStroke(col, strokePx, insetPx = halfPx)
                }
                SkinBorderMode.GlassRim -> {
                    val topCol = Color.White.copy(alpha = if (pal.dark) 0.22f else 0.78f)
                    val rimBrush = Brush.verticalGradient(listOf(topCol, col))
                    inset(halfPx) {
                        if (this.size.width > 1f && this.size.height > 1f) {
                            val out = s.createOutline(this.size, layoutDirection, this)
                            drawOutline(out, brush = rimBrush, style = Stroke(strokePx))
                        }
                    }
                }
                else -> drawShapeStroke(col, strokePx)
            }
        }
    }
}

/** 表面修饰符：应用阴影、裁剪形状、纯色或渐变填充、边框 */
@Composable fun Modifier.skinSurface(
    surface: SkinSurface? = null,
    border: SkinBorder? = null,
    shape: SkinShape? = null,
    pal: Pal = c,
    fallbackBg: Color = Color.Transparent,
    borderColorOverride: String? = null,
    bgOverride: String? = null,
    borderColorValue: Color? = null,
): Modifier {
    val s = shape.toComposeShape()
    var m: Modifier = this
    if (surface != null && surface.shadowDp > 0f) {
        m = m.shadow(surface.shadowDp.dp, s, clip = false)
    }
    if (shape != null) m = m.clip(s)
    val gradCols = surface?.gradient?.takeIf { it.size >= 2 }?.map { SkinPack.resolveColor(it, pal, fallbackBg) }
    val alphaMul = surface?.alpha ?: 1f
    m = when {
        bgOverride != null -> {
            val col = SkinPack.resolveColor(bgOverride, pal, fallbackBg)
            m.background(col.copy(alpha = col.alpha * alphaMul), s)
        }
        gradCols != null -> m.drawWithContent {
            drawRect(skinGradientBrush(gradCols.map { it.copy(alpha = it.alpha * alphaMul) }, surface.gradientAngle, size))
            drawContent()
        }
        surface?.bgColor != null -> {
            val col = SkinPack.resolveColor(surface.bgColor, pal, fallbackBg)
            m.background(col.copy(alpha = col.alpha * alphaMul), s)
        }
        fallbackBg != Color.Transparent -> m.background(fallbackBg.copy(alpha = fallbackBg.alpha * alphaMul), s)
        else -> m
    }
    return m.skinBorder(border, shape, pal, borderColorOverride, borderColorValue)
}

/** 节点级皮肤修饰符：对指定 nodeId 应用自定义位置偏移、缩放、旋转、透明度、边框、形状与 zIndex（未启用或未配置时零开销短路） */
@Composable fun Modifier.skinNode(nodeId: String): Modifier {
    val node = SkinStore.resolveNode(nodeId) ?: return this
    val p = c
    var m: Modifier = this
    node.zIndex?.let { m = m.zIndex(it) }
    val ox = (node.x as? SkinDim.DpVal)?.dp ?: 0f
    val oy = (node.y as? SkinDim.DpVal)?.dp ?: 0f
    if (!node.visible || ox != 0f || oy != 0f || node.scale != 1f || node.rotation != 0f || node.alpha != 1f) {
        m = m.graphicsLayer {
            translationX = ox.dp.toPx()
            translationY = oy.dp.toPx()
            scaleX = node.scale
            scaleY = node.scale
            rotationZ = node.rotation
            alpha = if (node.visible) node.alpha else 0f
        }
    }
    if (node.surface != null || node.border != null || node.shape != null) {
        m = m.skinSurface(node.surface, node.border, node.shape, p)
    }
    return m
}

/** 解析后的按钮皮肤结果：修饰符、前景色、可选自定义 SVG 图标与尺寸 */
data class SkinBtnResolved(
    val modifier: Modifier,
    val fg: Color,
    val iconSpec: String? = null,
    val iconSizeDp: Float? = null,
)

/** 按钮级皮肤修饰符：应用尺寸、偏移、层级、形状、边框、背景与态颜色；返回解析结果 */
@Composable fun rememberSkinButton(
    id: String,
    category: String,
    active: Boolean = false,
    defaultBg: Color,
    defaultFg: Color,
    defaultBorder: SkinBorder? = null,
): SkinBtnResolved {
    val st = SkinStore.resolveButton(id, category)
    val sk = SkinStore.active()
    if (st == null && sk == null) return SkinBtnResolved(Modifier, defaultFg)
    val p = c
    val activeState = if (active) st?.active else null
    val mergedState = (st?.normal ?: SkinButtonState()).merge(activeState)
    val shape = st?.shape ?: sk?.defaultShape
    val border = st?.border ?: defaultBorder
    var m: Modifier = Modifier
    st?.zIndex?.let { m = m.zIndex(it) }
    if (st?.w != null && st.h != null) m = m.size(st.w.dp, st.h.dp)
    else if (st?.w != null) m = m.width(st.w.dp)
    else if (st?.h != null) m = m.height(st.h.dp)
    val ox = (st?.offsetX ?: 0f) + (mergedState.offsetX ?: 0f)
    val oy = (st?.offsetY ?: 0f) + (mergedState.offsetY ?: 0f)
    val sc = mergedState.scale ?: 1f
    val al = mergedState.alpha ?: 1f
    if (ox != 0f || oy != 0f || sc != 1f || al != 1f) {
        m = m.graphicsLayer {
            translationX = ox.dp.toPx()
            translationY = oy.dp.toPx()
            scaleX = sc; scaleY = sc; alpha = al
        }
    }
    m = m.skinSurface(
        surface = st?.surface,
        border = border,
        shape = shape,
        pal = p,
        fallbackBg = defaultBg,
        borderColorOverride = mergedState.borderColor,
        bgOverride = mergedState.bg,
    )
    val fg = SkinPack.resolveColor(mergedState.fg, p, defaultFg)
    return SkinBtnResolved(m, fg, mergedState.iconSpec, mergedState.iconSizeDp)
}

/** 渲染皮肤自定义装饰层（按 page 与 zRange 过滤，hitTest=false 时完全穿透不挡操作） */
@Composable fun SkinLayersOverlay(page: String, zRange: ClosedFloatingPointRange<Float>) {
    val layers = SkinStore.layersFor(page, zRange)
    if (layers.isEmpty()) return
    val p = c
    val st by Engine.state.collectAsState()
    val info by Engine.info.collectAsState()
    val dens = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pw = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val ph = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        layers.forEach { layer ->
            val oxPx = layer.x.resolvePx(pw, dens.density) ?: 0f
            val oyPx = layer.y.resolvePx(ph, dens.density) ?: 0f
            val wPx = layer.w.resolvePx(pw, dens.density)
            val hPx = layer.h.resolvePx(ph, dens.density)
            var m: Modifier = Modifier.align(layer.anchor.alignment).zIndex(layer.zIndex)
            if (wPx != null && hPx != null) m = m.size(with(dens) { wPx.toDp() }, with(dens) { hPx.toDp() })
            else if (wPx != null) m = m.width(with(dens) { wPx.toDp() })
            else if (hPx != null) m = m.height(with(dens) { hPx.toDp() })
            m = m.graphicsLayer {
                translationX = oxPx
                translationY = oyPx
                rotationZ = layer.rotation
                alpha = layer.alpha
            }.skinSurface(layer.surface, layer.border, layer.shape, p)
            when (layer.type) {
                "text" -> {
                    val rendered = resolveSkinText(layer.text, st, info)
                    if (rendered.isNotBlank()) {
                        Box(m.padding(horizontal = 6.dp, vertical = 2.dp)) {
                            T(rendered, layer.textSize, SkinPack.resolveColor(layer.textColor, p, p.s), layer.textWeight, mono = layer.mono)
                        }
                    }
                }
                // 只加载本机皮肤目录里的图片（导入时已把内嵌图片解到这里），不联网、不读别处的文件
                "image" -> SkinStore.assetFile(layer.asset)?.let { f ->
                    Box(m) { AsyncImage(f, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
                else -> Box(m)
            }
        }
    }
}

private fun resolveSkinText(tpl: String, st: PlayState, info: AudioInfo?): String {
    if ("{{" !in tpl) return tpl
    val t = st.current
    val fmt = (info?.codec?.takeIf { it.isNotEmpty() } ?: st.format).uppercase().ifEmpty { "AUDIO" }
    val kbps = (info?.kbps?.takeIf { it > 0 } ?: st.kbps).let { if (it > 0) "${it}kbps" else "" }
    return tpl
        .replace("{{track.title}}", t?.title ?: "NEKOPLAY")
        .replace("{{track.artist}}", t?.artist ?: "")
        .replace("{{track.album}}", t?.album ?: "")
        .replace("{{audio.format}}", fmt)
        .replace("{{audio.kbps}}", kbps)
        .trim(' ', '·')
}
