package cc.catsuki.nekoplay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Plugin API v4 通用声明式扩展引擎（纯数据与逻辑层，不依赖界面）：
 * overlays（浮窗）、settings（设置分区）、tray（托盘）、commands（命令/快捷键）、
 * slots（界面插槽）、layoutTokens（布局覆写）、bindings（60fps 原生数据绑定）。
 */
object PluginExtV4 {
    var storeRev by mutableIntStateOf(0); private set
    var overlayRev by mutableIntStateOf(0); private set
    fun bumpStore() { storeRev++ }
    fun bumpOverlay() { overlayRev++ }

    data class OverlaySpec(
        val pid: String, val id: String, val title: String,
        val defaultWidth: Int, val defaultHeight: Int, val minWidth: Int, val minHeight: Int,
        val resizable: Boolean, val clickThroughWhenLocked: Boolean, val autoShowOnPlay: Boolean,
        val layout: JSONObject,
        val surface: String = "",
        val dynamicLayout: Boolean = false,
    ) { val fullKey: String get() = "${pid}:$id" }

    data class OverlayState(
        val visible: Boolean = false, val locked: Boolean = false,
        val x: Int = Int.MIN_VALUE, val y: Int = Int.MIN_VALUE,
        val width: Int = 860, val height: Int = 170, val resetRev: Int = 0,
    )

    data class SettingSpec(
        val pid: String, val section: String, val key: String, val type: String,
        val title: String, val desc: String, val defaultRaw: String?,
        val min: Float = 0f, val max: Float = 100f, val step: Float = 1f,
        val options: List<PluginView.Opt> = emptyList(), val action: String = "", val visibleWhen: String = "",
        val whenCond: JSONObject? = null, val count: Int = 5, val maxLength: Int = 200,
    )

    data class TraySpec(val pid: String, val id: String, val title: String, val action: String, val visibleWhen: String = "")
    data class CommandSpec(val pid: String, val id: String, val title: String, val defaultHotkey: String, val action: String)
    data class SlotSpec(val pid: String, val slot: String, val id: String, val title: String, val icon: String, val action: String, val visibleWhen: String = "")

    private val overlayPrefs by lazy { Plat.prefs("plugin_overlays") }
    private val resetRevs = HashMap<String, Int>()
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun overlayState(spec: OverlaySpec): OverlayState {
        overlayRev
        val k = spec.fullKey
        return OverlayState(
            visible = overlayPrefs.getBoolean("${k}_vis", false),
            locked = overlayPrefs.getBoolean("${k}_lock", false),
            x = overlayPrefs.getInt("${k}_x", Int.MIN_VALUE),
            y = overlayPrefs.getInt("${k}_y", Int.MIN_VALUE),
            width = overlayPrefs.getInt("${k}_w", spec.defaultWidth).coerceAtLeast(spec.minWidth),
            height = overlayPrefs.getInt("${k}_h", spec.defaultHeight).coerceAtLeast(spec.minHeight),
            resetRev = synchronized(resetRevs) { resetRevs[k] ?: 0 },
        )
    }

    fun setOverlayVisible(pid: String, id: String, visible: Boolean) {
        overlayPrefs.edit().putBoolean("${pid}:${id}_vis", visible).apply(); bumpOverlay()
    }

    fun setOverlayLocked(pid: String, id: String, locked: Boolean) {
        overlayPrefs.edit().putBoolean("${pid}:${id}_lock", locked).apply(); bumpOverlay()
    }

    fun setOverlayBounds(pid: String, id: String, x: Int, y: Int, w: Int, h: Int) {
        val k = "${pid}:$id"
        overlayPrefs.edit().putInt("${k}_x", x).putInt("${k}_y", y).putInt("${k}_w", w).putInt("${k}_h", h).apply()
    }

    fun resetOverlay(pid: String, id: String) {
        val k = "${pid}:$id"
        overlayPrefs.edit().remove("${k}_x").remove("${k}_y").remove("${k}_w").remove("${k}_h").apply()
        synchronized(resetRevs) { resetRevs[k] = (resetRevs[k] ?: 0) + 1 }
        bumpOverlay()
    }

