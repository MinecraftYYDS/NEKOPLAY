package cc.catsuki.nekoplay

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Plugin API v3：规范化的宿主能力（见 docs/plugin-api.md）。
 *
 * 原则：本体只提供稳定、通用的「积木」——播放控制、曲库读取、界面请求、定时器、入口 / 动作挂载点、页面控件；
 * 具体功能写在插件里，新增功能不需要更新本体。能力只增不减，插件用 nk.host.has(名字) 判断宿主支不支持。
 */
object PluginBridge {
    const val API = 3
    /** 本宿主支持的能力名（只增不减；新增能力时在这里登记，插件按名字探测） */
    val FEATURES = listOf(
        "player.read", "player.control", "library.read", "ui.toast", "ui.open", "ui.openUrl", "ui.refresh",
        "timer", "entries.nav", "entries.home", "actions.track", "events.track", "events.play", "events.like",
        "nodes.switch", "nodes.slider", "nodes.select", "nodes.input", "nodes.image", "nodes.item", "nodes.progress", "nodes.tracks",
        "lyric.transform", "page.route",
    )

    /** 插件挂到界面上的入口（侧栏 / 曲库列表、主页快捷入口），点了打开插件页面并带上 route */
    class Entry(val pid: String, val id: String, val title: String, val icon: String, val where: Set<String>, val route: String)
    /** 插件挂到曲目菜单里的动作（列表长按、播放页「更多」），点了调插件 onAction(id, {track}) */
    class Action(val pid: String, val id: String, val title: String, val where: Set<String>)

    /** 插件对界面的请求：toast 提示、打开页面、打开网址、刷新自己的页面（界面层收集处理，数据层不依赖界面） */
    data class UiReq(val pid: String, val kind: String, val value: String)
    val ui = MutableSharedFlow<UiReq>(extraBufferCapacity = 32)

    fun entriesOf(s: JsSource): List<Entry> = s.contrib.optJSONArray("entries").objs().mapNotNull { o ->
        val id = o.optString("id").ifEmpty { return@mapNotNull null }
        Entry(s.id, id, o.optString("title").ifEmpty { s.name }, o.optString("icon"), o.optJSONArray("where").strs().ifEmpty { setOf("nav") }, o.optString("route", id))
    }
    fun actionsOf(s: JsSource): List<Action> = s.contrib.optJSONArray("actions").objs().mapNotNull { o ->
        val id = o.optString("id").ifEmpty { return@mapNotNull null }
        Action(s.id, id, o.optString("title").ifEmpty { id }, o.optJSONArray("where").strs().ifEmpty { setOf("track") })
    }
    /** 已启用插件在某个位置的入口 / 动作（界面直接读，Plugins.rev 变了会重组） */
    fun entries(where: String) = Plugins.enabledFeatures.flatMap { entriesOf(it) }.filter { where in it.where }
    fun actions(where: String) = Plugins.enabledFeatures.flatMap { actionsOf(it) }.filter { where in it.where }

    fun trackJson(t: Track): JSONObject = JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("album", t.album)
        .put("duration", t.durationMs).put("cover", t.cover ?: "").put("source", if (Plugins.isPlugin(t.id)) Plugins.pidOf(t.id) else if (t.local) "local" else "")
    fun tracksJson(l: List<Track>, max: Int = 500) = JSONArray().apply { l.take(max).forEach { put(trackJson(it)) } }

    /** 插件给宿主的曲目：音源插件给的是自己的原始 id，自动加上「@插件id:」；其它插件给的是宿主 id，原样用 */
    internal fun trackFrom(s: JsSource, o: JSONObject): Track {
        val id = o.optString("id")
        val own = s.isSource && !id.startsWith("@") && !id.startsWith("local:") && !id.startsWith("dav:")
        if (own) return Plugins.track(s.id, o)
        // 宿主 id：本地歌要带上文件地址才能放，优先用宿主已知的那份
        (if (id.startsWith("local:")) LocalMusic.byId(id) else null)?.let { return it }
        Plugins.trackFor(id).takeIf { it.title.isNotEmpty() }?.let { return it }
        return Track(id, o.optString("title"), o.optString("artist").ifEmpty { "未知艺人" }, o.optString("album"),
            o.optLong("duration"), o.optString("cover").ifEmpty { null })
    }

    private fun playerState(): String {
        val st = Engine.state.value
        return JSONObject().put("playing", st.playing).put("loading", st.loading).put("index", st.index).put("mode", st.mode.name.lowercase())
            .put("position", Engine.position.value).put("queueSize", st.queue.size).put("track", st.current?.let { trackJson(it) } ?: JSONObject.NULL).toString()
    }

    private val main = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    /** 播放控制要回到主线程（安卓播放器只能在主线程操作） */
    private fun onMain(block: () -> Unit) { main.launch { runCatching(block) } }

    private fun need(s: JsSource, vararg perms: String) {
        if (perms.none { it in s.permissions }) throw SourceError("插件「${s.name}」未声明 ${perms.first()} 权限")
    }

