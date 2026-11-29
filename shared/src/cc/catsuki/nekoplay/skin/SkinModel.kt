package cc.catsuki.nekoplay

import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/** 维度值：支持 auto / fill / dp / 百分比（如 "50%"） */
sealed class SkinDim {
    data object Auto : SkinDim()
    data object Fill : SkinDim()
    data class DpVal(val dp: Float) : SkinDim()
    data class Pct(val fraction: Float) : SkinDim()

    fun toJsonValue(): Any = when (this) {
        Auto -> "auto"
        Fill -> "fill"
        is DpVal -> dp.toDouble()
        is Pct -> "${(fraction * 100f).toInt()}%"
    }

    fun resolvePx(parentPx: Float, density: Float): Float? = when (this) {
        Auto -> null
        Fill -> parentPx
        is DpVal -> dp * density
        is Pct -> parentPx * fraction
    }

    companion object {
        fun parse(v: Any?): SkinDim? = when (v) {
            null, JSONObject.NULL -> null
            is Number -> DpVal(v.toFloat().coerceIn(-4000f, 4000f))
            is String -> {
                val s = v.trim().lowercase()
                when {
                    s.isEmpty() || s == "auto" -> Auto
                    s == "fill" -> Fill
                    s.endsWith("%") -> s.dropLast(1).toFloatOrNull()?.let { Pct((it / 100f).coerceIn(-2f, 2f)) }
                    else -> s.removeSuffix("dp").toFloatOrNull()?.let { DpVal(it.coerceIn(-4000f, 4000f)) }
                }
            }
            else -> null
        }
    }
}

/** 9 宫格锚点 */
enum class SkinAnchor(val key: String, val alignment: Alignment) {
    TopStart("topStart", Alignment.TopStart),
    TopCenter("topCenter", Alignment.TopCenter),
    TopEnd("topEnd", Alignment.TopEnd),
    CenterStart("centerStart", Alignment.CenterStart),
    Center("center", Alignment.Center),
    CenterEnd("centerEnd", Alignment.CenterEnd),
    BottomStart("bottomStart", Alignment.BottomStart),
    BottomCenter("bottomCenter", Alignment.BottomCenter),
    BottomEnd("bottomEnd", Alignment.BottomEnd);

    companion object {
        fun parse(s: String?): SkinAnchor? = entries.firstOrNull { it.key.equals(s?.trim(), ignoreCase = true) }
    }
}

/** 边框模式：无 / 实线 / 虚线 / 双线 / 发光 / 玻璃高光描边 */
enum class SkinBorderMode(val key: String, val label: String) {
    None("none", "无边框"),
    Solid("solid", "实线"),
    Dashed("dashed", "虚线"),
    Double("double", "双线"),
    Glow("glow", "外发光"),
    GlassRim("glassRim", "玻璃描边");

    companion object {
        fun parse(s: String?): SkinBorderMode = entries.firstOrNull { it.key.equals(s?.trim(), ignoreCase = true) } ?: Solid
    }
}

/** 精细边框：支持模式、粗细、颜色令牌、四边独立开关 */
data class SkinBorder(
    val mode: SkinBorderMode = SkinBorderMode.Solid,
    val widthDp: Float = 1f,
    val color: String = "\$ink@35",
    val top: Boolean = true,
    val right: Boolean = true,
    val bottom: Boolean = true,
    val left: Boolean = true,
) {
    val allSides: Boolean get() = top && right && bottom && left
    val anySide: Boolean get() = top || right || bottom || left

    fun toJson(): JSONObject = JSONObject()
        .put("mode", mode.key)
        .put("width", widthDp.toDouble())
        .put("color", color)
        .put("sides", JSONArray().put(if (top) 1 else 0).put(if (right) 1 else 0).put(if (bottom) 1 else 0).put(if (left) 1 else 0))

    companion object {
        fun fromJson(o: JSONObject?): SkinBorder? {
            if (o == null) return null
            val sides = o.optJSONArray("sides")
            fun side(idx: Int) = if (sides != null && idx < sides.length()) {
                val v = sides.opt(idx)
                v == true || (v is Number && v.toInt() != 0)
            } else true
            return SkinBorder(
                mode = SkinBorderMode.parse(o.optString("mode", "solid")),
                widthDp = o.optDouble("width", 1.0).toFloat().coerceIn(0f, 6f),
                color = o.optString("color", "\$ink@35").trim().ifEmpty { "\$ink@35" },
                top = side(0), right = side(1), bottom = side(2), left = side(3),
            )
        }
    }
}