    /**
     * surface: 'desklyric' 的浮窗没有自己的窗口（5.1）：开关、锁定、回正、查询都落到共用的桌面歌词窗口。
     * 桌面端启动时由 DeskLyric 登记；没有桌面歌词的平台不登记，按普通浮窗记状态。
     */
    interface DeskSurface {
        /** 这个样式是否就是当前选中的桌面歌词样式 */
        fun selected(fullKey: String): Boolean
        /** visible = true：选中这个样式并打开桌面歌词；false：这个样式正显示时关掉桌面歌词 */
        fun show(fullKey: String, visible: Boolean)
        fun setLocked(locked: Boolean?)
        fun reset()
        fun state(fullKey: String): JSONObject
        /** 选中的样式属于 pid 且不在 keep 里时回落经典样式 */
        fun release(pid: String, keep: Set<String>)
    }
    @Volatile var deskSurface: DeskSurface? = null

    /** 插件停用、卸载、收回 overlay 权限，或新版本不再提供选中的样式：回落经典样式，之后不自动切回（5.1） */
    fun releaseDeskStyles(pid: String, keep: Set<String> = emptySet()) { deskSurface?.release(pid, keep) }

    private fun isDeskSurface(pid: String, id: String): Boolean =
        Plugins.get(pid)?.let { s -> overlaysOf(s).any { it.id == id && it.surface == "desklyric" } } == true

    /** 锁定和回正只在这个样式正被选中时生效，插件不能动别的样式的窗口 */
    private fun deskOp(desk: DeskSurface, key: String, op: String, arg: Any?): String? {
        when (op) {
            "show" -> desk.show(key, true)
            "hide" -> desk.show(key, false)
            "toggle" -> desk.show(key, !desk.state(key).optBoolean("visible"))
            "lock" -> if (desk.selected(key)) desk.setLocked(arg as? Boolean)
            "reset" -> if (desk.selected(key)) desk.reset()
            "state" -> return desk.state(key).toString()
        }
        return null
    }

    internal fun handleOverlayOp(pid: String, op: String, id: String, arg: Any?): String? {
        if (id.isEmpty()) return null
        deskSurface?.takeIf { isDeskSurface(pid, id) }?.let { return deskOp(it, "$pid:$id", op, arg) }
        val k = "${pid}:$id"
        return when (op) {
            "show" -> { setOverlayVisible(pid, id, true); null }
            "hide" -> { setOverlayVisible(pid, id, false); null }
            "toggle" -> { setOverlayVisible(pid, id, !overlayPrefs.getBoolean("${k}_vis", false)); null }
            "lock" -> { setOverlayLocked(pid, id, (arg as? Boolean) ?: !overlayPrefs.getBoolean("${k}_lock", false)); null }
            "reset" -> { resetOverlay(pid, id); null }
            "state" -> JSONObject()
                .put("visible", overlayPrefs.getBoolean("${k}_vis", false))
                .put("locked", overlayPrefs.getBoolean("${k}_lock", false))
                .put("x", overlayPrefs.getInt("${k}_x", Int.MIN_VALUE))
                .put("y", overlayPrefs.getInt("${k}_y", Int.MIN_VALUE))
                .put("width", overlayPrefs.getInt("${k}_w", 0))
                .put("height", overlayPrefs.getInt("${k}_h", 0)).toString()
            else -> null
        }
    }

