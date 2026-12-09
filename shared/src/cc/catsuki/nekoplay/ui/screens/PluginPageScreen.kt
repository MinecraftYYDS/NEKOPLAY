package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Plugin API v2 声明式页面宿主：
 * 任意 @type page / feature 插件只要导出 render(ctx) 和 onAction(action, payload)，
 * 即可在 Android / macOS / Windows / Linux / iOS 五端原生 60/120fps 渲染并随插件热更新，无需重编本体。
 */
@Composable fun PluginPageScreen(pid: String, route: String = "") {
    val nav = LocalNav.current
    val p = c
    val scope = rememberCoroutineScope()
    val st by Engine.state.collectAsState()
    val pls by Store.playlists.collectAsState()
    val rec by Store.recents.collectAsState()
    var seq by remember(pid) { mutableIntStateOf(0) }
    var tree by remember(pid) { mutableStateOf<JSONObject?>(null) }
    var loading by remember(pid) { mutableStateOf(true) }
    var err by remember(pid) { mutableStateOf<String?>(null) }

    fun buildCtx(): JSONObject = JSONObject().apply {
        put("hostVersion", APP_VERSION)
        put("api", PluginBridge.API)
        put("route", route)
        put("platform", Plat.impl.name)
        put("lang", I18n.active)
        put("wide", Screen.wide)
        put("landscape", Screen.landscape)
        put("playing", st.playing)
        st.current?.let { t ->
            put("track", JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("album", t.album).put("cover", t.cover ?: ""))
        }
        put("playlistCount", pls.size)
        put("recentCount", rec.size)
    }

    fun applyHostResult(r: JSONObject?) {
        if (r == null) return
        Plugins.bump()
        applyPluginResult(nav, r, pid)
        if (r.optBoolean("refresh", true)) seq++
    }

    val sessions by SourceSessions.changes.collectAsState()
    LaunchedEffect(pid, route, seq, Plugins.rev, pluginRefresh[pid], sessions) {
        loading = tree == null
        runCatching { Plugins.renderPage(pid, buildCtx()) }
            .onSuccess { tree = it; err = if (it == null) "插件未实现 render(ctx) 接口" else null }
            .onFailure { err = it.message ?: it.toString() }
        loading = false
    }

    val dispatch: (String, JSONObject?) -> Unit = { act, payload ->
        scope.launch {
            runCatching { Plugins.dispatchPageAction(pid, act, payload) }
                .onSuccess { applyHostResult(it) }
                .onFailure { nav.toast = "执行失败：${it.message}" }
        }
    }

    when {
        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { T("LOADING PLUGIN UI…", 12, p.s, mono = true) }
        err != null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { T(err ?: "", 13, p.bad, lines = 4) }
        tree != null -> LazyColumn(Modifier.fillMaxSize().widthIn(max = 900.dp), contentPadding = PaddingValues(18.dp)) {
            item { PluginNodeView(tree!!, pid, dispatch) }
        }
    }
}
