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
        target == "settings" -> { nav.player = false; nav.push(Page.Settings) }
        target == "coverflow" -> { nav.player = false; nav.push(Page.CoverFlow) }
        target == "player" -> if (Engine.state.value.current != null) nav.player = true
        target == "search" -> { nav.player = false; nav.push(Page.Search) }
    }
}

/** 插件 onAction / action 的返回值：{ toast?, open?, reloadLyrics? } */
fun applyPluginResult(nav: Nav, r: JSONObject?) {
    if (r == null) return
    r.optString("toast").ifEmpty { r.optString("message") }.takeIf { it.isNotEmpty() }?.let { nav.toast = it }
    if (r.optBoolean("reloadLyrics")) LyricCache.clear()
    r.optString("open").takeIf { it.isNotEmpty() }?.let { openPluginTarget(nav, it) }
}

/** 菜单里的插件动作：调插件 onAction(id, { track }) */
fun runPluginAction(nav: Nav, a: PluginBridge.Action, t: Track?) {
    uiScope.launch {
        runCatching { Plugins.dispatchPageAction(a.pid, a.id, JSONObject().put("track", t?.let { PluginBridge.trackJson(it) } ?: JSONObject.NULL)) }
            .onSuccess { applyPluginResult(nav, it); Plugins.bump() }
            .onFailure { nav.toast = "「${a.title}」执行失败：${it.message}" }
    }
}

/** 曲目菜单里追加插件动作 */
fun pluginActionItems(nav: Nav, t: Track, where: String = "track"): List<SheetItem> =
    PluginBridge.actions(where).map { a -> SheetItem(a.title) { runPluginAction(nav, a, t) } }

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
