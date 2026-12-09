package cc.catsuki.nekoplay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 插件底座 · 播放快照（#55）：一次读到一致的队列、索引、进度、模式和修订号；
 * 有意义的变化（切歌、播放 / 暂停、拖进度、改队列、改模式、缓冲）时给插件发 onPlayerChange，进度自然走动不算。
 */
object PlayerSnapshot {
    /** 连续变化合并成一次通知的等待时间 */
    const val DEBOUNCE_MS = 120L
    @Volatile var rev = 0L; private set
    @Volatile var queueRev = 0L; private set

    private data class Sig(val id: String?, val index: Int, val playing: Boolean, val loading: Boolean, val mode: Mode, val fm: Boolean)
    private var last: Sig? = null
    private var lastQueue: List<Track>? = null
    private var lastIds: List<String> = emptyList()
    private val pending = LinkedHashSet<String>()
    private var flushJob: Job? = null
    private var started = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 开始观察播放引擎（插件加载时调用，重复调用无害） */
    fun start(): Unit = synchronized(this) {
        if (started) return
        started = true
        observe(Engine.state.value)
        scope.launch { Engine.state.collect { observe(it) } }
        scope.launch { Engine.seekRev.drop(1).collect { synchronized(this@PlayerSnapshot) { mark(setOf("seek")) } } }
    }

    /** 和上次看到的状态比，记下变了什么；读快照前也先调一次，保证修订号和内容对得上 */
    @Synchronized internal fun observe(s: PlayState) {
        val sig = Sig(s.current?.id, s.index, s.playing, s.loading, s.mode, s.fm)
        val prev = last
        val queueChanged = s.queue !== lastQueue && s.queue.map { it.id }.let { ids -> (ids != lastIds).also { lastIds = ids } }
        lastQueue = s.queue; last = sig
        if (prev == null) return
        val ch = buildSet {
            if (prev.id != sig.id) add("track")
            if (prev.index != sig.index) add("index")
            if (prev.playing != sig.playing) add("play")
            if (prev.loading != sig.loading) add("loading")
            if (prev.mode != sig.mode) add("mode")
            if (queueChanged || prev.fm != sig.fm) add("queue")
        }
        if (ch.isNotEmpty()) mark(ch)
    }

    private fun mark(ch: Set<String>) {
        rev++
        if ("queue" in ch) queueRev++
        pending += ch
        if (flushJob?.isActive != true) flushJob = scope.launch { delay(DEBOUNCE_MS); flush() }
    }

    private fun flush() {
        val (changes, snap) = synchronized(this) { pending.toList().also { pending.clear() } to json(queue = false) }
        Plugins.emitEvent("onPlayerChange", JSONObject().put("rev", snap.getLong("rev")).put("changes", JSONArray(changes)).put("snapshot", snap))
    }

    fun modeName(m: Mode) = m.name.lowercase()
    fun modeOf(name: String): Mode? = Mode.entries.firstOrNull { it.name.equals(name.replace('-', '_'), ignoreCase = true) }

    /** 快照：一次读取，字段之间一致；queue = false 时不带队列（事件里只给队列修订号和长度） */
    fun json(queue: Boolean = true): JSONObject = synchronized(this) {
        val st = Engine.state.value
        observe(st)
        val t = st.current
        JSONObject().put("rev", rev).put("queueRev", queueRev).put("at", System.currentTimeMillis())
            .put("playing", st.playing).put("loading", st.loading).put("ready", t != null && Engine.ready)
            .put("index", st.index).put("mode", modeName(st.mode)).put("fm", st.fm)
            .put("position", Engine.position.value).put("duration", t?.durationMs ?: 0L)
            .put("track", t?.let { PluginBridge.trackJson(it) } ?: JSONObject.NULL).put("queueSize", st.queue.size)
            .apply { if (queue) put("queue", PluginBridge.tracksJson(st.queue)) }
    }
}

/**
 * 插件底座 · 跨设备曲目引用（#55）：曲目 ↔ 可以交给另一台设备的引用。
 * 引用只有「音源插件 id + 原始曲目 id」或「WebDAV 曲库标识 + 相对路径」，加上歌名等显示信息；
 * 不带本地绝对路径、播放地址和账号密码。本地文件第一版不支持。
 */
