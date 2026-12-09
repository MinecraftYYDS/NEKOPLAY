package cc.catsuki.nekoplay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * 音源脚本（JS 插件）运行时。
 *
 * 本体不带任何在线音源；音源是用户导入的 .js 脚本，在内置的 QuickJS 里运行。
 * 脚本和本体之间只传 JSON 字符串，接口说明见 docs/plugin-api.md。
 */
/** 插件大类：音源插件（曲库/搜索/播放/歌词）、功能插件（槽位扩展/钩子/歌词管道）、页面插件（声明式页面）、动效插件（规范化动效引擎包） */
enum class PluginKind(val id: String, val label: String) {
    SOURCE("source", "音源插件"),
    FEATURE("feature", "功能插件"),
    PAGE("page", "页面插件"),
    MOTION("motion", "动效插件"),
    METER("meter", "仪表插件"),
}

class JsSource(val file: File, internal val isolated: Boolean = false, private val script: String = file.readText()) {
    internal fun isolatedCopy() = JsSource(file, isolated = true, script = script)
    /** 脚本开头注释里的信息：// @id xx  // @name xx  // @type source|feature|page|motion  // @version 1.0.0  // @minHost 0.6.8  // @permissions ... */
    val meta: Map<String, String> = Regex("""^\s*//\s*@(\w+)\s+(.+)$""", RegexOption.MULTILINE).findAll(script.take(4000))
        .associate { it.groupValues[1] to it.groupValues[2].trim() }
    /** 详情页长介绍：头注释里可以写多行 // @details …，按顺序拼成段落 */
    val details: String by lazy {
        Regex("""^\s*//\s*@details\s+(.+)$""", RegexOption.MULTILINE).findAll(script.take(8000)).joinToString("\n") { it.groupValues[1].trim() }
    }
    val id: String get() = meta["id"] ?: file.nameWithoutExtension
    val name: String get() = meta["name"] ?: id
    val version: String get() = meta["version"] ?: "0"
    val apiVersion: Int get() = meta["api"]?.toIntOrNull() ?: 1
    val minHost: String get() = meta["minHost"].orEmpty()
    /** 常驻插件（// @background true）：启动 App 时就运行，用于定时任务、后台记录 */
    val background: Boolean get() = meta["background"]?.lowercase() == "true"
    /** 头注释 @permissions 声明的权限（标准名，见 PluginPerms） */
    val permissions: Set<String> get() = PluginPerms.normalize(meta["permissions"]?.split(',') ?: emptyList())
    /**
     * 实际声明（v1 旧脚本仅保留向后兼容的 network 隐含权限，不再隐式赠送高风险 lan）。
     * API v2 起任何类型都必须显式声明 network / lan。
     */
    val declared: Set<String> get() = permissions + (if (apiVersion >= 2) emptySet() else setOfNotNull(if (isSource || permissions.isEmpty()) "network" else null))
    /** 是否为旧版接口脚本（仅 v1：没有显式权限声明），插件详情页据此提醒升级 */
    val legacyApi: Boolean get() = apiVersion < 2
    /** 用户授予的权限；老版本装的插件没有记录时按「声明的都授予」 */
    val granted: Set<String> get() = PluginPerms.granted(id) ?: declared
    /** 实际生效 = 声明 ∩ 授予；播放控制包含读取播放状态 */
    fun allowed(p: String): Boolean = (!isolated || p == "network") &&
        ((p in declared && p in granted) || (p == "player.read" && allowed("player.control")))
    val canNetwork: Boolean get() = allowed("network")
    val canLan: Boolean get() = allowed("lan")
    /** @hosts 网络白名单（空 = 不限公网域名） */
    val hosts: List<String> get() = PluginPerms.hostsIn(meta)
    /** 宿主够新：@minHost 不高于本体版本，@api 不高于本体支持的接口版本 */
    val hostCompatible: Boolean get() = apiVersion <= PluginBridge.API && (minHost.isEmpty() || !PluginSubs.newer(minHost, APP_VERSION))
    /** 功能插件绑定的扩展槽位标识（头注释 // @feature coverflow 等） */
    val featureSlot: String get() = meta["feature"]?.lowercase()?.trim().orEmpty()
    /** 插件类型：默认 source；支持 // @type feature|page|motion 显式声明，未写时自动按槽位与导出能力识别 */
    val kind: PluginKind get() = when (meta["type"]?.lowercase()) {
        "motion", "anim", "animation" -> PluginKind.MOTION
        "meter", "meters", "visualizer" -> PluginKind.METER
        "page", "ui", "view" -> PluginKind.PAGE
        "feature", "ext", "extension", "tool", "hook" -> PluginKind.FEATURE
        "source", "music", "audio" -> PluginKind.SOURCE
        else -> when {
            "profile" in caps && "stream" !in caps -> PluginKind.MOTION
            "render" in caps && "stream" !in caps -> PluginKind.PAGE
            featureSlot.isNotEmpty() || (caps.isNotEmpty() && "stream" !in caps && "search" !in caps &&
                listOf("manifest", "config", "onTrackChange", "onPlayState", "onPlayerChange", "transformLyric", "action").any { it in caps }) -> PluginKind.FEATURE
            else -> PluginKind.SOURCE
        }
    }
    val isSource: Boolean get() = kind == PluginKind.SOURCE
    val isPage: Boolean get() = kind == PluginKind.PAGE
    val isMotion: Boolean get() = kind == PluginKind.MOTION
    val isMeter: Boolean get() = kind == PluginKind.METER
    val isFeature: Boolean get() = kind != PluginKind.SOURCE
    /** 能搜的类型（头注释「// @search track,album,…」），没写就当单曲 / 专辑 / 歌单 */
    val searchTypes: Set<String> get() = meta["search"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: setOf("track", "album", "playlist")

    internal var js: QuickJs? = null
    @kotlin.concurrent.Volatile var lastUsedAt = 0L; private set
    internal fun touch() { lastUsedAt = System.currentTimeMillis() }
    internal val lock = Mutex()
    /** 脚本实现了哪些接口（search / stream / lyric …），界面按这个决定显示什么；优先从本地缓存恢复以实现按需启动 */
    private val capsKey get() = "caps_${id}_${version}"
    var caps by mutableStateOf<Set<String>>(Plat.prefs("plugins").getStringSet(capsKey, null) ?: emptySet()); private set
    /** 插件声明的媒体请求头规则（见 MediaHeaders），同样缓存下来，插件未启动时也能给封面 / 音频请求用 */
    private val mediaKey get() = "media_${id}_${version}"
    @kotlin.concurrent.Volatile var media: List<MediaHeaders.Rule> = MediaHeaders.parse(Plat.prefs("plugins").getString(mediaKey, null) ?: "[]", allowLan = canLan); private set
    /** API v3 挂载点声明（entries / actions），同样缓存，插件未启动时界面也能显示入口 */
    private val contribKey get() = "contrib_${id}_${version}"
    @kotlin.concurrent.Volatile var contrib: JSONObject = runCatching { JSONObject(Plat.prefs("plugins").getString(contribKey, null) ?: "{}") }.getOrDefault(JSONObject()); private set
    /** setTimeout / setInterval 正在跑的定时器；有定时器时不做空闲回收 */
    private val timers = HashMap<Long, kotlinx.coroutines.Job>()
    val hasTimers: Boolean get() = synchronized(timers) { timers.isNotEmpty() }
    internal fun timerStart(tid: Long, ms: Long, repeat: Boolean) = synchronized(timers) {
        if (timers.size >= 32) throw SourceError("插件「$name」定时器过多（上限 32 个）")
        timers.put(tid, PluginBridge.timerLoop(this, tid, ms, repeat))?.cancel()
    }
    internal fun timerStop(tid: Long) { synchronized(timers) { timers.remove(tid) }?.cancel() }
    internal fun timerDone(tid: Long) { synchronized(timers) { timers.remove(tid) } }
    var error by mutableStateOf<String?>(null); private set
    val isRunning get() = js != null
    fun has(cap: String) = cap in caps
    /** 运行中用 nk.on 订阅的事件也算插件能接的（不写进缓存：下次启动时脚本会重新订阅） */
    internal fun addCap(c: String) { if (c.isNotEmpty() && c !in caps) caps = caps + c }
    /** 是否支持任意登录方式（扫码 / 网页 / Cookie） */
    val canLogin: Boolean get() = has("loginQr") || has("loginWeb") || has("setCookie")
    suspend fun start(): Boolean = lock.withLock {
        lastUsedAt = System.currentTimeMillis()
        if (js != null) return true
        try {
            val q = QuickJs.create(Dispatchers.Default)
            q.memoryLimit = MEMORY_LIMIT
            installHost(q)
            PluginBridge.install(this, q)
            PluginBase.install(this, q)
            watch(q)
            runJs(q, prelude(), "prelude.js")
            runJs(q, PluginBridge.prelude, "prelude3.js")
            runJs(q, PluginBase.prelude, "prelude5.js")
            runJs(q, script, file.name)
            val c = JSONArray(runJs(q, "__caps()", "caps.js") as String).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
            val m = runJs(q, "__media()", "media.js") as String
            val ct = runJs(q, "__contrib()", "contrib.js") as String
            caps = c; media = MediaHeaders.parse(m, allowLan = canLan); contrib = JSONObject(ct)
            if (!isolated) Plat.prefs("plugins").edit().putStringSet(capsKey, c).putString(mediaKey, m).putString(contribKey, ct).apply()
            js = q; error = null
            if (!isolated) Plugins.bump()
            true
        } catch (e: Throwable) {
            error = if (isolated) "独立会话脚本加载失败" else e.message ?: e.toString()
            if (!isolated) Debug.log("js:$id", 0, 0, "start", error ?: "")
            false
        }
    }

    /*
     * 看门狗：脚本同步代码一次最多跑 SYNC_LIMIT 毫秒（死循环、超大计算），超过就打断并关掉插件。
     * 等网络 / 定时器不算——那些在 evaluate 外面等。
     */
    @kotlin.concurrent.Volatile private var evalSince = 0L
    @kotlin.concurrent.Volatile private var killed = false
    private fun watch(q: QuickJs) {
        killed = false
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(1000)
                val t = evalSince
                if (t > 0 && System.currentTimeMillis() - t > SYNC_LIMIT) { killed = true; runCatching { q.interruptEvaluation() } }
            }
        }
    }
    /** 所有 evaluate 都走这里（调用方已经拿着 lock） */
    internal suspend fun runJs(q: QuickJs, code: String, file: String): Any? {
        evalSince = System.currentTimeMillis()
        try { return q.evaluate<Any?>(code, filename = file) }
        catch (e: Throwable) {
            if (killed) { error = "脚本长时间占用（超过 ${SYNC_LIMIT / 1000} 秒，可能是死循环），已停止"; closer.launch { close() }; throw SourceError(error!!) }
            throw e
        } finally { evalSince = 0L }
    }

    /**
     * 关闭：先停掉还在跑的网络请求，再在锁里销毁脚本环境。
     * 后台可能正好在把网络结果交回脚本（evaluate 中途），不拿锁就销毁会让原生层崩溃。
     */
    fun close(): kotlinx.coroutines.Job {
        if (!isolated) { PluginSessions.closeAll(id); HostAsk.dropAll(id) }
        scope.coroutineContext.cancelChildren(); synchronized(timers) { timers.clear() }
        return closer.launch {
            lock.withLock {
                waiting.values.forEach { it.complete(false to "插件已关闭") }
                waiting.clear(); results.clear()
                js?.close(); js = null
            }
        }
    }

    /*
     * 并发：quickjs-kt 的 evaluate 会一直等到这次求值里的异步任务全部结束，多个 evaluate 之间是排队的。
     * 所以这里自己做事件循环：evaluate 只负责「开始一次调用」或「把一个网络结果交回脚本」，马上返回；
     * 网络请求在脚本外面并发跑，完成后再用一次很短的 evaluate 唤醒等待它的 Promise。
     * 这样一个插件里慢的调用（微信扫码长轮询、大歌单）不会挡住切歌、歌词这些。
     */
    internal val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    /** 关闭用的协程不能放在 scope 里（会被上面的取消一起取消掉） */
    private val closer = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
    private var seq = 0L
    /** 等结果的调用 / 等交回脚本的网络结果；只在 lock 里读写 */
    private val waiting = HashMap<Long, kotlinx.coroutines.CompletableDeferred<Pair<Boolean, String?>>>()
    private val results = HashMap<Long, Pair<Boolean, String>>()

    /** 调用脚本里 source 对象的方法：参数和返回值都是 JSON */
    suspend fun call(fn: String, vararg args: Any?): Any? {
        lastUsedAt = System.currentTimeMillis()
        if (js == null && !start()) throw SourceError("音源「$name」加载失败：$error")
        val argJson = JSONArray().apply { args.forEach { put(it ?: JSONObject.NULL) } }.toString()
        val t0 = System.currentTimeMillis()
        val d = kotlinx.coroutines.CompletableDeferred<Pair<Boolean, String?>>()
        var cid = 0L
        val (ok, out) = try {
            lock.withLock {
                val q = js ?: throw SourceError("音源「$name」已关闭")
                cid = ++seq; waiting[cid] = d
                runJs(q, "__call($cid, ${q(fn)}, ${q(argJson)})", "call.js")
            }
            kotlinx.coroutines.withTimeoutOrNull(callTimeout(fn)) { d.await() } ?: run {
                lock.withLock { waiting.remove(cid) }
                false to "插件「$name」响应超时（$fn 超过 ${callTimeout(fn) / 1000} 秒）"
            }
        } catch (e: kotlinx.coroutines.CancellationException) { lock.withLock { waiting.remove(cid) }; throw e }
        catch (e: Throwable) { lock.withLock { waiting.remove(cid) }; false to (e.message ?: e.toString()) }
        if (!ok) {
            val msg = if (isolated) "独立会话请求失败" else (out ?: "").substringBefore("\n").removePrefix("Error: ")
            if (!isolated && Debug.on) Debug.log("js:$id.$fn", 0, System.currentTimeMillis() - t0, "error", Debug.redact(msg))
            throw SourceError(msg)
        }
        if (!isolated && Debug.on) Debug.log("js:$id.$fn", 200, System.currentTimeMillis() - t0, "application/json", Debug.redact(out ?: "null"))
        if (out == null || out == "null") return null
        return when (out.firstOrNull()) { '{' -> JSONObject(out); '[' -> JSONArray(out); else -> JSONArray("[$out]").opt(0) }
    }

    /** 同一个插件最多同时 8 个网络请求，多的排队 */
    private val net = kotlinx.coroutines.sync.Semaphore(8)
    /** 网络请求在脚本外面跑，完成后把结果交回脚本 */
    private fun httpStart(rid: Long, req: String) = asyncStart(rid) { net.withPermit { PluginNet.http(this@JsSource, JSONObject(req)).toString() } }

    /** 耗时操作在脚本外面跑，完成后把结果交回脚本里 __later 给的 Promise（nk.http、nk.lan.discover） */
    internal fun asyncStart(rid: Long, block: suspend () -> String) {
        scope.launch {
            val r = try { true to block() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { false to (e.message ?: e.toString()) }
            runCatching { lock.withLock { val q = js ?: return@withLock; results[rid] = r; runJs(q, "__resolve($rid)", "resolve.js") } }
        }
    }

    // ---------------- 给脚本用的宿主接口 ----------------
    private val store by lazy { Plat.prefs("plugin_$id") }
    private val transientStore = mutableMapOf<String, String>()
    /** 供原生设置页 / 浮窗数据绑定直接读写隔离存储（JSON 序列化值），不冷启动 QuickJS */
    internal fun storeRaw(key: String): String? = if (isolated) transientStore[key] else store.getString(key, null)
    internal fun writeStoreRaw(key: String, raw: String?) {
        if (key.length > 200) throw SourceError("存储键太长（上限 200 字符）")
        if (raw != null && raw.length > STORE_VALUE_MAX) throw SourceError("单个存储值太大（上限 ${STORE_VALUE_MAX shr 10}KB）")
        if (isolated) {
            if (raw == null) transientStore.remove(key) else transientStore[key] = raw
            return
        }
        store.edit().apply { if (raw == null) remove(key) else putString(key, raw) }.apply()
        PluginExtV4.bumpStore()
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun installHost(q: QuickJs) {
        q.define("__host") {
            function("httpStart") { args -> httpStart((args[0] as Number).toLong(), args[1] as String); null }
            function("take") { args -> results.remove((args[0] as Number).toLong())?.let { (ok, v) -> JSONArray().put(ok).put(v).toString() } }
            function("done") { args -> waiting.remove((args[0] as Number).toLong())?.complete((args[1] as Boolean) to (args.getOrNull(2) as? String)); null }
            function("md5") { args -> Hash.md5((args[0] as String).encodeToByteArray()) }
            function("md5b64") { args -> Hash.md5(Base64.decode(args[0] as String)) }
            function("aes") { args -> PluginNet.aes(JSONObject(args[0] as String)) }
            function("b64enc") { args -> Base64.encode((args[0] as String).encodeToByteArray()) }
            function("b64dec") { args -> Base64.decode(args[0] as String).decodeToString() }
            function("get") { args -> storeRaw(args[0] as String) }
            function("set") { args -> writeStoreRaw(args[0] as String, args.getOrNull(1)?.toString()); null }
            function("lang") { _ -> I18n.active }
            function("log") { args -> if (!isolated) Debug.log("js:$id", 0, 0, "log", Debug.redact(args.joinToString(" "))); null }
        }
    }

    companion object {
        /** 每个插件的 JS 内存上限、同步代码单次最长运行时间、单个存储值上限 */
        const val MEMORY_LIMIT = 256L shl 20
        @Volatile var SYNC_LIMIT = 8_000L
        const val STORE_VALUE_MAX = 1 shl 20
        /** 插件方法调用超时：登录轮询 / 拉全部歌单这类长操作放宽 */
        fun callTimeout(fn: String): Long = timeoutOverride?.invoke(fn) ?: defaultTimeout(fn)
        /** 测试用：把超时调短 */
        @Volatile var timeoutOverride: ((String) -> Long)? = null
        fun defaultTimeout(fn: String): Long = when {
            fn.startsWith("login") -> 180_000L
            fn == "myPlaylists" || fn == "playlist" || fn == "cloud" || fn == "transformLyric" -> 120_000L
            else -> 60_000L
        }
        private fun q(s: String) = JSONObject.quote(s)

        /** 脚本运行前先注入的工具：nk.http / nk.md5 / nk.aes / nk.store / nk.log / nk.host，以及注册入口 */
        fun prelude() = """
            const __p = {}; let __seq = 0;
            globalThis.__later = (start) => new Promise((res, rej) => { const id = ++__seq; __p[id] = { res, rej }; start(id); });
            const __http = (req) => __later(id => __host.httpStart(id, req));
            globalThis.__resolve = (id) => { const p = __p[id]; delete __p[id]; const r = JSON.parse(__host.take(id) || '[false,"无结果"]'); if (p) r[0] ? p.res(r[1]) : p.rej(new Error(r[1])); };
            globalThis.__call = (cid, fn, args) => { __invoke(fn, args).then(r => __host.done(cid, true, r), e => __host.done(cid, false, String(e && e.message || e))); };
            globalThis.nk = {
              http: async (o) => { const r = JSON.parse(await __http(JSON.stringify(typeof o === 'string' ? { url: o } : o)));
                r.header = (n) => (r.headers[n.toLowerCase()] || [])[0];
                r.cookies = () => { const m = {}; (r.headers['set-cookie'] || []).forEach(c => { const kv = c.split(';')[0]; const i = kv.indexOf('='); if (i > 0) m[kv.slice(0, i).trim()] = kv.slice(i + 1).trim(); }); return m; };
                r.json = () => JSON.parse(r.body); return r; },
              md5: (s) => __host.md5(String(s)),
              md5Base64: (b64) => __host.md5b64(b64),
              aes: (o) => __host.aes(JSON.stringify(o)),
              base64: { encode: (s) => __host.b64enc(String(s)), decode: (s) => __host.b64dec(String(s)) },
              store: { get: (k) => { const v = __host.get(String(k)); return v == null ? null : JSON.parse(v); }, set: (k, v) => __host.set(String(k), v === undefined || v === null ? null : JSON.stringify(v)) },
              log: (...a) => __host.log(a.map(x => typeof x === 'string' ? x : JSON.stringify(x)).join(' ')),
              register: (s) => { globalThis.source = s; },
              registerFeature: (s) => { globalThis.source = s; },
              registerPage: (s) => { globalThis.source = s; },
              registerMotion: (s) => { globalThis.source = s; },
              registerMeters: (s) => { globalThis.source = s; },
              host: { version: '${APP_VERSION}', platform: '${Plat.impl.name}', get lang() { return __host.lang(); } },
            };
            globalThis.console = { log: nk.log, warn: nk.log, error: nk.log };
            globalThis.__media = () => JSON.stringify(Array.isArray((globalThis.source || {}).media) ? globalThis.source.media : []);
            globalThis.__caps = () => JSON.stringify(Object.keys(globalThis.source || {}).filter(k => typeof globalThis.source[k] === 'function'));
            globalThis.__invoke = async (fn, args) => {
              const s = globalThis.source;
              if (!s || typeof s[fn] !== 'function') throw new Error('音源不支持：' + fn);
              const r = await s[fn](...JSON.parse(args));
              return r === undefined ? null : JSON.stringify(r);
            };
        """.trimIndent()
    }
}