    fun overlaysOf(s: JsSource): List<OverlaySpec> {
        if (!s.allowed("overlay")) return emptyList()
        return s.contrib.optJSONArray("overlays").objs().mapNotNull { o ->
            val id = o.optString("id").ifEmpty { return@mapNotNull null }
            val defSize = o.optJSONArray("defaultSize"); val minSize = o.optJSONArray("minSize")
            val dw = (defSize?.optInt(0, 860) ?: o.optInt("width", 860)).coerceIn(180, 2400)
            val dh = (defSize?.optInt(1, 170) ?: o.optInt("height", 170)).coerceIn(48, 1200)
            val mw = (minSize?.optInt(0, 320) ?: o.optInt("minWidth", 320)).coerceIn(120, dw)
            val mh = (minSize?.optInt(1, 80) ?: o.optInt("minHeight", 80)).coerceIn(40, dh)
            OverlaySpec(
                s.id, id, o.optString("title").ifEmpty { s.name }, dw, dh, mw, mh,
                o.optBoolean("resizable", true), o.optBoolean("clickThroughWhenLocked", true),
                o.optBoolean("autoShowOnPlay", false), o.optJSONObject("layout") ?: JSONObject(),
                o.optString("surface").lowercase().trim(), o.optBoolean("dynamicLayout", false),
            )
        }
    }

    fun settingsOf(s: JsSource): List<SettingSpec> = s.contrib.optJSONArray("settings").objs().mapNotNull { o ->
        val key = o.optString("key").ifEmpty { o.optString("id") }.ifEmpty { return@mapNotNull null }
        val defVal = o.opt("default")?.takeIf { it != JSONObject.NULL }?.let { if (it is String) JSONObject.quote(it) else it.toString() }
        val (lo, hi) = PluginView.sliderRange(o.optDouble("min", 0.0).toFloat(), o.optDouble("max", 100.0).toFloat())
        SettingSpec(
            s.id, o.optString("section").lowercase().ifEmpty { "adv" }, key, o.optString("type").lowercase().ifEmpty { "switch" },
            o.optString("title").ifEmpty { key }, o.optString("desc"), defVal,
            lo, hi,
            o.optDouble("step", 1.0).toFloat().coerceAtLeast(0.01f), PluginView.parseOptions(o.optJSONArray("options")),
            o.optString("action"), o.optString("visibleWhen"), o.optJSONObject("when"),
            o.optInt("count", 5).coerceIn(2, 6), o.optInt("maxLength", 200).coerceIn(1, 200),
        )
    }

    /** 插件声明的全部设置项的当前值（已校验，缺省用 default），供 layout(ctx) 的 ctx.settings 使用；动作按钮没有值，不放进去 */
    fun settingValues(pid: String): JSONObject {
        val s = Plugins.get(pid) ?: return JSONObject()
        val out = JSONObject()
        for (sp in settingsOf(s)) if (sp.type != "action") out.put(sp.key, settingValue(sp))
        return out
    }

    fun settingValue(sp: SettingSpec): Any {
        val def = sp.defaultRaw?.let { runCatching { JSONArray("[$it]").opt(0) }.getOrNull() }
        return when (sp.type) {
            "switch" -> readStoreBool(sp.pid, sp.key, def == true)
            // 经字符串转回 Double：0.92f 直接 toDouble() 会变成 0.9200000166893005，插件拿到的要和写进去的一样
            "slider" -> readStoreFloat(sp.pid, sp.key, (def as? Number)?.toFloat() ?: sp.min).coerceIn(sp.min, sp.max).toString().toDouble()
            "select" -> {
                val cur = readStoreString(sp.pid, sp.key, def?.toString().orEmpty())
                (sp.options.firstOrNull { it.key == cur } ?: sp.options.firstOrNull { it.key == def?.toString() } ?: sp.options.firstOrNull())?.value ?: ""
            }
            "color" -> readStoreString(sp.pid, sp.key, "").takeIf { PluginView.parseRgba(it) != null }
                ?: (def as? String)?.takeIf { PluginView.parseRgba(it) != null } ?: "#FFFFFFFF"
            "colors" -> JSONArray(PluginView.parseColors(readStoreString(sp.pid, sp.key, "").ifEmpty { (def as? JSONArray)?.toString() }, sp.count))
            "text" -> readStoreString(sp.pid, sp.key, def?.toString().orEmpty()).take(sp.maxLength)
            else -> JSONObject.NULL
        }
    }

