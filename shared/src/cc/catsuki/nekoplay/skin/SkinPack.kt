package cc.catsuki.nekoplay

import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/* 皮肤包整体结构：节点覆盖、装饰图层、壳层布局与完整皮肤包（基础类型见 SkinModel.kt） */

/** 任意界面节点的位置、大小、变换、边框与层级覆盖 */
data class SkinNodeStyle(
    val visible: Boolean = true,
    val anchor: SkinAnchor? = null,
    val x: SkinDim? = null,
    val y: SkinDim? = null,
    val w: SkinDim? = null,
    val h: SkinDim? = null,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val alpha: Float = 1f,
    val zIndex: Float? = null,
    val border: SkinBorder? = null,
    val shape: SkinShape? = null,
    val surface: SkinSurface? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        if (!visible) put("visible", false)
        anchor?.let { put("anchor", it.key) }
        x?.let { put("x", it.toJsonValue()) }
        y?.let { put("y", it.toJsonValue()) }
        w?.let { put("w", it.toJsonValue()) }
        h?.let { put("h", it.toJsonValue()) }
        if (scale != 1f) put("scale", scale.toDouble())
        if (rotation != 0f) put("rotation", rotation.toDouble())
        if (alpha != 1f) put("alpha", alpha.toDouble())
        zIndex?.let { put("zIndex", it.toDouble()) }
        border?.let { put("border", it.toJson()) }
        shape?.let { put("shape", it.toJson()) }
        surface?.let { put("surface", it.toJson()) }
    }

    companion object {
        fun fromJson(o: JSONObject?): SkinNodeStyle? {
            if (o == null) return null
            return SkinNodeStyle(
                visible = o.optBoolean("visible", true),
                anchor = SkinAnchor.parse(o.optString("anchor", "")),
                x = SkinDim.parse(o.opt("x")),
                y = SkinDim.parse(o.opt("y")),
                w = SkinDim.parse(o.opt("w")),
                h = SkinDim.parse(o.opt("h")),
                scale = o.optDouble("scale", 1.0).toFloat().coerceIn(0.2f, 2.5f),
                rotation = o.optDouble("rotation", 0.0).toFloat().coerceIn(-360f, 360f),
                alpha = o.optDouble("alpha", 1.0).toFloat().coerceIn(0f, 1f),
                zIndex = o.takeIf { it.has("zIndex") }?.optDouble("zIndex")?.toFloat()?.coerceIn(0f, 399f),
                border = SkinBorder.fromJson(o.optJSONObject("border")),
                shape = SkinShape.fromJson(o.optJSONObject("shape")),
                surface = SkinSurface.fromJson(o.optJSONObject("surface")),
            )
        }
    }
}

/** 皮肤自定义装饰层（支持背景层 0..99、内容层 100..299、前景层 300..399，系统弹窗 500+ 不可遮挡） */
data class SkinLayer(
    val id: String,
    val page: String = "global", // global / player
    val type: String = "rect",   // rect / text / image
    val visible: Boolean = true,
    val anchor: SkinAnchor = SkinAnchor.Center,
    val x: SkinDim = SkinDim.DpVal(0f),
    val y: SkinDim = SkinDim.DpVal(0f),
    val w: SkinDim = SkinDim.Fill,
    val h: SkinDim = SkinDim.Fill,
    val zIndex: Float = 350f,
    val hitTest: Boolean = false,
    val alpha: Float = 1f,
    val rotation: Float = 0f,
    val border: SkinBorder? = null,
    val shape: SkinShape? = null,
    val surface: SkinSurface? = null,
    val text: String = "",
    val textSize: Float = 11f,
    val textColor: String = "\$ink@55",
    val textWeight: Int = 700,
    val mono: Boolean = true,
    val asset: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("page", page)
        put("type", type)
        if (!visible) put("visible", false)
        put("anchor", anchor.key)
        put("x", x.toJsonValue())
        put("y", y.toJsonValue())
        put("w", w.toJsonValue())
        put("h", h.toJsonValue())
        put("zIndex", zIndex.toDouble())
        if (hitTest) put("hitTest", true)
        if (alpha != 1f) put("alpha", alpha.toDouble())
        if (rotation != 0f) put("rotation", rotation.toDouble())
        border?.let { put("border", it.toJson()) }
        shape?.let { put("shape", it.toJson()) }
        surface?.let { put("surface", it.toJson()) }
        if (type == "text") {
            put("text", text)
            put("textSize", textSize.toDouble())
            put("textColor", textColor)
            put("textWeight", textWeight)
            put("mono", mono)
        }
        if (type == "image" && asset.isNotEmpty()) put("asset", asset)
    }

    companion object {
        fun fromJson(o: JSONObject?): SkinLayer? {
            if (o == null) return null
            val id = o.optString("id", "").trim().ifEmpty { "layer_" + o.hashCode() }
            return SkinLayer(
                id = id,
                page = o.optString("page", "global").lowercase().takeIf { it in setOf("global", "player") } ?: "global",
                type = o.optString("type", "rect").lowercase().takeIf { it in setOf("rect", "text", "image") } ?: "rect",
                visible = o.optBoolean("visible", true),
                anchor = SkinAnchor.parse(o.optString("anchor", "center")) ?: SkinAnchor.Center,
                x = SkinDim.parse(o.opt("x")) ?: SkinDim.DpVal(0f),
                y = SkinDim.parse(o.opt("y")) ?: SkinDim.DpVal(0f),
                w = SkinDim.parse(o.opt("w")) ?: SkinDim.Auto,
                h = SkinDim.parse(o.opt("h")) ?: SkinDim.Auto,
                zIndex = o.optDouble("zIndex", 350.0).toFloat().coerceIn(0f, 399f),
                hitTest = o.optBoolean("hitTest", false),
                alpha = o.optDouble("alpha", 1.0).toFloat().coerceIn(0f, 1f),
                rotation = o.optDouble("rotation", 0.0).toFloat().coerceIn(-360f, 360f),
                border = SkinBorder.fromJson(o.optJSONObject("border")),
                shape = SkinShape.fromJson(o.optJSONObject("shape")),
                surface = SkinSurface.fromJson(o.optJSONObject("surface")),
                text = o.optString("text", ""),
                textSize = o.optDouble("textSize", 11.0).toFloat().coerceIn(8f, 48f),
                textColor = o.optString("textColor", "\$ink@55"),
                textWeight = o.optInt("textWeight", 700).coerceIn(300, 900),
                mono = o.optBoolean("mono", true),
                asset = o.optString("asset", "").trim(),
            )
        }
    }
}

