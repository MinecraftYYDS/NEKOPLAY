package cc.catsuki.nekoplay

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil

/**
 * 画面插件节点的纯逻辑部分（不依赖界面，规范见 docs/plugin-api-v4.md 第 5 节）：
 * 颜色解析、lyricLine 别名展开、扫色进度、间奏倒计时、同组自适应字号、设置项条件与取值。
 */
object PluginView {
    /** 主题变量名（5.4），由界面层换成当前皮肤的颜色 */
    val THEME_TOKENS = setOf("\$accent", "\$k", "\$s", "\$l1", "\$l2", "\$l3", "\$bg", "\$sheet", "\$bad")

    /** '#RRGGBB' / '#RRGGBBAA' → ARGB；不合法返回 null */
    fun parseRgba(raw: String?): Long? {
        val h = raw?.trim()?.removePrefix("#") ?: return null
        if (h.any { it !in "0123456789abcdefABCDEF" }) return null
        val v = h.toLongOrNull(16) ?: return null
        return when (h.length) {
            6 -> 0xFF000000L or v
            8 -> ((v and 0xFF) shl 24) or (v shr 8)
            else -> null
        }
    }

    /** 颜色值是否合法：主题变量或 6 / 8 位十六进制 */
    fun isColor(raw: String?): Boolean = raw != null && (raw.trim() in THEME_TOKENS || parseRgba(raw) != null)

    /** 填充：单色或渐变（5.4）。colors 里是原始颜色字符串（十六进制或主题变量） */
    data class Fill(val colors: List<String>, val horizontal: Boolean = false)