    fun trayOf(s: JsSource): List<TraySpec> = if (!s.allowed("tray")) emptyList() else s.contrib.optJSONArray("tray").objs().mapNotNull { o ->
        val id = o.optString("id").ifEmpty { return@mapNotNull null }
        TraySpec(s.id, id, o.optString("title").ifEmpty { id }, o.optString("action").ifEmpty { id }, o.optString("visibleWhen"))
    }

    fun commandsOf(s: JsSource): List<CommandSpec> = s.contrib.optJSONArray("commands").objs().mapNotNull { o ->
        val id = o.optString("id").ifEmpty { return@mapNotNull null }
        CommandSpec(s.id, id, o.optString("title").ifEmpty { id }, o.optString("defaultHotkey"), o.optString("action").ifEmpty { id })
    }

    fun slotsOf(s: JsSource): List<SlotSpec> = s.contrib.optJSONArray("slots").objs().mapNotNull { o ->
        val slot = o.optString("slot").lowercase().ifEmpty { return@mapNotNull null }
        val id = o.optString("id").ifEmpty { return@mapNotNull null }
        SlotSpec(s.id, slot, id, o.optString("title").ifEmpty { id }, o.optString("icon"), o.optString("action").ifEmpty { id }, o.optString("visibleWhen"))
    }

    fun overlays(): List<OverlaySpec> = Plugins.enabled.flatMap { overlaysOf(it) }
    fun deskLyricOverlays(): List<OverlaySpec> = overlays().filter { it.surface == "desklyric" }
    fun standaloneOverlays(): List<OverlaySpec> = overlays().filter { it.surface.isEmpty() }
    fun settings(section: String): List<SettingSpec> {
        val styles = deskLyricOverlays()
        val selected = styles.firstOrNull { it.fullKey == DeskLyric.styleKey }?.pid.orEmpty()
        return settingsOnPage(section, Plugins.enabled.flatMap { settingsOf(it) }, styles.mapTo(HashSet()) { it.pid }, selected)
    }

    /**
     * 设置项显示在哪个设置页（#26）。桌面歌词样式的设置写 `desklyric`；
     * 这个分区出现前插件只能写 `lyric`，所以提供了桌面歌词样式的插件写在 `lyric` 的设置也归到桌面歌词子页。
     * 桌面歌词子页只显示当前选中样式所属插件的设置；没有提供样式的插件写在 `desklyric` 的设置照常显示。
     */
    fun settingsOnPage(section: String, all: List<SettingSpec>, stylePids: Set<String>, selectedPid: String): List<SettingSpec> {
        val sec = section.lowercase()
        return all.filter { s ->
            val page = if (s.section == "lyric" && s.pid in stylePids) "desklyric" else s.section
            page == sec && (sec != "desklyric" || s.pid !in stylePids || s.pid == selectedPid)
        }
    }
    fun trayItems(): List<TraySpec> = Plugins.enabled.flatMap { trayOf(it) }
    fun commands(): List<CommandSpec> = Plugins.enabled.flatMap { commandsOf(it) }
    fun slots(slot: String): List<SlotSpec> = Plugins.enabled.flatMap { slotsOf(it) }.filter { it.slot == slot.lowercase() }

    /** 布局参数覆写（如 player.lyrics.topMinDp）：后启用的已授权插件优先 */
    fun layoutTokenFloat(key: String, default: Float, min: Float = Float.NEGATIVE_INFINITY, max: Float = Float.POSITIVE_INFINITY): Float {
        var out = default
        for (s in Plugins.enabled) {
            if (!s.allowed("layout")) continue
            val tokens = s.contrib.optJSONObject("layoutTokens") ?: continue
            if (tokens.has(key)) {
                val v = tokens.optDouble(key, Double.NaN)
                if (!v.isNaN()) out = v.toFloat().coerceIn(min, max)
            }
        }
        return out
    }

    fun readStoreBool(pid: String, key: String, default: Boolean = false): Boolean {
        storeRev
        return when (Plugins.get(pid)?.storeRaw(key)?.let(::unquote)?.lowercase()) { "true", "1" -> true; "false", "0" -> false; else -> default }
    }