object TrackRefs {
    fun refOf(t: Track): JSONObject? {
        val src = t.src ?: t.id.takeIf { it.startsWith("dav:") }
        val o = when {
            src?.startsWith("dav:") == true -> {
                val path = src.removePrefix("dav:")
                if (!DavMusic.ready || !path.startsWith(DavMusic.root)) return null
                JSONObject().put("kind", "webdav").put("library", DavMusic.libraryId()).put("path", path.removePrefix(DavMusic.root))
            }
            t.local -> return null
            Plugins.isPlugin(t.id) -> JSONObject().put("kind", "plugin").put("plugin", Plugins.pidOf(t.id)).put("id", Plugins.raw(t.id))
            else -> return null
        }
        o.put("title", t.title).put("artist", t.artist).put("album", t.album).put("duration", t.durationMs)
        t.cover?.takeIf { it.startsWith("https://") || it.startsWith("http://") }?.let { o.put("cover", it) }
        return o
    }

    private fun fail(reason: String, msg: String) = JSONObject().put("ok", false).put("reason", reason).put("message", msg)
    private fun ok(t: Track, verified: Boolean) = JSONObject().put("ok", true).put("verified", verified).put("track", PluginBridge.trackJson(t))

    /** WebDAV 相对路径：不能往上跳、不能是绝对路径 */
    internal fun safeRel(p: String): String? = p.takeIf { it.isNotEmpty() && !it.startsWith("/") && "\\" !in p && p.split('/').none { s -> s == ".." || s == "." || s.equals("%2e%2e", true) } }

    /** 引用 → 本机曲目：{ ok:true, track, verified } 或 { ok:false, reason, message } */
    suspend fun resolve(ref: JSONObject): JSONObject = when (ref.optString("kind")) {
        "plugin" -> resolvePlugin(ref)
        "webdav" -> resolveDav(ref)
        "local" -> fail("unsupported", "本地文件不能跨设备引用")
        else -> fail("invalid_ref", "引用格式不对：kind 要是 plugin 或 webdav")
    }

    private suspend fun resolvePlugin(ref: JSONObject): JSONObject {
        val pid = ref.optString("plugin"); val raw = ref.optString("id")
        if (pid.isEmpty() || raw.isEmpty()) return fail("invalid_ref", "引用缺少 plugin 或 id")
        val s = Plugins.get(pid) ?: return fail("plugin_missing", "没有安装「${Plugins.nameOf(pid)}」插件")
        if (!Plugins.on(pid)) return fail("plugin_off", "「${s.name}」插件关着")
        if (!s.isSource) return fail("not_source", "「${s.name}」不是音源插件")
        if (!s.start()) return fail("error", "「${s.name}」加载失败：${s.error}")
        val meta = JSONObject().put("id", raw).put("title", ref.optString("title")).put("artist", ref.optString("artist"))
            .put("album", ref.optString("album")).put("duration", ref.optLong("duration")).put("cover", ref.optString("cover"))
        if (!s.has("track")) return ok(Plugins.track(pid, meta), verified = false)
        val r = try { s.call("track", raw) } catch (e: SourceError) { return fail("error", e.message ?: "查询失败") }
        val o = r as? JSONObject ?: return fail("not_found", "「${s.name}」里找不到这首歌")
        return when (o.optString("error")) {
            "" -> ok(Plugins.track(pid, o.also { if (!it.has("id")) it.put("id", raw) }), verified = true)
            "login" -> fail("login_required", "需要先在「${s.name}」里登录")
            "notFound", "not_found" -> fail("not_found", "「${s.name}」里找不到这首歌")
            else -> fail("error", o.optString("message").ifEmpty { o.optString("error") })
        }
    }

    private suspend fun resolveDav(ref: JSONObject): JSONObject {
        val rel = safeRel(ref.optString("path")) ?: return fail("invalid_ref", "WebDAV 路径不对")
        if (!DavMusic.ready || ref.optString("library") != DavMusic.libraryId()) return fail("library_missing", "这台设备没有连上同一个 WebDAV 曲库")
        val path = DavMusic.root + rel
        return when (DavMusic.exists(path)) {
            false -> fail("not_found", "WebDAV 曲库里没有这个文件")
            null -> fail("error", "连不上 WebDAV 服务器")
            true -> {
                val t = DavMusic.trackOf(DavMusic.Entry(path.trimEnd('/').substringAfterLast('/'), path, false, 0))
                ok(t.copy(title = ref.optString("title").ifEmpty { t.title }, artist = ref.optString("artist").ifEmpty { t.artist }), verified = true)
            }
        }
    }
}