    fun parseFill(v: Any?): Fill? = when (v) {
        is String -> if (isColor(v)) Fill(listOf(v.trim())) else null
        is JSONObject -> {
            val arr = v.optJSONArray("colors")
            val cs = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optString(it)?.takeIf(::isColor) }.take(5)
            if (cs.isEmpty()) null else Fill(cs, v.optString("gradient") == "horizontal")
        }
        else -> null
    }

    /**
     * 把 v4 首版的 lyricLine 节点展开成等价的 text 节点（5.3 对照表）。
     * 返回 null 表示该槽位没有文字（宿主留一点高度占位）。
     */
    /**
     * 设置项显示在哪个设置页（#26）。桌面歌词样式的设置写 `desklyric`；
     * 这个分区出现前插件只能写 `lyric`，所以提供了桌面歌词样式的插件写在 `lyric` 的设置也归到桌面歌词子页。
     * 桌面歌词子页只显示当前选中样式所属插件的设置；没有提供样式的插件写在 `desklyric` 的设置照常显示。
     */
    fun settingsOnPage(section: String, all: List<PluginExtV4.SettingSpec>, stylePids: Set<String>, selectedPid: String): List<PluginExtV4.SettingSpec> {
        val sec = section.lowercase()
        return all.filter { s ->
            val page = if (s.section == "lyric" && s.pid in stylePids) "desklyric" else s.section
            page == sec && (sec != "desklyric" || s.pid !in stylePids || s.pid == selectedPid)
        }
    }

    /**
     * 设置页 action 项按钮上的字（plugins#5）：插件写了 button 就用它；
     * overlay.toggle / show / hide 按浮窗真实状态显示「显示」或「隐藏」；其它动作是「执行」。
     * 返回 第一个是文字，第二个表示是否处于「已打开」状态（按钮实心）。
     */
    fun actionButton(action: String, button: String, visible: (String) -> Boolean): Pair<String, Boolean> {
        val parts = action.trim().split(':', limit = 2)
        val id = parts.getOrNull(1)?.trim().orEmpty()
        val toggle = parts[0].trim().lowercase() == "overlay.toggle" && id.isNotEmpty()
        val on = toggle && visible(id)
        if (button.isNotBlank()) return button.trim() to on
        return when {
            toggle -> (if (on) "隐藏" else "显示") to on
            parts[0].trim().lowercase() == "overlay.show" && id.isNotEmpty() -> "显示" to false
            parts[0].trim().lowercase() == "overlay.hide" && id.isNotEmpty() -> "隐藏" to false
            else -> "执行" to false
        }
    }

    /** 节点树里有没有需要逐帧走的东西：扫色、实时值、lyricLine（自带扫色）。没有时不开逐帧时钟 */
    fun usesClock(node: JSONObject, depth: Int = 0): Boolean {
        if (depth > 16) return false
        if (node.has("sweep") || node.optJSONObject("text")?.has("live") == true || node.optString("type").equals("lyricLine", true)) return true
        return listOf("children", "items").any { k ->
            val a = node.optJSONArray(k) ?: return@any false
            (0 until a.length()).any { i -> a.optJSONObject(i)?.let { usesClock(it, depth + 1) } == true }
        }
    }

    fun expandLyricLine(node: JSONObject, lines: List<LyricLine>, curIdx: Int, fallbackTitle: String): JSONObject? {
        val bind = node.optString("bind", "\$lyric.current")
        val idx = when (bind) {
            "\$lyric.next" -> curIdx + 1
            "\$lyric.slot(even)" -> PluginBindings.lyricSlotIndex(curIdx, lines.size, 0) ?: -1
            "\$lyric.slot(odd)" -> PluginBindings.lyricSlotIndex(curIdx, lines.size, 1) ?: -1
            else -> curIdx
        }
        val translation = bind == "\$lyric.translation"
        val text = when {
            translation -> lines.getOrNull(curIdx)?.tr.orEmpty()
            else -> lines.getOrNull(idx)?.text.orEmpty()
        }.ifEmpty { if (bind == "\$lyric.current" && lines.isEmpty()) fallbackTitle else "" }
        if (text.isEmpty()) return null
        val size = node.optDouble("size", 28.0)
        val out = JSONObject()
            .put("type", "text").put("text", text).put("align", node.optString("align", "center"))
            .put("font", JSONObject().put("size", size).put("weight", if (node.optBoolean("bold", true)) 800 else 500))
            .put("fill", legacyColor(node.optString("color"), "#FFFFFF"))
        if (node.has("visibleWhen")) out.put("visibleWhen", node.optString("visibleWhen"))
        if (node.optBoolean("stroke", true)) {
            out.put("stroke", JSONObject().put("color", legacyColor(node.optString("strokeColor"), "#000000CC")).put("width", size * 0.24))
        }
        if (!translation && node.optBoolean("karaoke", true) && idx >= 0) {
            out.put("sweep", JSONObject().put("line", idx).put("fill", legacyColor(node.optString("activeColor"), "\$accent"))
                .put("mode", if (node.optBoolean("karaokeWordsOnly", false)) "words" else "auto"))
        }
        return out
    }

    /** lyricLine 的颜色是 v4 首版的 #AARRGGBB 写法，转成规范的 #RRGGBBAA */
    private fun legacyColor(raw: String, def: String): String {
        val h = raw.trim().removePrefix("#")
        return when {
            h.length == 8 && parseRgba(raw) != null -> "#" + h.substring(2) + h.substring(0, 2)
            isColor(raw) -> raw.trim()
            else -> def
        }
    }

    /**
     * 第 [line] 句此刻的扫色进度（5.6）：在当前句之前为 1，之后为 0，当前句按时间轴。
     * mode：auto 有逐字按逐字，没有按整句匀速；words 只按逐字，没有逐字时整句点亮；line 整句匀速。
     */
    fun sweepProgress(lines: List<LyricLine>, line: Int, curIdx: Int, posMs: Long, mode: String = "auto"): Float {
        if (line < 0 || line >= lines.size || curIdx < 0) return 0f
        if (line < curIdx) return 1f
        if (line > curIdx) return 0f
        val l = lines[line]
        val nextT = lines.getOrNull(line + 1)?.t ?: (l.t + 4000L)
        val hasWords = !l.words.isNullOrEmpty()
        return when {
            mode == "line" || (mode == "auto" && !hasWords) -> ((posMs - l.t).toFloat() / (nextT - l.t).coerceAtLeast(300L)).coerceIn(0f, 1f)
            !hasWords -> 1f
            else -> PluginBindings.wordProgress(l, posMs, nextT, true)
        }
    }

    /** 当前句结束时间：有逐字取最后一个字的结束，否则取下一句开始 */
    fun lineEnd(lines: List<LyricLine>, i: Int): Long {
        val l = lines.getOrNull(i) ?: return 0L
        val w = l.words?.lastOrNull()
        return w?.let { it.t + it.d } ?: (lines.getOrNull(i + 1)?.t ?: (l.t + 4000L))
    }

    /**
     * 此刻是否没有在唱（ctx.instrumental 与 live: 'interlude' 共用，5.2 / 5.6）：
     * 没有歌词、第一句之前、当前句是空行、当前句逐字已唱完；
     * 没有逐字的普通歌词，到下一句间隔 ≥ 8 秒且当前句已过 4 秒也算。
     */
    fun isIdle(lines: List<LyricLine>, curIdx: Int, posMs: Long): Boolean {
        if (lines.isEmpty() || curIdx < 0 || posMs < lines[0].t) return true
        val cur = lines.getOrNull(curIdx) ?: return true
        if (cur.text.isBlank()) return true
        if (!cur.words.isNullOrEmpty()) return posMs >= lineEnd(lines, curIdx)
        val next = lines.getOrNull(curIdx + 1) ?: return false
        return next.t - cur.t >= 8000L && posMs > cur.t + 4000L && posMs < next.t
    }

    /** 间奏倒计时（5.6 live: interlude）：不在唱时，只在下一句开始前 max 秒内显示点数，否则返回 0 */
    fun interludeDots(lines: List<LyricLine>, curIdx: Int, posMs: Long, max: Int = 3): Int {
        if (lines.isEmpty() || max <= 0 || !isIdle(lines, curIdx, posMs)) return 0
        val nextT = if (posMs < lines[0].t) lines[0].t else lines.getOrNull(curIdx + 1)?.t ?: return 0
        val left = nextT - posMs
        if (left <= 0 || left > max * 1000L) return 0
        return ceil(left / 1000.0).toInt().coerceIn(1, max)
    }

    fun formatPosition(posMs: Long): String {
        val s = (posMs.coerceAtLeast(0L) / 1000L)
        return "%d:%02d".format(s / 60, s % 60)
    }

    /** 同组字号（5.5）：各节点「放得下需要的比例」取最小值，不超过 1，不小于 min */
    fun fitScale(ratios: Collection<Float>, min: Float): Float =
        (ratios.minOrNull() ?: 1f).coerceAtMost(1f).coerceAtLeast(min.coerceIn(0.1f, 1f))

    // ---------- 设置项（5.7） ----------

    /** select 的选项：value 是存储值（字符串或数字的原始 JSON 文本），label 是显示文字 */
    data class Opt(val value: Any, val label: String) { val key: String get() = value.toString() }

    fun parseOptions(arr: JSONArray?): List<Opt> = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
        when (val o = arr?.opt(i)) {
            is JSONObject -> o.opt("value")?.takeIf { it is String || it is Number }?.let { v -> Opt(v, o.optString("label").ifEmpty { v.toString() }) }
            is String -> Opt(o, o)
            is Number -> Opt(o, o.toString())
            else -> null
        }
    }

    /** 滑块上下限：写反时交换，相等时上限加 1，界面不会除以零、coerceIn 不会抛异常 */
    fun sliderRange(min: Float, max: Float): Pair<Float, Float> {
        val lo = minOf(min, max); val hi = maxOf(min, max)
        return lo to (if (hi > lo) hi else lo + 1f)
    }

    /** 拖动时按 step 从 min 起对齐并去掉浮点尾数；step 不小于整个范围时（多半是没写 step）只去尾数 */
    fun snapStep(v: Float, min: Float, max: Float, step: Float): Float {
        val x = v.toDouble().coerceIn(min.toDouble(), max.toDouble())
        val snapped = if (step > 0f && step < max - min) (min + kotlin.math.round((x - min) / step) * step).coerceIn(min.toDouble(), max.toDouble()) else x
        return (kotlin.math.round(snapped * 10000.0) / 10000.0).toFloat()
    }

    /** 滑块数值显示：上下限和 step 都是整数时显示整数，否则两位小数 */
    fun sliderWhole(min: Float, max: Float, step: Float): Boolean = step >= 1f && min % 1f == 0f && max % 1f == 0f

    /** when: { key: value }，所有键的当前值都等于给定值才显示 */
    fun whenMatches(cond: JSONObject?, read: (String) -> String?): Boolean {
        if (cond == null) return true
        return cond.keys().asSequence().all { k -> read(k) == cond.opt(k)?.toString() }
    }

    /** colors 设置项存的 JSON 数组：只保留合法颜色，数量不超过 count */
    fun parseColors(raw: String?, count: Int): List<String> = runCatching { JSONArray(raw ?: "[]") }.getOrDefault(JSONArray()).let { a ->
        (0 until a.length()).mapNotNull { a.optString(it).takeIf { c -> parseRgba(c) != null } }.take(count.coerceIn(2, 6))
    }
}
