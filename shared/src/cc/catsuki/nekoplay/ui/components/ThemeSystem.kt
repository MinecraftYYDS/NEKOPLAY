package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

/** 配色包（主题）：作为 SkinPack.palette 使用；只有配色的 SkinPack 就是「主题」 */
data class ThemePack(
    val id: String,
    val name: String,
    val author: String = "自定义",
    val dark: Boolean = false,
    val flat: Boolean = true,
    val page: String = "#D3E5EA",
    val sheet: String = "#E2EDEE",
    val bar: String = "#CBE0E7",
    val accent: String = "#1A4BE0",
    val ink: String = "#0E1117",
    val muted: String = "#46505E",
    val builtin: Boolean = false,
) {
    fun toPal(): Pal {
        val pg = parseHex(page, if (dark) Color(0xFF2D333B) else Color(0xFFD3E5EA))
        val sh = parseHex(sheet, pg)
        val br = parseHex(bar, pg)
        val ac = parseHex(accent, if (dark) Color(0xFF5580F7) else Color(0xFF1A4BE0))
        val ik = parseHex(ink, if (dark) Color(0xFFE6EDF3) else Color(0xFF0E1117))
        val mt = parseHex(muted, ik.copy(alpha = .68f))
        val pop = if (dark) sh.copy(red = (sh.red + .05f).coerceAtMost(1f), green = (sh.green + .05f).coerceAtMost(1f), blue = (sh.blue + .05f).coerceAtMost(1f))
        else sh.copy(red = (sh.red + .06f).coerceAtMost(1f), green = (sh.green + .06f).coerceAtMost(1f), blue = (sh.blue + .06f).coerceAtMost(1f))
        return Pal(
            dark = dark, k = ik, p = ac, s = mt, s2 = mt,
            l1 = ik.copy(alpha = .12f), l2 = ik.copy(alpha = .20f), l3 = ik.copy(alpha = .28f),
            bar = br, pop = pop, tagBg = ik, tagFg = if (dark) pg else Color.White,
            hl = Color.White.copy(alpha = if (dark) .08f else .50f),
            lyBg = if (dark) Color(0xFFF0F2F5) else Color(0x8CFFFFFF),
            lyFg = if (dark) Color(0xFF0E1117) else ac, lyFg2 = if (dark) Color(0xFF0E1117) else mt,
            bad = if (dark) Color(0xFFF85149) else Color(0xFFC42B2B),
            ph = if (dark) br else br, page = pg, sheet = sh,
        )
    }

    fun toJson(): JSONObject = JSONObject()
        .put("format", "nekoplay-theme-v1")
        .put("id", id).put("name", name).put("author", author)
        .put("dark", dark).put("flat", flat)
        .put("page", page).put("sheet", sheet).put("bar", bar)
        .put("accent", accent).put("ink", ink).put("muted", muted)

    companion object {
        fun parseHex(hex: String, fallback: Color): Color = runCatching {
            val s = hex.trim().removePrefix("#")
            val v = s.toLong(16)
            when (s.length) {
                6 -> Color(0xFF000000L or v)
                8 -> Color(v)
                else -> fallback
            }
        }.getOrDefault(fallback)

        fun fromJson(o: JSONObject, builtin: Boolean = false): ThemePack {
            val dark = o.optBoolean("dark", false)
            val id = o.optString("id").trim().ifEmpty { "custom_" + System.currentTimeMillis() }
            val name = o.optString("name").trim().ifEmpty { "导入主题" }.take(24)
            return ThemePack(
                id = id, name = name, author = o.optString("author", "自定义").trim().take(24),
                dark = dark, flat = o.optBoolean("flat", true),
                page = o.optString("page", if (dark) "#22272E" else "#D3E5EA"),
                sheet = o.optString("sheet", if (dark) "#2D333B" else "#E2EDEE"),
                bar = o.optString("bar", if (dark) "#1B2027" else "#CBE0E7"),
                accent = o.optString("accent", if (dark) "#5580F7" else "#1A4BE0"),
                ink = o.optString("ink", if (dark) "#E6EDF3" else "#0E1117"),
                muted = o.optString("muted", if (dark) "#9DA7B3" else "#46505E"),
                builtin = builtin,
            )
        }
    }
}

internal val ACCENT_SWATCHES = listOf("#1A4BE0", "#5580F7", "#D9386A", "#FF5C7A", "#2B6E47", "#00B8D9", "#9B72FF", "#E07A1A")
internal val LIGHT_BGS = listOf("#D3E5EA", "#F6E9EE", "#E4ECE0", "#F3EFE6", "#E8EBF5", "#F5F5F7")
internal val DARK_BGS = listOf("#1F242B", "#11141C", "#171624", "#181C18", "#20171B", "#141416")