/** 形状：圆角（round）或 45° 切角（cut），支持四角独立半径 */
data class SkinShape(
    val cornerStyle: String = "round",
    val tl: Float = 0f,
    val tr: Float = 0f,
    val br: Float = 0f,
    val bl: Float = 0f,
) {
    val isCut: Boolean get() = cornerStyle.equals("cut", ignoreCase = true)
    val isUniform: Boolean get() = tl == tr && tr == br && br == bl

    fun toJson(): JSONObject = JSONObject()
        .put("cornerStyle", if (isCut) "cut" else "round")
        .put("radius", if (isUniform) tl.toDouble() else JSONArray().put(tl.toDouble()).put(tr.toDouble()).put(br.toDouble()).put(bl.toDouble()))

    companion object {
        fun uniform(r: Float, cut: Boolean = false) = SkinShape(if (cut) "cut" else "round", r, r, r, r)
        fun fromJson(o: JSONObject?): SkinShape? {
            if (o == null) return null
            val style = if (o.optString("cornerStyle", "round").equals("cut", true)) "cut" else "round"
            val rv = o.opt("radius")
            return when (rv) {
                is Number -> uniform(rv.toFloat().coerceIn(0f, 999f), style == "cut")
                is JSONArray -> SkinShape(
                    cornerStyle = style,
                    tl = rv.optDouble(0, 0.0).toFloat().coerceIn(0f, 999f),
                    tr = rv.optDouble(1, rv.optDouble(0, 0.0)).toFloat().coerceIn(0f, 999f),
                    br = rv.optDouble(2, rv.optDouble(0, 0.0)).toFloat().coerceIn(0f, 999f),
                    bl = rv.optDouble(3, rv.optDouble(1, rv.optDouble(0, 0.0))).toFloat().coerceIn(0f, 999f),
                )
                else -> SkinShape(style)
            }
        }
    }
}

/** 表面材质：纯色/渐变背景、透明度、阴影、模糊 */
data class SkinSurface(
    val bgColor: String? = null,
    val alpha: Float = 1f,
    val gradient: List<String> = emptyList(),
    val gradientAngle: Float = 135f,
    val shadowDp: Float = 0f,
    val blurDp: Float = 0f,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        bgColor?.let { put("bg", it) }
        if (alpha != 1f) put("alpha", alpha.toDouble())
        if (gradient.isNotEmpty()) {
            put("gradient", JSONArray(gradient))
            put("angle", gradientAngle.toDouble())
        }
        if (shadowDp > 0f) put("shadow", shadowDp.toDouble())
        if (blurDp > 0f) put("blur", blurDp.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject?): SkinSurface? {
            if (o == null) return null
            val grad = o.optJSONArray("gradient")?.let { a ->
                (0 until a.length()).mapNotNull { a.optString(it).trim().takeIf { s -> s.isNotEmpty() } }
            }.orEmpty()
            return SkinSurface(
                bgColor = o.optString("bg", "").trim().ifEmpty { null },
                alpha = o.optDouble("alpha", 1.0).toFloat().coerceIn(0f, 1f),
                gradient = grad,
                gradientAngle = o.optDouble("angle", 135.0).toFloat(),
                shadowDp = o.optDouble("shadow", 0.0).toFloat().coerceIn(0f, 32f),
                blurDp = o.optDouble("blur", 0.0).toFloat().coerceIn(0f, 32f),
            )
        }
    }
}

/** 按钮单个交互态覆写（normal / hover / pressed / active / disabled） */
data class SkinButtonState(
    val bg: String? = null,
    val fg: String? = null,
    val borderColor: String? = null,
    val iconSpec: String? = null,
    val iconSizeDp: Float? = null,
    val scale: Float? = null,
    val alpha: Float? = null,
    val offsetX: Float? = null,
    val offsetY: Float? = null,
) {
    fun merge(other: SkinButtonState?): SkinButtonState = if (other == null) this else SkinButtonState(
        bg = other.bg ?: bg,
        fg = other.fg ?: fg,
        borderColor = other.borderColor ?: borderColor,
        iconSpec = other.iconSpec ?: iconSpec,
        iconSizeDp = other.iconSizeDp ?: iconSizeDp,
        scale = other.scale ?: scale,
        alpha = other.alpha ?: alpha,
        offsetX = other.offsetX ?: offsetX,
        offsetY = other.offsetY ?: offsetY,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        bg?.let { put("bg", it) }
        fg?.let { put("fg", it) }
        borderColor?.let { put("borderColor", it) }
        iconSpec?.let { put("icon", it) }
        iconSizeDp?.let { put("iconSize", it.toDouble()) }
        scale?.let { put("scale", it.toDouble()) }
        alpha?.let { put("alpha", it.toDouble()) }
        offsetX?.let { put("offsetX", it.toDouble()) }
        offsetY?.let { put("offsetY", it.toDouble()) }
    }

    companion object {
        fun fromJson(o: JSONObject?): SkinButtonState? {
            if (o == null) return null
            return SkinButtonState(
                bg = o.optString("bg", "").trim().ifEmpty { null },
                fg = o.optString("fg", "").trim().ifEmpty { null },
                borderColor = o.optString("borderColor", "").trim().ifEmpty { null },
                // 自定义图标路径：格式同内置图标（类型|路径数据），过长或格式不对直接丢弃
                iconSpec = o.optString("icon", "").trim().takeIf { it.length in 3..4000 && '|' in it },
                iconSizeDp = o.takeIf { it.has("iconSize") }?.optDouble("iconSize")?.toFloat()?.coerceIn(8f, 64f),
                scale = o.takeIf { it.has("scale") }?.optDouble("scale")?.toFloat()?.coerceIn(0.5f, 1.5f),
                alpha = o.takeIf { it.has("alpha") }?.optDouble("alpha")?.toFloat()?.coerceIn(0f, 1f),
                offsetX = o.takeIf { it.has("offsetX") }?.optDouble("offsetX")?.toFloat()?.coerceIn(-120f, 120f),
                offsetY = o.takeIf { it.has("offsetY") }?.optDouble("offsetY")?.toFloat()?.coerceIn(-120f, 120f),
            )
        }
    }
}

