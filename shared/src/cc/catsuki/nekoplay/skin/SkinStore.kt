package cc.catsuki.nekoplay

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/** 全局主题 / 皮肤仓库：只换配色的主题和完整皮肤统一管理（内置精选、自定义持久化、热切换与 JSON 导入导出） */
object SkinStore {
    val BUILTINS: List<SkinPack> get() = SkinBuiltins.ALL

    var activeId by mutableStateOf("")
    var customs by mutableStateOf<List<SkinPack>>(emptyList())
    /** 皮肤工坊编辑中的实时预览（离开编辑器自动清空，不污染已保存皮肤） */
    var livePreview by mutableStateOf<SkinPack?>(null)
    private val k get() = Plat.prefs("ui")

    val all: List<SkinPack> get() = BUILTINS + customs
    /** 当前选中的主题 / 皮肤（含编辑器实时预览） */
    private val selectedState = derivedStateOf { livePreview ?: if (activeId.isEmpty()) null else BUILTINS.firstOrNull { it.id == activeId } ?: customs.firstOrNull { it.id == activeId } }
    fun selected(): SkinPack? = selectedState.value
    /** 生效的皮肤结构：每个按钮 / 边框 / 封面都会读，缓存起来；只换配色的主题不算皮肤，控件照常按「界面风格」绘制 */
    private val activeState = derivedStateOf { selectedState.value?.takeUnless { it.paletteOnly } }
    fun active(): SkinPack? = activeState.value
    private val palState = derivedStateOf { selectedState.value?.palette?.toPal() }
    fun activePal(): Pal? = palState.value

    fun load() {
        activeId = k.getString("active_skin", "") ?: ""
        customs = runCatching {
            val arr = JSONArray(k.getString("custom_skins", "[]") ?: "[]")
            (0 until arr.length()).mapNotNull { runCatching { SkinPack.fromJson(arr.getJSONObject(it), builtin = false) }.getOrNull() }
        }.getOrDefault(emptyList())
        migrateLegacyThemes()
        if (activeId.isNotEmpty() && all.none { it.id == activeId }) activeId = ""
    }

    /** 旧版「主题系统」（custom_themes / active_theme）并入这里：自定义主题转成只换配色的皮肤，选中状态在没开皮肤时接过来 */
    private fun migrateLegacyThemes() {
        val rawThemes = k.getString("custom_themes", null)
        val oldActive = k.getString("active_theme", null)
        if (rawThemes == null && oldActive == null) return
        customs = customs + legacyThemesToSkins(rawThemes, all.map { it.id }.toSet())
        if (activeId.isEmpty() && !oldActive.isNullOrEmpty()) activeId = oldActive
        val arr = JSONArray()
        customs.forEach { arr.put(it.toJson()) }
        k.edit().putString("active_skin", activeId).putString("custom_skins", arr.toString()).remove("custom_themes").remove("active_theme").apply()
    }

    /** 写盘防抖：编辑器拖动 / 滑块每帧都会改皮肤，停手 400ms 后才整份写入 */
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var saveJob: Job? = null
    private fun persist() {
        val id = activeId; val list = customs
        saveJob?.cancel()
        saveJob = io.launch {
            delay(400)
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            k.edit().putString("active_skin", id).putString("custom_skins", arr.toString()).apply()
        }
    }

    /** 旧 custom_themes JSON 数组 → 只换配色的皮肤（跳过已存在的 id，坏数据忽略） */
    internal fun legacyThemesToSkins(rawThemes: String?, existingIds: Set<String>): List<SkinPack> {
        val olds = runCatching {
            val arr = JSONArray(rawThemes ?: "[]")
            (0 until arr.length()).mapNotNull { i -> runCatching { ThemePack.fromJson(arr.getJSONObject(i)) }.getOrNull() }
        }.getOrDefault(emptyList())
        val taken = existingIds.toMutableSet()
        return olds.filter { taken.add(it.id) }.map { SkinPack(it.id, it.name, it.author, palette = it.copy(builtin = false)) }
    }

    fun select(id: String) {
        activeId = id
        persist()
    }

    fun saveCustom(pack: SkinPack) {
        val p = pack.copy(builtin = false)
        customs = customs.filter { it.id != p.id } + p
        activeId = p.id
        persist()
    }

    fun deleteCustom(id: String) {
        customs = customs.filter { it.id != id }
        runCatching { java.io.File(skinsDir, id.replace(Regex("[^a-zA-Z0-9_-]"), "_")).takeIf { id.isNotEmpty() }?.deleteRecursively() }
        if (activeId == id) activeId = ""
        persist()
    }

