package cc.catsuki.nekoplay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 这次向一个插件查账号的结果（#38） */
internal sealed interface AccountCheck {
    /** 登录着；[playlists] 为 null 表示这次歌单没拉到 */
    data class In(val name: String, val playlists: List<Playlist>?) : AccountCheck
    /** 插件明确说没登录（account() 返回 null） */
    data object Out : AccountCheck
    /** 这次没查成（网络、风控、插件出错） */
    data object Failed : AccountCheck
}

internal data class AccountState(
    val accounts: Map<String, String> = emptyMap(),
    val playlists: Map<String, List<Playlist>> = emptyMap(),
    /** 账号是沿用上次的、这次没查成 */
    val stale: Set<String> = emptySet(),
)

/**
 * 合并一次刷新（#38）：只有插件明确说没登录才算退出；查失败沿用上次的账号和歌单，
 * 歌单没拉到时同一个账号沿用上次的歌单。[checks] 里没有的插件（关掉、删掉、不支持账号）直接去掉。
 */
internal fun mergeAccounts(prev: AccountState, checks: Map<String, AccountCheck>): AccountState {
    val acc = HashMap<String, String>(); val pls = HashMap<String, List<Playlist>>(); val stale = HashSet<String>()
    for ((id, c) in checks) when (c) {
        is AccountCheck.In -> {
            acc[id] = c.name
            (c.playlists ?: prev.playlists[id]?.takeIf { prev.accounts[id] == c.name })?.let { pls[id] = it }
        }
        AccountCheck.Out -> {}
        AccountCheck.Failed -> prev.accounts[id]?.let { name ->
            acc[id] = name; stale += id
            prev.playlists[id]?.let { pls[id] = it }
        }
    }
    return AccountState(acc, pls, stale)
}

/** 这次刷新后要不要过一会儿再试：有没查成的账号，或者登录着但歌单没拉到 */
internal fun needsRetry(checks: Map<String, AccountCheck>) =
    checks.values.any { it == AccountCheck.Failed || (it is AccountCheck.In && it.playlists == null) }

/** 第 [n] 次自动重试前等多久（毫秒）：30 秒起翻倍，最多 5 分钟 */
internal fun retryDelay(n: Int): Long = (30_000L shl n.coerceIn(0, 4)).coerceAtMost(300_000L)

/** 音源插件的账号与歌单缓存（数据层状态，与 PluginUi 解耦） */
object PluginStore {
    /** 自动重试的次数上限；之后等下一次手动刷新或重启 */
    internal const val MAX_RETRY = 6
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file by lazy { File(Plat.impl.filesDir, "accounts.json") }
    private val lock = Mutex()
    private var retryJob: Job? = null
    /** 测试里换成短的 */
    internal var waitBeforeRetry: (Int) -> Long = ::retryDelay
    private val saved: AccountState by lazy { runCatching { decode(file.readText()) }.getOrElse { AccountState() } }

    val accounts = MutableStateFlow(saved.accounts)
    val playlists = MutableStateFlow(saved.playlists)
    private val _stale = MutableStateFlow<Set<String>>(emptySet())
    /** 显示的是上次的账号、这次没查成的插件 */
    val stale: StateFlow<Set<String>> = _stale

    fun logout(id: String) = io.launch { runCatching { Plugins.get(id)?.call("logout") }; drop(id); refresh().join() }

    /** 主动退出：不等插件回话，直接去掉 */
    fun drop(id: String) = io.launch {
        lock.withLock { apply(AccountState(accounts.value - id, playlists.value - id, _stale.value - id)) }
    }

    fun refresh(): Job = refresh(0)

    private fun refresh(attempt: Int): Job = io.launch {
        val mainId = Plugins.main()?.id
        val (wasStale, checks) = lock.withLock {
            val wasStale = mainId != null && mainId in _stale.value
            val checks = LinkedHashMap<String, AccountCheck>()
            for (s in Plugins.enabledSources) check(s)?.let { checks[s.id] = it }
            apply(mergeAccounts(AccountState(accounts.value, playlists.value, _stale.value), checks))
            wasStale to checks
        }
        retryJob?.cancel()
        if (needsRetry(checks) && attempt < MAX_RETRY) retryJob = io.launch { delay(waitBeforeRetry(attempt)); refresh(attempt + 1) }
        // 主插件刚恢复：把首页的歌单、推荐也补上
        if (attempt > 0 && wasStale && checks[mainId] is AccountCheck.In) Store.refreshAll()
    }

    /** null：插件没有账号功能 */
    private suspend fun check(s: JsSource): AccountCheck? {
        // 脚本没起来（订阅更新正在替换等）算这次没查成
        if (!s.start()) return AccountCheck.Failed
        if (!s.has("account")) return null
        val a = try { s.call("account") } catch (e: Exception) { return AccountCheck.Failed }
        if (a !is JSONObject) return AccountCheck.Out
        val pls = if (!s.has("myPlaylists")) emptyList() else runCatching { Plugins.myPlaylists(s.id) }.getOrNull()
        return AccountCheck.In(a.optString("name"), pls)
    }

    private fun apply(st: AccountState) {
        accounts.value = st.accounts; playlists.value = st.playlists; _stale.value = st.stale
        runCatching { file.writeTextAtomic(encode(st)) }
    }

    internal fun encode(st: AccountState): String = JSONObject().apply {
        st.accounts.forEach { (id, name) ->
            put(id, JSONObject().put("name", name).put("pls", JSONArray(st.playlists[id].orEmpty().map {
                JSONObject().put("id", it.id).put("n", it.name).put("c", it.count).put("cv", it.cover ?: "").put("l", it.liked).put("m", it.mine)
            })).put("hasPls", st.playlists.containsKey(id)))
        }
    }.toString()

    internal fun decode(text: String): AccountState {
        val o = JSONObject(text); val acc = HashMap<String, String>(); val pls = HashMap<String, List<Playlist>>()
        for (id in o.keys()) {
            val e = o.getJSONObject(id); acc[id] = e.getString("name")
            if (e.optBoolean("hasPls")) e.getJSONArray("pls").let { a ->
                pls[id] = (0 until a.length()).map {
                    val p = a.getJSONObject(it)
                    Playlist(p.getString("id"), p.getString("n"), p.getInt("c"), p.optString("cv").ifEmpty { null }, p.optBoolean("l"), p.optBoolean("m", true))
                }
            }
        }
        return AccountState(acc, pls)
    }
}