    fun readStoreFloat(pid: String, key: String, default: Float = 0f): Float {
        storeRev; return Plugins.get(pid)?.storeRaw(key)?.let(::unquote)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: default
    }

    /** 插件用 nk.storage 写进去的值按 JSON 存：字符串 "0.5" 存成带引号的文本，读数字 / 开关时去掉引号再解析 */
    private fun unquote(raw: String): String = raw.trim().let { if (it.length >= 2 && it.startsWith("\"") && it.endsWith("\"")) it.substring(1, it.length - 1).trim() else it }

    fun readStoreString(pid: String, key: String, default: String = ""): String {
        storeRev
        val raw = Plugins.get(pid)?.storeRaw(key) ?: return default
        return runCatching { JSONArray("[$raw]").optString(0, default) }.getOrDefault(raw)
    }

    fun writeStore(pid: String, key: String, value: Any?) {
        val s = Plugins.get(pid) ?: return
        val raw = when (value) { null -> null; is Boolean, is Number -> value.toString(); else -> JSONObject.quote(value.toString()) }
        runCatching { s.writeStoreRaw(key, raw) }
    }

    /** 统一执行内置命令（player.* / overlay.* / lyric.offset:<deltaMs>） */
    fun runBuiltinCommand(cmd: String, pid: String, overlayId: String = ""): Boolean {
        val parts = cmd.split(':', limit = 2)
        val op = parts[0].trim(); val oid = parts.getOrNull(1)?.trim().orEmpty().ifEmpty { overlayId }
        return when (op) {
            "player.toggle" -> { mainScope.launch { runCatching { Engine.toggle() } }; true }
            "player.play" -> { mainScope.launch { runCatching { if (!Engine.state.value.playing) Engine.toggle() } }; true }
            "player.pause" -> { mainScope.launch { runCatching { if (Engine.state.value.playing) Engine.pause() } }; true }
            "player.next" -> { mainScope.launch { runCatching { Engine.next() } }; true }
            "player.prev" -> { mainScope.launch { runCatching { Engine.prev() } }; true }
            "overlay.show" -> { if (oid.isNotEmpty()) handleOverlayOp(pid, "show", oid, null); true }
            "overlay.hide" -> { if (oid.isNotEmpty()) handleOverlayOp(pid, "hide", oid, null); true }
            "overlay.toggle" -> { if (oid.isNotEmpty()) handleOverlayOp(pid, "toggle", oid, null); true }
            "overlay.lock" -> { if (oid.isNotEmpty()) handleOverlayOp(pid, "lock", oid, true); true }
            "overlay.unlock" -> { if (oid.isNotEmpty()) handleOverlayOp(pid, "lock", oid, false); true }
            "overlay.toggleLock" -> { if (oid.isNotEmpty()) handleOverlayOp(pid, "lock", oid, null); true }
            "overlay.reset" -> { if (oid.isNotEmpty()) handleOverlayOp(pid, "reset", oid, null); true }
            "lyric.offset" -> {
                val delta = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
                val tid = Engine.state.value.current?.id
                if (tid != null && delta != 0L) LyricOffset.set(tid, LyricOffset.of(tid) + delta)
                true
            }
            else -> false
        }
    }

    /** 返回已安装的旧版接口插件（API v1），供界面提醒升级或清理 */
    fun legacyPlugins(): List<JsSource> = Plugins.list.value.filter { it.legacyApi }

    /** 清理已卸载插件残留的 prefs（plugin_overlays 与 plugins 里的 caps/media/contrib 缓存） */
    fun purgeOrphanPrefs(): Int {
        val alive = Plugins.list.value.map { it.id }.toSet()
        var removed = 0
        val ov = overlayPrefs; val ovEd = ov.edit()
        for (k in ov.all().keys) {
            val pid = k.substringBefore(':', "")
            if (pid.isNotEmpty() && pid !in alive) { ovEd.remove(k); removed++ }
        }
        ovEd.apply()
        val pl = Plat.prefs("plugins"); val plEd = pl.edit()
        val prefixes = listOf("caps_", "media_", "contrib_")
        for (k in pl.all().keys) {
            val pref = prefixes.firstOrNull { k.startsWith(it) } ?: continue
            val pid = k.removePrefix(pref).substringBeforeLast('_', "")
            if (pid.isNotEmpty() && pid !in alive) { plEd.remove(k); removed++ }
        }
        plEd.apply()
        return removed
    }

