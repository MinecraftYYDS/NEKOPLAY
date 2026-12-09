package cc.catsuki.nekoplay

/**
 * 插件权限模型（Plugin API v3 冻结版，见 docs/plugin-api.md「安全模型」）。
 *
 * - 插件在 @permissions 里「声明」要什么；用户「授予」了什么另外记在本机。实际生效 = 声明 ∩ 授予。
 * - 低风险权限（本地存储、动效、界面小调整）装上就给；中 / 高风险权限安装或更新前要用户确认，之后可以在详情页单独收回。
 * - 更新时只对「新出现的」中高风险权限再问一次；用户收回过的权限更新后也不会自己回来。
 */
object PluginPerms {
    enum class Risk { LOW, MID, HIGH }
    class Perm(val id: String, val label: String, val desc: String, val risk: Risk)

    /** 全部权限（冻结：只增不减，含义不变） */
    val ALL = listOf(
        Perm("storage", "本地存储", "保存插件自己的设置和缓存（与其它插件隔离）", Risk.LOW),
        Perm("motion.profile", "界面动效", "替换界面的动画曲线与转场", Risk.LOW),
        Perm("sensor.tilt", "重力感应", "读取手机倾斜角度做视差效果", Risk.LOW),
        Perm("ui.sidebar", "界面调整", "临时收起侧栏", Risk.LOW),
        Perm("overlay", "桌面悬浮窗", "创建透明置顶的自定义悬浮窗（如桌面歌词、信息挂件）", Risk.LOW),
        Perm("tray", "托盘菜单", "在系统托盘右键菜单中添加快捷操作项", Risk.LOW),
        Perm("layout", "布局微调", "覆写播放页等界面的命名布局参数", Risk.LOW),
        Perm("hotkeys", "全局快捷键", "注册系统级全局快捷键（窗口未聚焦时也能响应）", Risk.MID),
        Perm("network", "联网", "访问互联网上的服务", Risk.MID),
        Perm("player.read", "读取播放状态", "知道你正在听什么、播放进度和播放队列", Risk.MID),
        Perm("player.control", "播放控制", "播放、暂停、切歌、跳转进度、替换播放列表（包含读取播放状态）", Risk.MID),
        Perm("library.read", "读取曲库", "读取你的歌单、喜欢的歌和播放历史", Risk.MID),
        Perm("lyric", "处理歌词", "拿到正在显示的歌词并修改（翻译、罗马音等）", Risk.MID),
        Perm("lan", "本机与局域网", "访问本机或局域网里的设备（自建服务器、本地模型、路由器等）", Risk.HIGH),
        Perm("lan.serve", "向局域网提供歌曲", "把本地或已下载的歌临时放到局域网地址上，让音箱、电视等设备来拉取播放（投放用）", Risk.HIGH),
    )
    private val BY_ID = ALL.associateBy { it.id }
    private val ALIAS = mapOf("net" to "network", "http" to "network", "local-network" to "lan", "lyrics" to "lyric")
    fun of(id: String): Perm? = BY_ID[id]
    fun label(id: String) = BY_ID[id]?.label ?: id
    fun risk(id: String) = BY_ID[id]?.risk ?: Risk.MID

    /** 头注释里的权限名统一成标准名；不认识的名字保留（显示为未知权限，按中风险处理，但不会给出任何能力） */
    fun normalize(raw: Collection<String>): Set<String> = raw.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.map { ALIAS[it] ?: it }.toSet()
    /** 从脚本文本读声明的权限（不运行脚本） */
    fun declaredIn(text: String): Set<String> =
        normalize(Regex("""^\s*//\s*@permissions\s+(.+)$""", RegexOption.MULTILINE).find(text.take(4000))?.groupValues?.get(1)?.split(',') ?: emptyList())
    /** 头注释 // @hosts a.com, *.b.com：声明后只能访问这些域名（及其子域名） */
    fun hostsIn(meta: Map<String, String>): List<String> = meta["hosts"]?.split(',')?.map { it.trim().lowercase().removePrefix("*.").removePrefix(".") }?.filter { it.isNotEmpty() } ?: emptyList()
    fun hostAllowed(host: String, allow: List<String>) = allow.isEmpty() || allow.any { host == it || host.endsWith(".$it") }

    /** 不运行脚本先看一眼：给权限确认框用 */
    class Inspect(val id: String, val name: String, val version: String, val api: Int, val declared: Set<String>, val hosts: List<String>, val need: Set<String>, val update: Boolean)
    fun inspect(text: String): Inspect {
        val meta = Regex("""^\s*//\s*@(\w+)\s+(.+)$""", RegexOption.MULTILINE).findAll(text.take(4000)).associate { it.groupValues[1] to it.groupValues[2].trim() }
        val id = meta["id"]?.takeIf { Regex("[A-Za-z0-9_\\-]+").matches(it) } ?: throw SourceError("不是 NEKOPLAY 插件：脚本开头要有「// @id 名字」")
        val api = meta["api"]?.toIntOrNull() ?: 1
        val raw = normalize(meta["permissions"]?.split(',') ?: emptyList())
        val type = meta["type"]?.lowercase().orEmpty()
        val declared = raw + (if (api >= 2) emptySet() else setOfNotNull(if (type.isEmpty() || type == "source" || raw.isEmpty()) "network" else null))
        return Inspect(id, meta["name"] ?: id, meta["version"] ?: "0", api, declared, hostsIn(meta), needConsent(id, declared), Plugins.get(id) != null)
    }

    private val prefs by lazy { Plat.prefs("plugin_perms") }
    /** 授予记录：null 表示从没记录过（老版本装的插件，第一次读到时按「声明的都授予」迁移） */
    fun granted(id: String): Set<String>? = prefs.getStringSet("g_$id", null)
    /** 用户看过（确认过或收回过）的权限：更新时只问没看过的 */
    fun seen(id: String): Set<String> = prefs.getStringSet("s_$id", null) ?: granted(id) ?: emptySet()
    fun record(id: String, granted: Set<String>, seen: Set<String>) { prefs.edit().putStringSet("g_$id", granted).putStringSet("s_$id", seen + granted).apply() }
    fun forget(id: String) { prefs.edit().remove("g_$id").remove("s_$id").apply(); PluginSessions.forget(id) }
    fun set(id: String, perm: String, on: Boolean) {
        val g = granted(id) ?: emptySet()
        record(id, if (on) g + perm else g - perm, seen(id) + perm)
        if (!on && perm == "overlay") PluginExtV4.releaseDeskStyles(id)
        if (!on && perm == "lan.serve") Plat.impl.lan?.stop(id, null)
        if (!on && (perm == "network" || perm == "lan")) PluginSessions.closeAll(id)
    }

    /** 安装 / 更新前要用户确认的权限：声明了、中高风险、用户还没看过的 */
    fun needConsent(id: String, declared: Set<String>): Set<String> = declared.filter { risk(it) != Risk.LOW } .toSet() - seen(id)
    /** 用户确认后实际授予：之前授予且仍声明的 + 这次同意的 + 低风险的；收回过的不会回来 */
    fun grantAfter(id: String, declared: Set<String>, approved: Set<String>): Set<String> =
        ((granted(id) ?: emptySet()) intersect declared) + (approved intersect declared) + declared.filter { risk(it) == Risk.LOW }
}