/** 按钮完整皮肤定义：支持尺寸、偏移、层级、形状、边框、材质与五种交互态 */
data class SkinButtonStyle(
    val w: Float? = null,
    val h: Float? = null,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val zIndex: Float? = null,
    val shape: SkinShape? = null,
    val border: SkinBorder? = null,
    val surface: SkinSurface? = null,
    val normal: SkinButtonState? = null,
    val hover: SkinButtonState? = null,
    val pressed: SkinButtonState? = null,
    val active: SkinButtonState? = null,
    val disabled: SkinButtonState? = null,
) {
    fun merge(other: SkinButtonStyle?): SkinButtonStyle = if (other == null) this else SkinButtonStyle(
        w = other.w ?: w,
        h = other.h ?: h,
        offsetX = if (other.offsetX != 0f) other.offsetX else offsetX,
        offsetY = if (other.offsetY != 0f) other.offsetY else offsetY,
        zIndex = other.zIndex ?: zIndex,
        shape = other.shape ?: shape,
        border = other.border ?: border,
        surface = other.surface ?: surface,
        normal = (normal ?: SkinButtonState()).merge(other.normal),
        hover = (hover ?: SkinButtonState()).merge(other.hover),
        pressed = (pressed ?: SkinButtonState()).merge(other.pressed),
        active = (active ?: SkinButtonState()).merge(other.active),
        disabled = (disabled ?: SkinButtonState()).merge(other.disabled),
    )

    fun toJson(): JSONObject = JSONObject().apply {
        w?.let { put("w", it.toDouble()) }
        h?.let { put("h", it.toDouble()) }
        if (offsetX != 0f) put("offsetX", offsetX.toDouble())
        if (offsetY != 0f) put("offsetY", offsetY.toDouble())
        zIndex?.let { put("zIndex", it.toDouble()) }
        shape?.let { put("shape", it.toJson()) }
        border?.let { put("border", it.toJson()) }
        surface?.let { put("surface", it.toJson()) }
        normal?.let { put("normal", it.toJson()) }
        hover?.let { put("hover", it.toJson()) }
        pressed?.let { put("pressed", it.toJson()) }
        active?.let { put("active", it.toJson()) }
        disabled?.let { put("disabled", it.toJson()) }
    }

    companion object {
        fun fromJson(o: JSONObject?): SkinButtonStyle? {
            if (o == null) return null
            return SkinButtonStyle(
                w = o.takeIf { it.has("w") }?.optDouble("w")?.toFloat()?.coerceIn(16f, 400f),
                h = o.takeIf { it.has("h") }?.optDouble("h")?.toFloat()?.coerceIn(16f, 200f),
                offsetX = o.optDouble("offsetX", 0.0).toFloat().coerceIn(-200f, 200f),
                offsetY = o.optDouble("offsetY", 0.0).toFloat().coerceIn(-200f, 200f),
                zIndex = o.takeIf { it.has("zIndex") }?.optDouble("zIndex")?.toFloat()?.coerceIn(0f, 399f),
                shape = SkinShape.fromJson(o.optJSONObject("shape")),
                border = SkinBorder.fromJson(o.optJSONObject("border")),
                surface = SkinSurface.fromJson(o.optJSONObject("surface")),
                normal = SkinButtonState.fromJson(o.optJSONObject("normal")),
                hover = SkinButtonState.fromJson(o.optJSONObject("hover")),
                pressed = SkinButtonState.fromJson(o.optJSONObject("pressed")),
                active = SkinButtonState.fromJson(o.optJSONObject("active")),
                disabled = SkinButtonState.fromJson(o.optJSONObject("disabled")),
            )
        }
    }
}
