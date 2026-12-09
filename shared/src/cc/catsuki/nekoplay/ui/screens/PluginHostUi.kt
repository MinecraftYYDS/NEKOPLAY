package cc.catsuki.nekoplay

import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/** 插件请求刷新自己的页面：pid → 次数（页面按这个重新 render） */
val pluginRefresh = mutableStateMapOf<String, Int>()
private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/**
 * 打开插件指定的目标：
 * plugin:<id>[/<route>]、plugins（插件中心）、settings、coverflow、player（播放页）、search（搜索页）
 */
fun openPluginTarget(nav: Nav, target: String) {
    when {
        target.startsWith("plugin:") -> target.removePrefix("plugin:").let { nav.player = false; nav.push(Page.PluginPage(it.substringBefore('/'), it.substringAfter('/', ""))) }
        target == "plugins" -> { nav.player = false; nav.push(Page.PluginMgr) }
        target.startsWith("settings:") -> { nav.player = false; nav.push(Page.SetSub(target.removePrefix("settings:"))) }
        target == "settings" -> { nav.player = false; nav.push(Page.Settings) }
        target == "coverflow" -> { nav.player = false; nav.push(Page.CoverFlow) }
        target == "player" -> if (Engine.state.value.current != null) nav.player = true
        target == "search" -> { nav.player = false; nav.push(Page.Search) }
    }
}

/** 插件 onAction / action 的返回值：{ toast?, open?, reloadLyrics? } */
fun applyPluginResult(nav: Nav, r: JSONObject?, pid: String? = null) {
    if (r == null) return
    r.optString("toast").ifEmpty { r.optString("message") }.takeIf { it.isNotEmpty() }?.let { nav.toast = it }
    if (r.optBoolean("reloadLyrics")) LyricCache.clear()
    r.optString("open").takeIf { it.isNotEmpty() }?.let { openPluginTarget(nav, it) }
    val auth = r.optJSONObject("auth") ?: return
    val source = pid?.let { Plugins.get(it) }?.takeIf { Plugins.on(it.id) } ?: return
    val slot = SourceSessions.slot(source)?.takeIf { it == auth.optString("slot") } ?: return
    when (auth.optString("op")) {
        "open" -> {
            nav.player = false
            nav.push(Page.PluginLogin(source.id, slot, auth.optString("mode").ifEmpty { null }))
        }
        "remove" -> nav.sheet = SheetSpec("移除独立播放会话？", source.name, listOf(
            SheetItem("移除", danger = true) {
                uiScope.launch {
                    try {
                        if (SourceSessions.remove(source, slot)) {
                            nav.toast = "已移除独立播放会话"
                            Plugins.bump()
                        }
                    } catch (_: Exception) { nav.toast = "无法移除独立播放会话" }
                }
            },
        ))
    }
}

/** 菜单里的插件动作：调插件 onAction(id, { track }) */
fun runPluginAction(nav: Nav, a: PluginBridge.Action, t: Track?) {
    uiScope.launch {
        runCatching { Plugins.dispatchMenuAction(a.pid, a.id, JSONObject().put("track", t?.let { PluginBridge.trackJson(it) } ?: JSONObject.NULL)) }
            .onSuccess { applyPluginResult(nav, it); Plugins.bump() }
            .onFailure { nav.toast = "「${a.title}」执行失败：${it.message}" }
    }
}

/**
 * 拼曲目菜单：内置项（带 id）先去掉插件隐藏的，再把插件动作按 before / after 插到对应位置，
 * 锚点不存在（比如被隐藏了、这首歌没有这一项）或没写的放到最后。
 */
fun withPluginMenu(nav: Nav, t: Track, builtin: List<Pair<String, SheetItem>>, where: String = "track"): List<SheetItem> {
    val hidden = PluginBridge.menuHidden()
    val out = builtin.filter { (id, _) -> id !in hidden }.toMutableList()
    val acts = PluginBridge.actions(where).filter { it.showsFor(t) }
    val tail = mutableListOf<SheetItem>()
    for (a in acts) {
        val item = SheetItem(a.title, danger = a.danger) { runPluginAction(nav, a, t) }
        // 同一个锚点有多个插件动作时按声明顺序排：after 插在这个锚点已插入的插件项后面
        val i = when {
            a.before.isNotEmpty() -> out.indexOfFirst { it.first == a.before }
            a.after.isNotEmpty() -> out.indexOfLast { it.first == a.after || it.first == "${a.after}+" }.let { if (it < 0) -1 else it + 1 }
            else -> -1
        }
        if (i < 0) tail += item else out.add(i, (if (a.after.isNotEmpty()) "${a.after}+" else "") to item)
    }
    return out.map { it.second } + tail
}

/** 收集插件发来的界面请求（放在 Root 里，整个 App 只有一个） */
@Composable fun PluginUiBus(nav: Nav) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    @Suppress("DEPRECATION") val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    LaunchedEffect(Unit) {
        PluginBridge.ui.collect { r ->
            val name = Plugins.get(r.pid)?.name ?: r.pid
            when (r.kind) {
                "toast" -> nav.toast = r.value.take(200)
                // 后台插件不能随便把用户带走：只有用户正在看这个插件的页面时才跳转
                "open" -> if ((nav.stack.lastOrNull() as? Page.PluginPage)?.id == r.pid && !nav.player) openPluginTarget(nav, r.value)
                "refresh" -> pluginRefresh[r.pid] = (pluginRefresh[r.pid] ?: 0) + 1
                // 写剪贴板同样只在用户看着这个插件页面时允许（防止后台偷偷替换剪贴板内容）
                "copy" -> if ((nav.stack.lastOrNull() as? Page.PluginPage)?.id == r.pid && !nav.player) {
                    clip.setText(androidx.compose.ui.text.AnnotatedString(r.value)); nav.toast = "已复制"
                }
                // 打开外部网址一定先问用户，插件不能自己跳走
                "url" -> if (r.value.startsWith("https://") || r.value.startsWith("http://")) nav.sheet = SheetSpec("插件「$name」想打开网址", r.value.take(300), listOf(
                    SheetItem("在浏览器打开") { runCatching { uri.openUri(r.value) }.onFailure { nav.toast = "打不开浏览器" } },
                ))
            }
        }
    }
}
