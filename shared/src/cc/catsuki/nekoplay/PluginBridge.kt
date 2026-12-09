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
    const val API = 4
    /** 本宿主支持的能力名（只增不减；新增能力时在这里登记，插件按名字探测） */
    val FEATURES = listOf(
        "player.read", "player.control", "library.read", "ui.toast", "ui.open", "ui.openUrl", "ui.refresh",
        "timer", "entries.nav", "entries.home", "actions.track", "events.track", "events.play", "events.like",
        "nodes.switch", "nodes.slider", "nodes.select", "nodes.input", "nodes.image", "nodes.item", "nodes.progress", "nodes.tracks",
        "lyric.transform", "page.route", "crypto.sha", "crypto.hmac", "ui.copy", "net.hosts", "perms.query", "menu.track", "meters.bar",
        "overlay.window", "overlay.surface", "overlay.layoutFn", "settings.section", "tray.menu", "commands", "layout.tokens", "lyric.binding",
        "view.box", "view.style", "view.fit", "view.sweep", "view.live", "view.transition", "view.toolbarColor",
        "settings.when", "settings.color", "settings.text", "settings.desklyric", "settings.button",
    )
    /** 平台支持了才有的能力 */
    fun features(): List<String> = FEATURES + PluginBase.FEATURES + SourceSessions.features +
        (if (Plat.impl.lan != null) listOf("lan.serve", "lan.discover") else emptyList())
    /** 事件 / 钩子需要的权限：没有就收不到（插件拿不到你在听什么） */
    val HOOK_PERMS = mapOf("onTrackChange" to "player.read", "onPlayState" to "player.read", "onPlayerChange" to "player.read", "onLikeChange" to "library.read", "transformLyric" to "lyric")
    fun hookAllowed(s: JsSource, fn: String) = HOOK_PERMS[fn]?.let { s.allowed(it) } ?: true

    /** 插件挂到界面上的入口（侧栏 / 曲库列表、主页快捷入口），点了打开插件页面并带上 route */
    class Entry(val pid: String, val id: String, val title: String, val icon: String, val where: Set<String>, val route: String)
    /**
     * 插件挂到曲目菜单里的动作（列表长按、播放页「更多」），点了调插件 onAction(id, {track})。
     * after / before：插到某个内置项（见 [TRACK_MENU_IDS]）后面 / 前面，不写放最后；
     * sources：只对这些来源的歌显示（插件 id，本地歌是 "local"），不写都显示；danger：红字
     */
    class Action(val pid: String, val id: String, val title: String, val where: Set<String>,
        val after: String = "", val before: String = "", val sources: Set<String> = emptySet(), val danger: Boolean = false) {
        fun showsFor(t: Track) = sources.isEmpty() || sourceOf(t) in sources
    }
    /** 曲目菜单内置项的 id（插件用 after / before 定位，用 menu.hide 隐藏）；只增不减 */
    val TRACK_MENU_IDS = listOf("next", "queue", "like", "artist", "album", "addToPlaylist", "removeFromPlaylist", "download", "deleteDownload",
        "comments", "wiki", "card", "offset", "effects", "vst", "similar", "playlists")
    /** 歌的来源：插件 id，本地 / WebDAV 的歌是 "local" */
    fun sourceOf(t: Track) = if (t.local) "local" else if (Plugins.isPlugin(t.id)) Plugins.pidOf(t.id) else ""

    /** 插件对界面的请求：toast 提示、打开页面、打开网址、刷新自己的页面（界面层收集处理，数据层不依赖界面） */
    data class UiReq(val pid: String, val kind: String, val value: String)
    val ui = MutableSharedFlow<UiReq>(extraBufferCapacity = 32)

    fun entriesOf(s: JsSource): List<Entry> = s.contrib.optJSONArray("entries").objs().mapNotNull { o ->
        val id = o.optString("id").ifEmpty { return@mapNotNull null }
        Entry(s.id, id, o.optString("title").ifEmpty { s.name }, o.optString("icon"), o.optJSONArray("where").strs().ifEmpty { setOf("nav") }, o.optString("route", id))
    }
    fun actionsOf(s: JsSource): List<Action> = s.contrib.optJSONArray("actions").objs().mapNotNull { o ->
        val id = o.optString("id").ifEmpty { return@mapNotNull null }
        Action(s.id, id, o.optString("title").ifEmpty { id }.take(40), o.optJSONArray("where").strs().ifEmpty { setOf("track") },
            o.optString("after"), o.optString("before"), o.optJSONArray("sources").strs(), o.optBoolean("danger"))
    }
    /** 插件要隐藏的内置菜单项：menu: { hide: ['vst', …] }（只认 TRACK_MENU_IDS 里的） */
    fun menuHiddenOf(s: JsSource): Set<String> = s.contrib.optJSONObject("menu")?.optJSONArray("hide").strs().filter { it in TRACK_MENU_IDS }.toSet()
    fun menuHidden(): Set<String> = Plugins.enabled.flatMapTo(mutableSetOf()) { menuHiddenOf(it) }
    /** 已启用插件在某个位置的入口 / 动作（界面直接读，Plugins.rev 变了会重组） */
    fun entries(where: String) = Plugins.enabled.filter { it.isFeature || SourceSessions.slot(it) != null }.flatMap { entriesOf(it) }.filter { where in it.where }
    fun actions(where: String) = Plugins.enabled.flatMap { actionsOf(it) }.filter { where in it.where }

    fun trackJson(t: Track): JSONObject = JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("album", t.album)
        .put("duration", t.durationMs).put("cover", t.cover ?: "").put("source", if (Plugins.isPlugin(t.id)) Plugins.pidOf(t.id) else if (t.local) "local" else "")
    fun tracksJson(l: List<Track>, max: Int = Int.MAX_VALUE) = JSONArray().apply { (if (max < l.size) l.take(max) else l).forEach { put(trackJson(it)) } }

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

    /** 文本按 UTF-8 取字节；enc 为 base64 时先解码 */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    private fun bytesOf(v: String, enc: String?) = if (enc == "base64") kotlin.io.encoding.Base64.decode(v) else v.encodeToByteArray()

    private val main = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    /** 播放控制要回到主线程（安卓播放器只能在主线程操作） */
    private fun onMain(block: () -> Unit) { main.launch { runCatching(block) } }

    private fun need(s: JsSource, vararg perms: String) {
        if (perms.none { s.allowed(it) }) throw SourceError("插件「${s.name}」没有 ${perms.first()} 权限（未声明或已被收回）")
    }

    /** 注入 __nk3：v3 宿主函数（在 JsSource.start 里调用） */
    internal fun install(s: JsSource, q: QuickJs) {
        q.define("__nk3") {
            function("features") { _ -> JSONArray(features()).toString() }
            function("authStatus") { args ->
                if (s.isolated) throw SourceError("独立会话回调不能查询其他会话")
                val slot = args[1] as String
                s.asyncStart((args[0] as Number).toLong()) {
                    val status = SourceSessions.snapshot(s, slot).status
                    JSONObject().put("state", status).put("web", Plat.impl.hasIsolatedWebView && status != "unsupported").toString()
                }
                null
            }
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
                    "recent" -> tracksJson(Store.recents.value, ((args.getOrNull(1) as? Number)?.toInt() ?: 100).coerceAtLeast(1)).toString()
                    else -> "[]"
                }
            }
            function("ui") { args ->
                if (s.isolated) return@function null
                val kind = args[0] as String
                val raw = (args.getOrNull(1) as? String).orEmpty()
                val text = if (kind == "toast") raw.take(4000) else raw
                ui.tryEmit(UiReq(s.id, kind, text)); null
            }
            function("allowed") { args -> PluginPerms.normalize(listOf(args[0] as String)).firstOrNull()?.let { s.allowed(it) } ?: false }
            function("hash") { args -> Sha.hex(Sha.hash(args[0] as String, bytesOf(args[1] as String, args.getOrNull(2) as? String))) }
            function("hmac") { args -> Sha.hex(Sha.hmac(args[0] as String, bytesOf(args[1] as String, args.getOrNull(3) as? String), bytesOf(args[2] as String, args.getOrNull(3) as? String))) }
            function("timer") { args -> s.timerStart((args[0] as Number).toLong(), (args[1] as Number).toLong(), args[2] as Boolean); null }
            function("untimer") { args -> s.timerStop((args[0] as Number).toLong()); null }
            function("overlay") { args ->
                need(s, "overlay")
                val op = args[0] as String
                val oid = (args.getOrNull(1) as? String).orEmpty()
                val arg = args.getOrNull(2)
                PluginExtV4.handleOverlayOp(s.id, op, oid, arg)
            }
            function("lan") { args ->
                val op = args[0] as String
                val a = (args.getOrNull(1) as? String).orEmpty(); val b = (args.getOrNull(2) as? String).orEmpty()
                need(s, if (op == "discover") "lan" else "lan.serve")
                val host = Plat.impl.lan ?: throw SourceError("这个平台不支持局域网投放")
                when (op) {
                    "serve" -> LanCast.serve(s, host, trackFrom(s, JSONObject(a.ifEmpty { "{}" })), JSONObject(b.ifEmpty { "{}" }).optString("peer").ifEmpty { null }).toString()
                    "stop" -> host.stop(s.id, a.ifEmpty { null })
                    "discover" -> {
                        val o = JSONObject(b.ifEmpty { "{}" })
                        val st = o.optString("st").filter { it.code in 0x21..0x7e }
                        s.asyncStart(a.toLong()) { LanCast.discoverJson(host, st, o.optLong("timeout", 2_500)) }; null
                    }
                    else -> throw SourceError("不支持的局域网操作：$op")
                }
            }
            function("cmd") { args ->
                if (s.isolated) return@function null
                val cmd = args[0] as String
                if (cmd.startsWith("player.")) need(s, "player.control")
                if (cmd.startsWith("overlay.")) need(s, "overlay")
                PluginExtV4.runBuiltinCommand(cmd, s.id)
                null
            }
        }
    }

    /** v3 的 JS 部分：nk.player / nk.library / nk.ui / setTimeout 等，在 prelude 之后注入 */
    val prelude = """
        (() => {
          const P = (op, ...a) => { const r = __nk3.player(op, JSON.stringify(a)); return r == null ? null : JSON.parse(r); };
          const feats = JSON.parse(__nk3.features());
          nk.host.api = $API; nk.host.features = feats; nk.host.has = (f) => feats.indexOf(f) >= 0;
          nk.auth = {
            status: (slot) => __later(id => __nk3.authStatus(id, String(slot))).then(JSON.parse),
            open: ({ slot, mode } = {}) => ({ auth: { op: 'open', slot, mode } }),
            remove: (slot) => ({ auth: { op: 'remove', slot } }),
          };
          nk.player = { state: () => P('state'), queue: () => P('queue'), play: () => P('play'), pause: () => P('pause'), toggle: () => P('toggle'),
            next: () => P('next'), prev: () => P('prev'), seek: (ms) => P('seek', ms),
            playTracks: (tracks, start, shuffle) => P('playTracks', tracks || [], start || 0, !!shuffle),
            enqueue: (track, next) => P('enqueue', track, !!next) };
          nk.library = { playlists: () => JSON.parse(__nk3.library('playlists')), likedIds: () => JSON.parse(__nk3.library('likedIds')),
            recent: (n) => JSON.parse(__nk3.library('recent', n || 100)) };
          nk.ui = { toast: (m) => __nk3.ui('toast', String(m)), open: (t) => __nk3.ui('open', String(t)), openUrl: (u) => __nk3.ui('url', String(u)),
            refresh: () => __nk3.ui('refresh', ''), copy: (t) => __nk3.ui('copy', String(t)) };
          // 摘要 / 签名：输出小写十六进制；enc: 'base64' 表示输入是 base64
          nk.crypto = { sha1: (d, enc) => __nk3.hash('sha1', String(d), enc || null), sha256: (d, enc) => __nk3.hash('sha256', String(d), enc || null),
            hmac: (alg, key, d, enc) => __nk3.hmac(String(alg), String(key), String(d), enc || null) };
          // 插件自己的权限是否生效（用户可能在详情页收回了），没有就降级
          nk.perms = { has: (p) => !!__nk3.allowed(String(p)) };
          const T = {}; let tid = 0;
          const oops = (e) => nk.log('timer', String(e));
          globalThis.__fire = (id) => { const t = T[id]; if (!t) return; if (!t.rep) delete T[id];
            try { const r = t.fn(); if (r && r.catch) r.catch(oops); } catch (e) { oops(e); } };
          const add = (fn, ms, rep) => { if (typeof fn !== 'function') return 0; const id = ++tid; T[id] = { fn, rep }; __nk3.timer(id, Number(ms) || 0, rep); return id; };
          const clr = (id) => { if (T[id]) { delete T[id]; __nk3.untimer(id); } };
          globalThis.setTimeout = (fn, ms) => add(fn, ms, false); globalThis.setInterval = (fn, ms) => add(fn, ms, true);
          globalThis.clearTimeout = clr; globalThis.clearInterval = clr;
          nk.sleep = (ms) => new Promise(r => setTimeout(r, ms));
          nk.overlay = { show: (id) => __nk3.overlay('show', String(id), null), hide: (id) => __nk3.overlay('hide', String(id), null),
            toggle: (id) => __nk3.overlay('toggle', String(id), null), lock: (id, v) => __nk3.overlay('lock', String(id), v == null ? null : !!v),
            reset: (id) => __nk3.overlay('reset', String(id), null), state: (id) => JSON.parse(__nk3.overlay('state', String(id), null) || '{}') };
          nk.command = { run: (id) => __nk3.cmd(String(id)) };
          // 局域网投放（#46，桌面端）：serve 给一首本地 / 已下载的歌开局域网地址，stop 收回，discover 用 SSDP 找设备
          nk.lan = { serve: (track, o) => JSON.parse(__nk3.lan('serve', JSON.stringify(track || {}), JSON.stringify(o || {}))),
            stop: (url) => __nk3.lan('stop', url ? String(url) : '', ''),
            discover: (o) => __later(id => __nk3.lan('discover', String(id), JSON.stringify(o || {}))).then(JSON.parse) };
          const __origInvoke = globalThis.__invoke;
          globalThis.__invoke = async (fn, args) => {
            if (fn === '__overlayLayout') {
              const a = JSON.parse(args);
              return globalThis.__overlayLayout(a[0], a[1]);
            }
            return __origInvoke(fn, args);
          };
          globalThis.__overlayLayout = (id, ctxJson) => {
            const s = globalThis.source || {};
            const ovs = Array.isArray(s.overlays) ? s.overlays : [];
            const ov = ovs.find(x => x && x.id === id);
            if (!ov || typeof ov.layout !== 'function') return null;
            const ctx = typeof ctxJson === 'string' ? JSON.parse(ctxJson) : (ctxJson || {});
            const node = ov.layout(ctx);
            if (node && typeof node.then === 'function') throw new Error('layout(ctx) 要同步返回节点树，不能写成 async 函数');
            return (node && typeof node === 'object') ? JSON.stringify(node) : null;
          };
          globalThis.__contrib = () => { const s = globalThis.source || {};
            const arr = (v) => Array.isArray(v) ? v : [];
            const obj = (v) => (v && typeof v === 'object' && !Array.isArray(v)) ? v : {};
            const ovs = arr(s.overlays).map(o => {
              if (!o || typeof o !== 'object') return o;
              const dyn = typeof o.layout === 'function';
              return Object.assign({}, o, { dynamicLayout: dyn, layout: dyn ? {} : obj(o.layout) });
            });
            return JSON.stringify({ entries: arr(s.entries), actions: arr(s.actions), menu: obj(s.menu),
              meters: arr(s.meters), presets: arr(s.presets),
              overlays: ovs, settings: arr(s.settings), tray: arr(s.tray),
              commands: arr(s.commands), slots: arr(s.slots), layoutTokens: obj(s.layoutTokens) }); };
        })();
    """.trimIndent()

    /** 定时器：至少 50ms，每个插件最多 32 个；有定时器在跑时插件不会被空闲回收 */
    internal fun timerLoop(s: JsSource, id: Long, ms: Long, repeat: Boolean): Job = s.scope.launch {
        val wait = ms.coerceAtLeast(50)
        do {
            delay(wait)
            s.lock.withLock { s.touch(); s.js?.let { q -> s.runJs(q, "__fire($id)", "timer.js") } }
        } while (repeat && isActive)
        if (!repeat) s.timerDone(id)
    }

    private fun JSONArray?.objs(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()
    private fun JSONArray?.strs(): Set<String> = this?.let { a -> (0 until a.length()).map { a.optString(it).lowercase() }.filter { it.isNotEmpty() }.toSet() } ?: emptySet()
}
