package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

/** 将已启用插件声明在指定分区的设置项自动挂载到设置页（规范见 docs/plugin-api-v4.md 第 3 节与 5.7） */
fun LazyListScope.pluginSettingsSection(section: String, p: Pal, nav: Nav) {
    PluginExtV4.storeRev
    val items = PluginExtV4.settings(section)
    if (items.isEmpty()) return
    items.groupBy { it.pid }.forEach { (pid, list) ->
        val pluginName = Plugins.get(pid)?.name ?: pid
        item(key = "v4_sec_h_${section}_$pid") {
            Column(Modifier.padding(top = 18.dp, bottom = 2.dp)) { TagRow(pluginName.uppercase(), 10.dp) {} }
        }
        list.forEach { spec ->
            if (!PluginBindings.evalBool(spec.visibleWhen, PluginBindings.Ctx(pid = pid))) return@forEach
            if (!PluginView.whenMatches(spec.whenCond) { k -> PluginExtV4.readStoreString(pid, k, defaultKey(list, k)) }) return@forEach
            item(key = "v4_sec_${section}_${pid}_${spec.key}") { PluginSettingRow(spec, p, nav) }
        }
    }
}

/** when 条件里引用的设置项还没写过时，用它声明的默认值比较 */
private fun defaultKey(list: List<PluginExtV4.SettingSpec>, key: String): String =
    list.firstOrNull { it.key == key }?.let { PluginExtV4.settingValue(it).toString() }.orEmpty()

@Composable private fun PluginSettingRow(spec: PluginExtV4.SettingSpec, p: Pal, nav: Nav) {
    val pid = spec.pid
    fun changed(v: Any) {
        if (spec.action.isNotEmpty()) dispatchPluginExtAction(pid, spec.action, nav, payload = JSONObject().put("key", spec.key).put("value", v))
    }
    when (spec.type) {
        "switch" -> {
            val v = PluginExtV4.settingValue(spec) as Boolean
            SwitchRow(spec.title, spec.desc, v) { nv -> PluginExtV4.writeStore(pid, spec.key, nv); changed(nv) }
        }
        "slider" -> {
            val v = (PluginExtV4.settingValue(spec) as Number).toFloat()
            SetLine(spec.title, spec.desc) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        NSlider(v, spec.min..spec.max, onDone = { changed(v) }) { nv ->
                            PluginExtV4.writeStore(pid, spec.key, PluginView.snapStep(nv, spec.min, spec.max, spec.step))
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    T(if (PluginView.sliderWhole(spec.min, spec.max, spec.step)) "${v.toInt()}" else "%.2f".format(v), 13, p.p, 700, mono = true)
                }
            }
        }
        "select" -> if (spec.options.isNotEmpty()) {
            val cur = PluginExtV4.settingValue(spec).toString()
            val idx = spec.options.indexOfFirst { it.key == cur }.coerceAtLeast(0)
            SetLine(spec.title, spec.desc) {
                ChipRow(spec.options.map { it.label }, idx) { i ->
                    val chosen = spec.options[i].value
                    PluginExtV4.writeStore(pid, spec.key, chosen); changed(chosen)
                }
            }
        }
        "color" -> {
            val v = PluginExtV4.settingValue(spec) as String
            SetLine(spec.title, spec.desc) {
                ColorInput(v, p) { nv -> PluginExtV4.writeStore(pid, spec.key, nv); changed(nv) }
            }
        }
        "colors" -> {
            val arr = PluginExtV4.settingValue(spec) as JSONArray
            val cur = (0 until spec.count).map { arr.optString(it).ifEmpty { "#FFFFFFFF" } }
            SetLine(spec.title, spec.desc) {
                cur.forEachIndexed { i, col ->
                    ColorInput(col, p, Modifier.padding(top = if (i == 0) 0.dp else 6.dp)) { nv ->
                        val next = cur.toMutableList().also { it[i] = nv }
                        PluginExtV4.writeStore(pid, spec.key, JSONArray(next).toString()); changed(JSONArray(next))
                    }
                }
            }
        }
        "text" -> {
            val v = PluginExtV4.settingValue(spec) as String
            var draft by remember(v) { mutableStateOf(v) }
            SetLine(spec.title, spec.desc) {
                Box(Modifier.fillMaxWidth().height(40.dp).nbf(1.dp, p.l2).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                    BasicTextField(draft, { nv ->
                        draft = nv.take(spec.maxLength)
                        PluginExtV4.writeStore(pid, spec.key, draft); changed(draft)
                    }, Modifier.fillMaxWidth(), singleLine = true, textStyle = TextStyle(color = p.k, fontSize = 14.sp), cursorBrush = SolidColor(p.p))
                }
            }
        }
        // 直接执行的动作用行内按钮，不再用带箭头的整行（看起来像会进下一级）；开关浮窗的按钮读真实状态（plugins#5）
        "action" -> {
            val act = spec.action.ifEmpty { spec.key }
            val (label, on) = PluginView.actionButton(act, spec.button) { id -> PluginExtV4.overlayVisible(pid, id) }
            Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp).bottomLine().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { T(tr(spec.title), 16); if (spec.desc.isNotEmpty()) T(tr(spec.desc), 13, p.s, lh = 1.4f, lines = 3) }
                Spacer(Modifier.width(12.dp))
                Box(Modifier.press { dispatchPluginExtAction(pid, act, nav) }.then(if (on) Modifier.background(p.k) else Modifier.nbf(1.dp, p.k))
                    .padding(horizontal = 14.dp, vertical = 7.dp)) { T(tr(label), 13, if (on) p.tagFg else p.k, 700) }
            }
        }
    }
}

/** 颜色输入：色块预览 + #RRGGBBAA 文本框；输入合法时才写回，插件读到的永远是合法值 */
@Composable private fun ColorInput(value: String, p: Pal, modifier: Modifier = Modifier, onValid: (String) -> Unit) {
    var draft by remember(value) { mutableStateOf(value) }
    val ok = PluginView.parseRgba(draft) != null
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val swatch = PluginView.parseRgba(value)?.let { Color(it.toInt()) } ?: Color.Transparent
        Box(Modifier.size(28.dp).background(swatch).border(1.dp, p.l2))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(34.dp).nbf(1.dp, if (ok) p.l2 else p.bad).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
            BasicTextField(draft, { nv ->
                draft = nv.trim().take(9)
                val norm = if (draft.startsWith("#")) draft else "#$draft"
                if (PluginView.parseRgba(norm) != null) onValid(norm.uppercase())
            }, Modifier.fillMaxWidth(), singleLine = true, textStyle = TextStyle(color = p.k, fontSize = 13.sp, fontFamily = Mono), cursorBrush = SolidColor(p.p))
        }
    }
}
