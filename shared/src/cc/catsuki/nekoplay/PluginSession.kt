package cc.catsuki.nekoplay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** App 在不在前台：安卓按 Activity 计数设置；桌面一直是 true */
object AppLife {
    val foreground = MutableStateFlow(true)
}

/**
 * 插件长连接（#55 net.session）：本体管理的 WebSocket。
 *
 * - 只能连用户配对过的服务器（nk.net.pair 弹本体确认框），同时照 network / lan / @hosts 检查；
 * - 断线按 1s → 60s 退避自动重连；服务器用 4000–4999 关闭表示「别再连」；
 * - 手机切到后台又没在放歌，30 秒后主动断开（服务器上显示离线），回到前台或开始播放时再连；
 * - 插件被关掉、收回联网权限、解除配对时立刻断开。
 */
object PluginSessions {
    const val MAX_PER_PLUGIN = 4
    const val MAX_MSG = 1 shl 20
    @Volatile var graceMs = 30_000L
    @Volatile var backoff: (Int) -> Long = { n -> minOf(60_000L, 1000L shl minOf(n, 6)) + (0..500).random() }

    private val client: OkHttpClient by lazy {
        SourceApi.http.newBuilder().followRedirects(false).followSslRedirects(false).pingInterval(30, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS).build()
    }
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 允许保持连接：前台，或者正在放歌（后台播放时同步还有意义）；进后台后等 [graceMs] 再断 */
    @OptIn(ExperimentalCoroutinesApi::class)
    val active: StateFlow<Boolean> by lazy {
        combine(AppLife.foreground, Engine.state.map { it.playing }) { f, p -> f || p }.distinctUntilChanged()
            .transformLatest { if (it) emit(true) else { delay(graceMs); emit(false) } }
            .stateIn(bg, SharingStarted.Eagerly, true)
    }

    // ---------- 配对 ----------
    private val prefs by lazy { Plat.prefs("plugin_perms") }
    /** 统一成 ws://host:port / wss://host:port（http(s) 也认） */
    fun originOf(url: String): String? {
        val u = url.trim()
        val scheme = when { u.startsWith("wss://", true) || u.startsWith("https://", true) -> "wss"; u.startsWith("ws://", true) || u.startsWith("http://", true) -> "ws"; else -> return null }
        val http = httpUrl(u) ?: return null
        val h = NetAddr.host(http) ?: return null
        val auth = http.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        val p = (if (auth.startsWith("[")) auth.substringAfter("]", "").removePrefix(":") else auth.substringAfter(':', "")).ifEmpty { null }
        val port = p?.let { it.toIntOrNull()?.takeIf { n -> n in 1..65535 } ?: return null } ?: if (scheme == "wss") 443 else 80
        return "$scheme://${if (':' in h) "[$h]" else h}:$port"
    }
    private fun httpUrl(u: String): String? = when {
        u.startsWith("wss://", true) -> "https://" + u.substring(6)
        u.startsWith("ws://", true) -> "http://" + u.substring(5)
        u.startsWith("https://", true) || u.startsWith("http://", true) -> u
        else -> null
    }
    fun paired(pid: String): Set<String> = prefs.getStringSet("pair_$pid", null) ?: emptySet()
    private fun savePairs(pid: String, v: Set<String>) { prefs.edit().apply { if (v.isEmpty()) remove("pair_$pid") else putStringSet("pair_$pid", v) }.apply() }