    /** 注入 __nk3：v3 宿主函数（在 JsSource.start 里调用） */
    internal fun install(s: JsSource, q: QuickJs) {
        q.define("__nk3") {
            function("features") { _ -> JSONArray(FEATURES).toString() }
            function("player") { args ->
                val op = args[0] as String
                val a = (args.getOrNull(1) as? String)?.let { JSONArray(it) } ?: JSONArray()
                if (op == "state") { need(s, "player.read", "player.control"); return@function playerState() }
                if (op == "queue") { need(s, "player.read", "player.control"); return@function tracksJson(Engine.state.value.queue).toString() }
                need(s, "player.control")
                when (op) {
                    "play" -> onMain { if (!Engine.state.value.playing) Engine.toggle() }
                    "pause" -> onMain { if (Engine.state.value.playing) Engine.pause() }
                    "toggle" -> onMain { Engine.toggle() }
                    "next" -> onMain { Engine.next() }
                    "prev" -> onMain { Engine.prev() }
                    "seek" -> a.optLong(0).let { ms -> onMain { Engine.seek(ms.coerceAtLeast(0)) } }
                    "playTracks" -> {
                        val l = a.optJSONArray(0).objs().map { trackFrom(s, it) }.filter { it.id.isNotEmpty() }
                        if (l.isNotEmpty()) onMain { Engine.playList(l, a.optInt(1).coerceIn(0, l.size - 1), a.optBoolean(2)) }
                    }
                    "enqueue" -> a.optJSONObject(0)?.let { trackFrom(s, it) }?.takeIf { it.id.isNotEmpty() }?.let { t ->
                        val next = a.optBoolean(1); onMain { if (next) Engine.enqueueNext(t) else Engine.enqueue(t) }
                    }
                    else -> throw SourceError("不支持的播放操作：$op")
                }
                null
            }
            function("library") { args ->
                need(s, "library.read")
                when (args[0] as String) {
                    "playlists" -> JSONArray().apply {
                        Store.playlists.value.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("count", it.count).put("cover", it.cover ?: "").put("liked", it.liked)) }
                    }.toString()
                    "likedIds" -> JSONArray(Store.likedIds.value.toList()).toString()
                    "recent" -> tracksJson(Store.recents.value, ((args.getOrNull(1) as? Number)?.toInt() ?: 100).coerceIn(1, 500)).toString()
                    else -> "[]"
                }
            }
            function("ui") { args -> ui.tryEmit(UiReq(s.id, args[0] as String, (args.getOrNull(1) as? String).orEmpty())); null }
            function("timer") { args -> s.timerStart((args[0] as Number).toLong(), (args[1] as Number).toLong(), args[2] as Boolean); null }
            function("untimer") { args -> s.timerStop((args[0] as Number).toLong()); null }
        }
    }

    /** v3 的 JS 部分：nk.player / nk.library / nk.ui / setTimeout 等，在 prelude 之后注入 */
    val prelude = """
        (() => {
          const P = (op, ...a) => { const r = __nk3.player(op, JSON.stringify(a)); return r == null ? null : JSON.parse(r); };
          const feats = JSON.parse(__nk3.features());
          nk.host.api = $API; nk.host.features = feats; nk.host.has = (f) => feats.indexOf(f) >= 0;
          nk.player = { state: () => P('state'), queue: () => P('queue'), play: () => P('play'), pause: () => P('pause'), toggle: () => P('toggle'),
            next: () => P('next'), prev: () => P('prev'), seek: (ms) => P('seek', ms),
            playTracks: (tracks, start, shuffle) => P('playTracks', tracks || [], start || 0, !!shuffle),
            enqueue: (track, next) => P('enqueue', track, !!next) };
          nk.library = { playlists: () => JSON.parse(__nk3.library('playlists')), likedIds: () => JSON.parse(__nk3.library('likedIds')),
            recent: (n) => JSON.parse(__nk3.library('recent', n || 100)) };
          nk.ui = { toast: (m) => __nk3.ui('toast', String(m)), open: (t) => __nk3.ui('open', String(t)), openUrl: (u) => __nk3.ui('url', String(u)),
            refresh: () => __nk3.ui('refresh', '') };
          const T = {}; let tid = 0;
          const oops = (e) => nk.log('timer', String(e));
          globalThis.__fire = (id) => { const t = T[id]; if (!t) return; if (!t.rep) delete T[id];
            try { const r = t.fn(); if (r && r.catch) r.catch(oops); } catch (e) { oops(e); } };
          const add = (fn, ms, rep) => { if (typeof fn !== 'function') return 0; const id = ++tid; T[id] = { fn, rep }; __nk3.timer(id, Number(ms) || 0, rep); return id; };
          const clr = (id) => { if (T[id]) { delete T[id]; __nk3.untimer(id); } };
          globalThis.setTimeout = (fn, ms) => add(fn, ms, false); globalThis.setInterval = (fn, ms) => add(fn, ms, true);
          globalThis.clearTimeout = clr; globalThis.clearInterval = clr;
          nk.sleep = (ms) => new Promise(r => setTimeout(r, ms));
          globalThis.__contrib = () => { const s = globalThis.source || {};
            return JSON.stringify({ entries: Array.isArray(s.entries) ? s.entries : [], actions: Array.isArray(s.actions) ? s.actions : [] }); };
        })();
    """.trimIndent()

    /** 定时器：一次性至少 50ms、重复至少 1 秒，每个插件最多 32 个；有定时器在跑时插件不会被空闲回收 */
    internal fun timerLoop(s: JsSource, id: Long, ms: Long, repeat: Boolean): Job = s.scope.launch {
        val wait = if (repeat) ms.coerceAtLeast(1000) else ms.coerceAtLeast(50)
        do {
            delay(wait)
            s.lock.withLock { s.touch(); s.js?.evaluate<Any?>("__fire($id)", filename = "timer.js") }
        } while (repeat && isActive)
        if (!repeat) s.timerDone(id)
    }

    private fun JSONArray?.objs(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()
    private fun JSONArray?.strs(): Set<String> = this?.let { a -> (0 until a.length()).map { a.optString(it).lowercase() }.filter { it.isNotEmpty() }.toSet() } ?: emptySet()
}