/** 全局壳层布局（侧栏位置/宽度/层级，底部播放条停靠/悬浮/边距/层级/边框） */
data class SkinShell(
    val sidebarPos: String = "left", // left / right / hidden
    val sidebarWidthDp: Float = 228f,
    val sidebarZIndex: Float = 220f,
    val sidebarBorder: SkinBorder? = null,
    val miniBarPos: String = "bottom", // bottom / floatBottom
    val miniBarMarginDp: Float = 0f,
    val miniBarZIndex: Float = 310f,
    val miniBarShape: SkinShape? = null,
    val miniBarBorder: SkinBorder? = null,
    val miniBarSurface: SkinSurface? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sidebarPos", sidebarPos)
        put("sidebarWidth", sidebarWidthDp.toDouble())
        put("sidebarZIndex", sidebarZIndex.toDouble())
        sidebarBorder?.let { put("sidebarBorder", it.toJson()) }
        put("miniBarPos", miniBarPos)
        if (miniBarMarginDp > 0f) put("miniBarMargin", miniBarMarginDp.toDouble())
        put("miniBarZIndex", miniBarZIndex.toDouble())
        miniBarShape?.let { put("miniBarShape", it.toJson()) }
        miniBarBorder?.let { put("miniBarBorder", it.toJson()) }
        miniBarSurface?.let { put("miniBarSurface", it.toJson()) }
    }

    companion object {
        fun fromJson(o: JSONObject?): SkinShell {
            if (o == null) return SkinShell()
            return SkinShell(
                sidebarPos = o.optString("sidebarPos", "left").lowercase().takeIf { it in setOf("left", "right", "hidden") } ?: "left",
                sidebarWidthDp = o.optDouble("sidebarWidth", 228.0).toFloat().coerceIn(170f, 340f),
                sidebarZIndex = o.optDouble("sidebarZIndex", 220.0).toFloat().coerceIn(0f, 399f),
                sidebarBorder = SkinBorder.fromJson(o.optJSONObject("sidebarBorder")),
                miniBarPos = o.optString("miniBarPos", "bottom").takeIf { it in setOf("bottom", "floatBottom") } ?: "bottom",
                miniBarMarginDp = o.optDouble("miniBarMargin", 0.0).toFloat().coerceIn(0f, 36f),
                miniBarZIndex = o.optDouble("miniBarZIndex", 310.0).toFloat().coerceIn(0f, 399f),
                miniBarShape = SkinShape.fromJson(o.optJSONObject("miniBarShape")),
                miniBarBorder = SkinBorder.fromJson(o.optJSONObject("miniBarBorder")),
                miniBarSurface = SkinSurface.fromJson(o.optJSONObject("miniBarSurface")),
            )
        }
    }
}