    /** 插件请求配对：先过权限检查，再弹本体确认框；已配对直接返回 true */
    suspend fun pair(s: JsSource, url: String): Boolean {
        val o = originOf(url) ?: throw SourceError("配对地址要是 ws:// / wss:// / http:// / https:// 开头")
        PluginNet.check(s, httpUrl(o)!!)
        if (o in paired(s.id)) return true
        val lan = PluginNet.isPrivateHost(NetAddr.host(httpUrl(o)!!) ?: "")
        val ok = HostAsk.ask(s.id, tr("允许插件连接这个服务器？"),
            "${o.substringAfter("://")}\n\n" + tr("允许后插件可以和这个服务器保持长连接（比如多设备同步），连接时服务器能看到你的设备在线。") +
                (if (o.startsWith("ws://") && !lan) "\n" + tr("这个地址没有加密，传输内容可能被人看到。") else "") + "\n" + tr("以后可以在插件详情页解除配对。"),
            ok = "允许连接") != null
        if (ok) savePairs(s.id, paired(s.id) + o)
        return ok
    }
    /** 解除配对（插件自己或用户在详情页）：同一服务器上的连接立刻断开；origin 为 null 时全部解除 */
    fun unpair(pid: String, origin: String?) {
        val o = origin?.let { originOf(it) ?: it }
        savePairs(pid, if (o == null) emptySet() else paired(pid) - o)
        list(pid).filter { o == null || it.origin == o }.forEach { it.stop() }
    }
    fun forget(pid: String) { savePairs(pid, emptySet()); closeAll(pid) }

    // ---------- 连接 ----------
    class Sess internal constructor(val s: JsSource, val sid: Long, val url: String, val origin: String, private val o: JSONObject) {
        @Volatile var state = "connecting"; private set
        @Volatile private var ws: WebSocket? = null
        @Volatile private var stopped = false
        internal var job: kotlinx.coroutines.Job? = null
        private val out = ArrayDeque<JSONObject>()

        internal fun take(): JSONArray = synchronized(out) { JSONArray(out.toList()).also { out.clear() } }
        private fun emit(type: String, data: JSONObject = JSONObject()) {
            synchronized(out) { out.addLast(data.put("type", type)) }
            s.scope.launch { s.lock.withLock { s.touch(); s.js?.let { q -> runCatching { s.runJs(q, "__sessEvt($sid)", "session.js") } } } }
        }
        private fun setState(v: String) { if (state != v) { state = v; emit("state", JSONObject().put("state", v)) } }

        fun send(text: String): Boolean {
            if (text.length > MAX_MSG) throw SourceError("单条消息太大（上限 ${MAX_MSG shr 10}KB）")
            return state == "open" && ws?.send(text) == true
        }
        /** 插件主动关闭：不再重连 */
        fun close(code: Int, reason: String) { stopped = true; bye(if (code == 1000 || code in 3000..4999) code else 1000, reason); job?.cancel(); drop() }
        /** 正常关闭（发关闭帧），之后 finally 里的 cancel 不会再打断它 */
        private fun bye(code: Int, reason: String) { val w = ws; ws = null; runCatching { w?.close(code, reason.take(120)) } }
        /** 本体断开（收回权限、解除配对、插件关闭） */
        internal fun stop() { if (stopped) return; stopped = true; bye(1001, "revoked"); job?.cancel(); setState("closed"); drop() }
        private fun drop() { synchronized(all) { all[s.id]?.remove(sid) }; keepOrphan(sid, take()) }