    fun exportCurrent(pal: Pal): String {
        selected()?.let { return exportJson(it) }
        fun Color.hex(): String = "#%02X%02X%02X".format((red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())
        val basePal = ThemePack(
            id = "export_pal_" + System.currentTimeMillis(),
            name = if (pal.dark) "NEKOPLAY 深色" else "NEKOPLAY 浅色",
            author = "NEKOPLAY", dark = pal.dark, flat = Look.flat,
            page = pal.page.hex(), sheet = pal.sheet.hex(), bar = pal.bar.hex(),
            accent = pal.p.hex(), ink = pal.k.hex(), muted = pal.s.hex(),
        )
        return SkinPack(
            id = "skin_" + System.currentTimeMillis(),
            name = basePal.name,
            author = "NEKOPLAY",
            palette = basePal,
            defaultBorder = if (Look.flat) SkinBorder(SkinBorderMode.None, 0f) else SkinBorder(SkinBorderMode.Solid, 1f, "\$ink"),
            defaultShape = SkinShape.uniform(0f),
        ).toJson().toString(2)
    }

    fun importJson(raw: String): SkinPack {
        val o = JSONObject(raw.trim())
        val p = SkinPack.fromJson(o, builtin = false)
        val safeId = if (BUILTINS.any { it.id == p.id }) "custom_" + System.currentTimeMillis() else p.id
        // 图片贴纸：内嵌的图片解出来存到本机皮肤目录；网址、本机其它路径一律丢弃（防止皮肤偷偷联网或读别处的文件）
        val saved = p.copy(id = safeId, builtin = false, layers = p.layers.map { l ->
            if (l.type != "image" || l.asset.isEmpty()) l else l.copy(asset = importAsset(safeId, l.asset))
        })
        saveCustom(saved)
        return saved
    }

    /** 按 default -> category -> buttonId 三级合并按钮皮肤（按皮肤缓存，列表里大量按钮不重复合并） */
    private var btnCacheFor: SkinPack? = null
    private val btnCache = HashMap<String, SkinButtonStyle?>()
    fun resolveButton(id: String, category: String): SkinButtonStyle? {
        val sk = active() ?: return null
        synchronized(btnCache) {
            if (btnCacheFor !== sk) { btnCache.clear(); btnCacheFor = sk }
            return btnCache.getOrPut("$category|$id") {
                val def = sk.buttons["default"]
                val cat = sk.buttons[category]
                val exact = sk.buttons[id]
                if (def == null && cat == null && exact == null) null else (def ?: SkinButtonStyle()).merge(cat).merge(exact)
            }
        }
    }

    fun resolveNode(nodeId: String): SkinNodeStyle? = active()?.nodes?.get(nodeId)

    fun layersFor(page: String, zRange: ClosedFloatingPointRange<Float>): List<SkinLayer> {
        val sk = active() ?: return emptyList()
        return sk.layers.filter { it.visible && it.page == page && it.zIndex in zRange }.sortedBy { it.zIndex }
    }

    private val skinsDir get() = java.io.File(Plat.impl.filesDir, "skins")
    private const val MAX_ASSET = 4 shl 20

    /** 图片贴纸只能来自本机皮肤目录；其它路径返回 null（不加载） */
    fun assetFile(asset: String): java.io.File? {
        if (asset.isEmpty() || "://" in asset || asset.startsWith("data:")) return null
        val root = runCatching { norm(skinsDir.canonicalPath) }.getOrNull() ?: return null
        val f = java.io.File(asset)
        val path = runCatching { norm(f.canonicalPath) }.getOrNull() ?: return null
        return f.takeIf { path.startsWith("$root/") && it.isFile }
    }
    /** 路径规范化（自己解析 . 和 ..，iOS 的 canonicalPath 不会处理；Windows 反斜杠统一成 /） */
    private fun norm(p: String): String {
        val out = ArrayList<String>()
        p.replace('\\', '/').split('/').forEach { seg -> when (seg) { "", "." -> {}; ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex); else -> out += seg } }
        return "/" + out.joinToString("/")
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun importAsset(skinId: String, asset: String): String = when {
        asset.startsWith("data:image/") && ";base64," in asset -> runCatching {
            val bytes = Base64.decode(asset.substringAfter(";base64,"))
            if (bytes.size > MAX_ASSET) "" else saveAsset(skinId, bytes)
        }.getOrDefault("")
        assetFile(asset) != null -> asset
        else -> ""
    }

    /** 导出 JSON：图片贴纸内嵌为 data URI，别的设备导入后也能显示（单张超过 4MB 的不内嵌） */
    @OptIn(ExperimentalEncodingApi::class)
    fun exportJson(pack: SkinPack): String = pack.copy(layers = pack.layers.map { l ->
        if (l.type != "image") l else {
            val f = assetFile(l.asset)
            l.copy(asset = if (f != null && f.length() <= MAX_ASSET) "data:image/png;base64," + Base64.encode(f.readBytes()) else "")
        }
    }).toJson().toString(2)

    /** 保存皮肤贴纸图片到本地目录，返回可供 AsyncImage / SkinLayer 加载的路径 */
    fun saveAsset(skinId: String, bytes: ByteArray): String {
        val safeId = skinId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifEmpty { "custom" }
        val dir = java.io.File(skinsDir, safeId).apply { mkdirs() }
        val f = java.io.File(dir, "img_${System.currentTimeMillis()}.png")
        f.writeBytes(bytes)
        return f.absolutePath
    }
}