    private fun JSONArray?.objs(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()
}

/** 原生高频数据绑定与表达式求值（60fps 渲染直驱，JS 零帧循环） */
object PluginBindings {
    data class Ctx(
        val pid: String, val hovered: Boolean = false, val locked: Boolean = false,
        val playing: Boolean = false, val hasTranslation: Boolean = false, val track: Track? = null,
        val lyricCurrent: String = "", val lyricNext: String = "", val lyricTranslation: String = "",
    )

    /** 奇偶固定槽位算法（如类 QQ 双行交错歌词）：偶数句永在 even(0) 槽，奇数句永在 odd(1) 槽 */
    fun lyricSlotIndex(cur: Int, count: Int, parity: Int): Int? {
        if (count <= 0) return null
        val c = cur.coerceIn(0, count - 1)
        val next = (c + 1).takeIf { it < count }
        return if (c % 2 == parity) c else next
    }

    fun wordProgress(line: LyricLine?, posMs: Long, nextLineMs: Long, karaokeWordsOnly: Boolean = false): Float {
        if (line == null) return 0f
        val words = line.words
        if (!words.isNullOrEmpty()) {
            val total = words.sumOf { it.s.length }
            if (total > 0) {
                var done = 0f
                for (w in words) done += w.s.length * ((posMs - w.t).toFloat() / w.d.coerceAtLeast(1L)).coerceIn(0f, 1f)
                return (done / total).coerceIn(0f, 1f)
            }
        }
        if (karaokeWordsOnly) return 1f
        return ((posMs - line.t).toFloat() / (nextLineMs - line.t).coerceAtLeast(300L)).coerceIn(0f, 1f)
    }

    fun evalBool(expr: String, ctx: Ctx): Boolean {
        val trimmed = expr.trim()
        if (trimmed.isEmpty()) return true
        return trimmed.split("||").any { orPart -> orPart.split("&&").all { evalAtom(it.trim(), ctx) } }
    }

    private fun evalAtom(raw: String, ctx: Ctx): Boolean {
        if (raw.isEmpty()) return true
        if (raw.startsWith("!")) return !evalAtom(raw.substring(1).trim(), ctx)
        return when (raw) {
            "true" -> true; "false" -> false
            "\$window.hovered" -> ctx.hovered; "\$window.locked" -> ctx.locked
            "\$player.playing" -> ctx.playing; "\$lyric.hasTranslation" -> ctx.hasTranslation
            else -> if (raw.startsWith("\$store.")) PluginExtV4.readStoreBool(ctx.pid, raw.removePrefix("\$store."), false) else false
        }
    }

    fun evalText(tpl: String, ctx: Ctx): String {
        if ('$' !in tpl) return tpl
        fun resolve(token: String): String = when (token) {
            "\$track.title" -> ctx.track?.title ?: "NEKOPLAY"
            "\$track.artist" -> ctx.track?.artist ?: ""
            "\$track.album" -> ctx.track?.album ?: ""
            "\$lyric.current" -> ctx.lyricCurrent
            "\$lyric.next" -> ctx.lyricNext
            "\$lyric.translation" -> ctx.lyricTranslation
            else -> if (token.startsWith("\$store.")) PluginExtV4.readStoreString(ctx.pid, token.removePrefix("\$store."), "") else token
        }
        if (tpl.startsWith("$") && " " !in tpl && "{{" !in tpl) return resolve(tpl)
        return Regex("""\{\{(\$[a-zA-Z0-9_.-]+)\}\}""").replace(tpl) { m -> resolve(m.groupValues[1]) }
    }
}