        internal suspend fun run() {
            var attempt = 0
            val retry = o.optBoolean("reconnect", true)
            try {
                while (!stopped) {
                    if (!active.value) { setState("suspended"); active.first { it } }
                    PluginNet.check(s, httpUrl(url)!!)
                    if (origin !in paired(s.id)) throw SourceError("服务器已解除配对")
                    setState(if (attempt == 0) "connecting" else "reconnecting")
                    val req = Request.Builder().url(httpUrl(url)!!).apply {
                        o.optJSONObject("headers")?.let { h -> h.keys().asSequence().take(16).forEach { k -> runCatching { header(k, h.optString(k)) } } }
                        o.optJSONArray("protocols")?.let { p -> if (p.length() > 0) header("Sec-WebSocket-Protocol", (0 until p.length()).joinToString(", ") { p.optString(it) }) }
                    }.build()
                    // 每次连接一个新通道：旧连接迟到的回调不会串到新连接里
                    val evs = Channel<Pair<String, Any?>>(Channel.UNLIMITED)
                    ws = client.newWebSocket(req, object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) { evs.trySend("open" to response.header("Sec-WebSocket-Protocol")) }
                        override fun onMessage(webSocket: WebSocket, text: String) { evs.trySend("msg" to text) }
                        override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) { evs.trySend("bin" to bytes.base64()) }
                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null); evs.trySend("closed" to (code to reason)) }
                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { evs.trySend("closed" to (code to reason)) }
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { evs.trySend("fail" to (t.message ?: t.toString())) }
                    })
                    val watch = s.scope.launch { active.first { !it }; evs.trySend("suspend" to null) }
                    var code = 1006; var reason = ""; var suspended = false
                    try {
                        loop@ for (ev in evs) when (ev.first) {
                            "open" -> { attempt = 0; setState("open"); emit("open", JSONObject().put("protocol", ev.second ?: JSONObject.NULL)) }
                            "msg" -> { val t = ev.second as String; if (t.length <= MAX_MSG) emit("message", JSONObject().put("data", t)) }
                            "bin" -> { val b = ev.second as String; if (b.length <= MAX_MSG) emit("message", JSONObject().put("data", b).put("binary", true)) }
                            "suspend" -> { suspended = true; code = 1001; reason = "suspended"; bye(1001, "suspended"); break@loop }
                            "closed" -> { @Suppress("UNCHECKED_CAST") val (c, r) = ev.second as Pair<Int, String>; code = c; reason = r; ws = null; break@loop } // 关闭握手已在 onClosing 里回应，不再 cancel
                            else -> { reason = ev.second as String; break@loop }
                        }
                    } finally { watch.cancel(); ws?.cancel(); ws = null }
                    val again = !stopped && (suspended || (retry && code !in 4000..4999))
                    emit("close", JSONObject().put("code", code).put("reason", reason.take(200)).put("willRetry", again))
                    if (!again) break
                    if (!suspended) { setState("reconnecting"); delay(backoff(attempt++)) }
                }
            } catch (e: SourceError) {
                emit("close", JSONObject().put("code", 1008).put("reason", e.message ?: "").put("willRetry", false))
            } finally {
                ws?.cancel(); ws = null; stopped = true
                setState("closed")
                drop()
            }
        }
    }

    private val all = HashMap<String, LinkedHashMap<Long, Sess>>()
    private var seq = 0L
    fun list(pid: String): List<Sess> = synchronized(all) { all[pid]?.values?.toList() ?: emptyList() }
    fun has(pid: String): Boolean = list(pid).isNotEmpty()
    fun get(pid: String, sid: Long): Sess? = synchronized(all) { all[pid]?.get(sid) }
    fun closeAll(pid: String) = list(pid).forEach { it.stop() }
    /** 连接结束后还没交给脚本的最后几条事件 */
    private val orphans = LinkedHashMap<Long, JSONArray>()
    internal fun keepOrphan(sid: Long, a: JSONArray) {
        if (a.length() == 0) return
        synchronized(orphans) { orphans[sid] = a; while (orphans.size > 64) orphans.remove(orphans.keys.first()) }
    }
    fun takeOrphan(pid: String, sid: Long): String? = synchronized(orphans) { orphans.remove(sid) }?.toString()

    fun open(s: JsSource, o: JSONObject): Long {
        val url = o.optString("url").trim()
        if (!url.startsWith("ws://", true) && !url.startsWith("wss://", true)) throw SourceError("长连接地址要是 ws:// 或 wss:// 开头")
        PluginNet.check(s, httpUrl(url)!!)
        val origin = originOf(url) ?: throw SourceError("长连接地址无法识别：$url")
        if (origin !in paired(s.id)) throw SourceError("还没有配对 ${origin.substringAfter("://")}，先调用 nk.net.pair(地址) 让用户确认")
        val sess = synchronized(all) {
            val m = all.getOrPut(s.id) { LinkedHashMap() }
            if (m.size >= MAX_PER_PLUGIN) throw SourceError("插件「${s.name}」长连接过多（上限 $MAX_PER_PLUGIN 个）")
            Sess(s, ++seq, url, origin, o).also { m[it.sid] = it }
        }
        sess.job = s.scope.launch { sess.run() }
        return sess.sid
    }
}