/** 完整皮肤包（format: nekoplay-skin-v1） */
data class SkinPack(
    val id: String,
    val name: String,
    val author: String = "自定义",
    val builtin: Boolean = false,
    val palette: ThemePack? = null,
    val defaultBorder: SkinBorder? = null,
    val defaultShape: SkinShape? = null,
    val defaultSurface: SkinSurface? = null,
    val coverShape: SkinShape? = null,
    val coverBorder: SkinBorder? = null,
    val shell: SkinShell = SkinShell(),
    val buttons: Map<String, SkinButtonStyle> = emptyMap(),
    val nodes: Map<String, SkinNodeStyle> = emptyMap(),
    val layers: List<SkinLayer> = emptyList(),
) {
    /** 只换配色的「主题」：不带任何边框 / 形状 / 按钮 / 壳层 / 图层，界面风格仍由 Look 决定 */
    val paletteOnly: Boolean get() = defaultBorder == null && defaultShape == null && defaultSurface == null &&
        coverShape == null && coverBorder == null && shell == SkinShell() && buttons.isEmpty() && nodes.isEmpty() && layers.isEmpty()

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", "nekoplay-skin-v1")
        put("id", id)
        put("name", name)
        put("author", author)
        palette?.let { put("palette", it.toJson()) }
        defaultBorder?.let { put("defaultBorder", it.toJson()) }
        defaultShape?.let { put("defaultShape", it.toJson()) }
        defaultSurface?.let { put("defaultSurface", it.toJson()) }
        coverShape?.let { put("coverShape", it.toJson()) }
        coverBorder?.let { put("coverBorder", it.toJson()) }
        put("shell", shell.toJson())
        if (buttons.isNotEmpty()) {
            val b = JSONObject()
            buttons.forEach { (k, v) -> b.put(k, v.toJson()) }
            put("buttons", b)
        }
        if (nodes.isNotEmpty()) {
            val n = JSONObject()
            nodes.forEach { (k, v) -> n.put(k, v.toJson()) }
            put("nodes", n)
        }
        if (layers.isNotEmpty()) {
            val a = JSONArray()
            layers.forEach { a.put(it.toJson()) }
            put("layers", a)
        }
    }

    companion object {
        fun fromJson(o: JSONObject, builtin: Boolean = false): SkinPack {
            // 兼容旧版 nekoplay-theme-v1：包装成只换配色的皮肤包（边框风格仍跟随「界面风格」设置，和旧主题系统一致）
            if (o.optString("format") == "nekoplay-theme-v1" || (!o.has("palette") && (o.has("page") || o.has("accent")))) {
                val tp = ThemePack.fromJson(o, builtin = builtin)
                return SkinPack(id = tp.id, name = tp.name, author = tp.author, builtin = builtin, palette = tp)
            }
            val id = o.optString("id", "").trim().ifEmpty { "skin_" + System.currentTimeMillis() }
            val name = o.optString("name", "").trim().ifEmpty { "自定义皮肤" }.take(32)
            val pal = o.optJSONObject("palette")?.let { ThemePack.fromJson(it, builtin = builtin) }
            val btns = LinkedHashMap<String, SkinButtonStyle>()
            o.optJSONObject("buttons")?.let { bo ->
                bo.keys().forEach { k -> SkinButtonStyle.fromJson(bo.optJSONObject(k))?.let { btns[k] = it } }
            }
            val nds = LinkedHashMap<String, SkinNodeStyle>()
            o.optJSONObject("nodes")?.let { no ->
                no.keys().forEach { k -> SkinNodeStyle.fromJson(no.optJSONObject(k))?.let { nds[k] = it } }
            }
            val lyrs = ArrayList<SkinLayer>()
            o.optJSONArray("layers")?.let { la ->
                for (i in 0 until la.length()) SkinLayer.fromJson(la.optJSONObject(i))?.let { lyrs += it }
            }
            return SkinPack(
                id = id,
                name = name,
                author = o.optString("author", "自定义").trim().take(32),
                builtin = builtin,
                palette = pal,
                defaultBorder = SkinBorder.fromJson(o.optJSONObject("defaultBorder")),
                defaultShape = SkinShape.fromJson(o.optJSONObject("defaultShape")),
                defaultSurface = SkinSurface.fromJson(o.optJSONObject("defaultSurface")),
                coverShape = SkinShape.fromJson(o.optJSONObject("coverShape")),
                coverBorder = SkinBorder.fromJson(o.optJSONObject("coverBorder")),
                shell = SkinShell.fromJson(o.optJSONObject("shell")),
                buttons = btns,
                nodes = nds,
                layers = lyrs,
            )
        }

        /** 解析颜色令牌：$accent / $ink / $muted / $page / $sheet / $bar / $bad，可选 @透明度(0..100)，或 #Hex */
        fun resolveColor(spec: String?, pal: Pal, fallback: Color): Color {
            val raw = spec?.trim()?.takeIf { it.isNotEmpty() } ?: return fallback
            if (raw.startsWith("$")) {
                val base = raw.substringBefore('@').lowercase()
                val alphaPct = raw.substringAfter('@', "").toIntOrNull()?.coerceIn(0, 100)
                val col = when (base) {
                    "\$accent", "\$p" -> pal.p
                    "\$ink", "\$k" -> pal.k
                    "\$muted", "\$s" -> pal.s
                    "\$page" -> pal.page
                    "\$sheet" -> pal.sheet
                    "\$bar" -> pal.bar
                    "\$bad" -> pal.bad
                    "\$white" -> Color.White
                    "\$black" -> Color.Black
                    "\$transparent" -> Color.Transparent
                    else -> fallback
                }
                return if (alphaPct != null) col.copy(alpha = alphaPct / 100f) else col
            }
            return ThemePack.parseHex(raw, fallback)
        }
    }
}