/**
 * 插件底座 · 可确认的播放接力（#55）：
 * prepare 准备队列和进度但不出声，等引擎真的打开再返回；release 暂停并返回最终进度；start 从指定进度开始放。
 * 两台设备之间的先后顺序由插件和它的服务器协调；目标设备准备失败时，原设备调 nk.player.play() 继续放。
 */
object Handoff {
    const val READY_TIMEOUT_MS = 15_000L
    private fun fail(reason: String, msg: String) = JSONObject().put("ok", false).put("reason", reason).put("message", msg)

    suspend fun prepare(s: JsSource, o: JSONObject): JSONObject {
        val items = o.optJSONArray("tracks") ?: return fail("invalid", "缺少 tracks")
        val want = o.optInt("index", 0)
        val list = ArrayList<Track>(); var index = -1; var skipped = 0
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val t = if (it.has("kind")) TrackRefs.resolve(it).let { r ->
                if (r.optBoolean("ok")) PluginBridge.trackFrom(s, r.getJSONObject("track"))
                else { if (i == want) return r.put("index", i); null }
            } else PluginBridge.trackFrom(s, it).takeIf { t -> t.id.isNotEmpty() }
            if (t == null) { skipped++; continue }
            if (i == want) index = list.size
            list += t
        }
        if (list.isEmpty() || index < 0) return fail("invalid", "要放的那首歌不在 tracks 里")
        val mode = o.optString("mode").takeIf { it.isNotEmpty() }?.let { PlayerSnapshot.modeOf(it) ?: return fail("invalid", "不认识的播放模式：$it") }
        val pos = o.optLong("position", 0L).coerceAtLeast(0L)
        val target = list[index].id
        withContext(Dispatchers.Main) { Engine.prepare(list, index, pos, mode) }
        val timeout = o.optLong("timeout", READY_TIMEOUT_MS).coerceIn(1_000L, 30_000L)
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < timeout) {
            delay(100)
            val st = Engine.state.value
            if (st.current?.id != target) return fail("superseded", "准备期间播放列表被换掉了")
            if (Engine.ready) return JSONObject().put("ok", true).put("skipped", skipped).put("snapshot", PlayerSnapshot.json(queue = false))
            if (!st.loading && Engine.error.value != null) return fail("load_failed", Engine.error.value ?: "打不开这首歌")
        }
        return fail("timeout", "等了 ${timeout / 1000} 秒还没准备好")
    }

    /** 暂停并返回最终进度（淡出结束、引擎确实停了才读） */
    suspend fun release(): JSONObject {
        withContext(Dispatchers.Main) {
            val st = Engine.state.value
            // 还在缓冲时 toggle 会取消「打开后自动播放」；已经在放就正常暂停
            if (st.loading && st.want) Engine.toggle() else if (st.playing) Engine.pause()
        }
        val t0 = System.currentTimeMillis()
        while (Engine.state.value.playing && System.currentTimeMillis() - t0 < 3_000L) delay(50)
        withContext(Dispatchers.Main) { Engine.pollPosition(); Engine.savePosition() }
        val snap = PlayerSnapshot.json(queue = false)
        return JSONObject().put("ok", !Engine.state.value.playing).put("position", snap.getLong("position")).put("snapshot", snap)
    }

    /** 从指定进度开始放（不给就从当前进度）；等到真的出声再返回 */
    suspend fun start(o: JSONObject): JSONObject {
        if (Engine.state.value.current == null) return fail("empty", "没有要放的歌")
        withContext(Dispatchers.Main) {
            if (o.has("position")) Engine.seek(o.optLong("position").coerceAtLeast(0L))
            if (!Engine.state.value.playing) Engine.toggle()
        }
        val t0 = System.currentTimeMillis()
        while (!Engine.state.value.playing && System.currentTimeMillis() - t0 < READY_TIMEOUT_MS) {
            delay(100)
            if (!Engine.state.value.loading && !Engine.state.value.want) return fail("load_failed", Engine.error.value ?: "没能开始播放")
        }
        return JSONObject().put("ok", Engine.state.value.playing).put("snapshot", PlayerSnapshot.json(queue = false))
    }
}