/** 主题 / 皮肤一键切换卡片行：设置 → 外观 和皮肤工坊共用（长按自定义项可复制 JSON 或删除） */
@Composable fun SkinPickerRow(onPicked: () -> Unit = {}) {
    val nav = LocalNav.current
    val p = c
    val copy = rememberCopy()
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
        item {
            val on = SkinStore.activeId.isEmpty()
            Column(Modifier.width(96.dp).press { SkinStore.livePreview = null; SkinStore.select(""); onPicked() }
                .background(p.sheet).border(if (on) 2.dp else 1.dp, if (on) p.p else p.l2).padding(8.dp)) {
                Row(Modifier.fillMaxWidth().height(26.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFFD3E5EA)))
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF2D333B)))
                    Box(Modifier.width(14.dp).fillMaxHeight().background(Color(0xFF1A4BE0)))
                }
                Spacer(Modifier.height(6.dp))
                T(if (on) "✓ " + tr("默认") else tr("系统默认"), 12, if (on) p.p else p.k, 700, lines = 1)
            }
        }
        items(SkinStore.all, key = { it.id }) { sk ->
            val on = SkinStore.activeId == sk.id
            val pal = remember(sk, p) { sk.palette?.toPal() ?: p }
            val cardShape = sk.defaultShape.toComposeShape()
            Column(
                Modifier.width(96.dp).press(onLong = {
                    if (!sk.builtin) {
                        nav.sheet = SheetSpec(sk.name, if (sk.paletteOnly) "自定义主题" else "自定义皮肤", listOf(
                            SheetItem("复制 JSON") { copy(SkinStore.exportJson(sk), "主题 JSON") },
                            SheetItem("删除", danger = true) { SkinStore.deleteCustom(sk.id); nav.toast = tr("已删除") + " ${sk.name}" },
                        ))
                    } else copy(SkinStore.exportJson(sk), "主题 JSON")
                }) { SkinStore.livePreview = null; SkinStore.select(sk.id); onPicked() }
                    .skinSurface(sk.defaultSurface, sk.defaultBorder, sk.defaultShape, pal, fallbackBg = pal.page)
                    .border(if (on) 2.dp else 1.dp, if (on) pal.p else p.l2, cardShape)
                    .padding(8.dp)
            ) {
                Row(Modifier.fillMaxWidth().height(26.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(pal.sheet))
                    Box(Modifier.width(18.dp).fillMaxHeight().background(pal.p))
                }
                Spacer(Modifier.height(6.dp))
                T((if (on) "✓ " else "") + sk.name, 12, pal.k, 700, lines = 1)
                T(if (sk.paletteOnly) "THEME" else "SKIN", 9, pal.s, 700, mono = true)
            }
        }
    }
}

/** 皮肤工坊里的配色编辑：深浅底、主色、背景、文字（原「主题制作器」） */
@Composable fun PaletteEditor(pal: ThemePack, onChange: (ThemePack) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            LinkBtn(if (pal.dark) "暗色底" else "浅色底", 12) {
                val d = !pal.dark
                onChange(pal.copy(dark = d,
                    page = if (d) "#1F242B" else "#D3E5EA", sheet = if (d) "#282E37" else "#E2EDEE", bar = if (d) "#1B2027" else "#CBE0E7",
                    ink = if (d) "#E6EDF3" else "#0E1117", muted = if (d) "#9DA7B3" else "#46505E"))
            }
        }
        SwatchRow("主色", pal.accent, ACCENT_SWATCHES) { onChange(pal.copy(accent = it)) }
        SwatchRow("背景", pal.page, if (pal.dark) DARK_BGS else LIGHT_BGS) { onChange(pal.copy(page = it, sheet = it, bar = it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HexField("主色 Hex", pal.accent, Modifier.weight(1f)) { onChange(pal.copy(accent = it)) }
            HexField("背景 Hex", pal.page, Modifier.weight(1f)) { onChange(pal.copy(page = it)) }
            HexField("文字 Hex", pal.ink, Modifier.weight(1f)) { onChange(pal.copy(ink = it)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HexField("卡片 Hex", pal.sheet, Modifier.weight(1f)) { onChange(pal.copy(sheet = it)) }
            HexField("栏位 Hex", pal.bar, Modifier.weight(1f)) { onChange(pal.copy(bar = it)) }
            HexField("次要文字 Hex", pal.muted, Modifier.weight(1f)) { onChange(pal.copy(muted = it)) }
        }
    }
}

@Composable private fun SwatchRow(label: String, cur: String, list: List<String>, onPick: (String) -> Unit) {
    val p = c
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        T(label, 12, p.s, modifier = Modifier.width(34.dp))
        list.forEach { hex ->
            val col = ThemePack.parseHex(hex, p.p)
            val sel = cur.equals(hex, ignoreCase = true)
            Box(Modifier.size(22.dp).press { onPick(hex) }.background(col).border(if (sel) 2.dp else 1.dp, if (sel) p.k else p.l2))
        }
    }
}

@Composable private fun HexField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    val p = c
    Column(modifier) {
        T(label, 10, p.s, mono = true)
        Box(Modifier.fillMaxWidth().height(32.dp).padding(top = 2.dp).nbf(1.dp, p.l2).padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
            BasicTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true, textStyle = TextStyle(color = p.k, fontSize = 12.sp, fontFamily = Mono), cursorBrush = SolidColor(p.p))
        }
    }
}
