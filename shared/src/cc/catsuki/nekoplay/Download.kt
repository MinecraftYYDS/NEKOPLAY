package cc.catsuki.nekoplay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 下载好的一首歌：文件路径、格式、大小 */
data class DlItem(val track: Track, val path: String, val format: String, val bytes: Long, val at: Long)

/**
 * 下载：按顺序一首一首下（同时只跑一个，省流量也省内存），存成「歌手 - 歌名.格式」，旁边附一份 .lrc 歌词。
 * Android 存到 音乐/NEKOPLAY（失败退回 App 自己的音乐目录），电脑存到 ~/Music/NEKOPLAY。
 */
object Downloads {
    val items = MutableStateFlow<List<DlItem>>(emptyList())
    /** 已下载曲目 ID 集合：O(1) 查询，且供单行精准订阅，避免下载进度刷屏重组整个列表 */
    val downloadedIds = MutableStateFlow<Set<String>>(emptySet())
    /** 正在下 / 排队中的：id → 进度（0~1，排队中是 -1） */
    val active = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** 是否存在任何已下载或进行中的任务：供列表行零协程短路 */
    var hasAny by mutableStateOf(false); private set
    /** 排队和正在下的任务（下载管理器显示用，按加入顺序） */
    val jobs = MutableStateFlow<List<Pair<Track, Int>>>(emptyList())
    /** 下载失败的：id → (歌, 音质, 原因) */
    val failed = MutableStateFlow<Map<String, Triple<Track, Int, String>>>(emptyMap())
    /** 排队的一次下载请求；seq 区分同一首歌先后几次下载 / 取消 */
    private class Req(val t: Track, val q: Int, val seq: Long)
    private val queue = Channel<Req>(Channel.UNLIMITED)
    /**
     * 每首歌当前有效的那次请求。取消就删掉，重新下载换新号：
     * 旧任务结束时只清理自己那次请求，不会把重新加进来的那次也清掉；下载线程取到过期请求直接跳过。
     * reqs、running、runningSeq 都在 lock 里读写，避免「刚取出还没启动」时取消落空。
     */
    private val lock = Any()
    private val reqs = HashMap<String, Long>()
    private var reqSeq = 0L
    private var runningSeq = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val kv by lazy { Plat.prefs("downloads") }
    private var running: Job? = null
    var onMessage: (String) -> Unit = {}
    /** 上次选的下载音质（-1 = 跟播放音质） */
    var lastQuality: Int
        get() = kv.getInt("q", -1)
        set(v) { kv.edit().putInt("q", v).apply() }

    private fun setItems(next: List<DlItem>) {
        items.value = next
        downloadedIds.value = next.mapTo(HashSet(next.size)) { it.track.id }
        hasAny = next.isNotEmpty() || active.value.isNotEmpty()
    }

    fun init() {
        setItems(runCatching {
            val a = JSONArray(kv.getString("list", "[]") ?: "[]")
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                DlItem(Track.fromJson(it.getJSONObject("t")), it.getString("p"), it.optString("f"), it.optLong("b"), it.optLong("at"))
            }.filter { File(it.path).exists() } // 被删掉的文件不再显示
        }.getOrDefault(emptyList()))
        scope.launch {
            for (r in queue) {
                // 排队时被取消或被新一次下载取代了：跳过。先建好不启动的任务再放开锁，这之后的取消一定能取消到它
                val job = synchronized(lock) {
                    if (reqs[r.t.id] != r.seq) null
                    else launch(start = CoroutineStart.LAZY) { runOne(r.t, r.q, r.seq) }.also { running = it; runningSeq = r.seq }
                } ?: continue
                job.start(); job.join()
                synchronized(lock) { running = null; runningSeq = 0L }
                if (active.value.isEmpty()) withContext(Dispatchers.Main) { onMessage(if (failed.value.isEmpty()) "下载完成" else "下载结束，${failed.value.size} 首失败") }
            }
        }
    }

    /** 下载位置：设置里选过就用选的（写不进去时退回默认），没选就用平台默认 */
    val dir: File get() = (DlPref.custom.takeIf { it.isNotBlank() }?.let { File(it) }
        ?.takeIf { (it.isDirectory || it.mkdirs()) && it.canWrite() } ?: Plat.impl.downloadDir()).also { it.mkdirs() }

    fun has(id: String) = id in downloadedIds.value
    fun file(id: String): File? = items.value.firstOrNull { it.track.id == id }?.let { File(it.path) }?.takeIf { it.exists() }
    /** 曲目行下载状态文本（O(1) + 去重，单首下载不连累其它列表行重组） */
    fun labelNow(id: String): String? = active.value[id]?.let { if (it < 0) "等待下载" else "%.0f%%".format(it * 100) } ?: if (id in downloadedIds.value) "已下载" else null
    fun labelFlow(id: String) = combine(active, downloadedIds) { a, d ->
        a[id]?.let { if (it < 0) "等待下载" else "%.0f%%".format(it * 100) } ?: if (id in d) "已下载" else null
    }.distinctUntilChanged()

    fun download(t: Track, quality: Int = lastQuality.takeIf { it >= 0 } ?: Engine.quality) {
        val seq = synchronized(lock) {
            if (has(t.id) || t.id in reqs) return
            (++reqSeq).also { reqs[t.id] = it }
        }
        failed.update { it - t.id }
        active.update { it + (t.id to -1f) }
        hasAny = true
        jobs.update { it + (t to quality) }
        queue.trySend(Req(t, quality, seq))
    }

    /** 整个列表加进下载队列，返回实际新加的首数 */
    fun downloadAll(list: List<Track>, quality: Int = lastQuality.takeIf { it >= 0 } ?: Engine.quality): Int =
        list.count { t -> (!has(t.id) && t.id !in active.value).also { if (it) download(t, quality) } }

    /** 取消一首（排队中的直接移掉，正在下的中断并删掉半成品） */
    fun cancel(id: String) {
        synchronized(lock) {
            val seq = reqs.remove(id)
            active.update { it - id }
            jobs.update { l -> l.filter { it.first.id != id } }
            if (seq != null && seq == runningSeq) running?.cancel()
        }
        hasAny = items.value.isNotEmpty() || active.value.isNotEmpty()
    }
    fun cancelAll() { jobs.value.map { it.first.id }.forEach { cancel(it) } }
    fun retry(id: String) { failed.value[id]?.let { (t, q, _) -> download(t, q) } }
    fun retryAll() { failed.value.keys.toList().forEach { retry(it) } }
    fun clearFailed() { failed.value = emptyMap() }

    fun delete(id: String) {
        val it = items.value.firstOrNull { x -> x.track.id == id } ?: return
        runCatching { File(it.path).delete(); File(it.path.substringBeforeLast('.') + ".lrc").delete() }
        setItems(items.value - it)
        save()
    }

    /**
     * 下载线程刷新进度、主线程加入 / 取消下载会同时改 active 和 jobs：一律用 update 原子地读改写，
     * 不然新加的任务会被进度刷新覆盖掉、永远不开始下载（0.7.0「下载任务丢失」）
     */
    /** 测试用：这首当前有效的请求序号 */
    internal fun requestOf(id: String): Long? = synchronized(lock) { reqs[id] }
    internal fun reportProgress(id: String, frac: Float) = active.update { if (id in it) it + (id to frac) else it }

    /**
     * 一首结束（成功、失败或取消）：从进行中和任务列表移掉。
     * 带 seq 时只清理这一次请求：这首已经被取消后又重新加进来时，新请求的状态留着
     */
    internal fun finished(id: String, seq: Long? = null) {
        synchronized(lock) {
            val cur = reqs[id]
            if (seq != null && cur != null && cur != seq) return
            reqs.remove(id)
            active.update { it - id }
            jobs.update { l -> l.filter { it.first.id != id } }
        }
        hasAny = items.value.isNotEmpty() || active.value.isNotEmpty()
    }

    internal fun isHlsUrl(url: String): Boolean =
        url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) || ".m3u8" in url.lowercase()

    private suspend fun runOne(t: Track, quality: Int, seq: Long) {
        val safeId = safe(t.id)
        val tmp = File(dir, ".$safeId.part")
        try {
            val s = SourceApi.stream(t.id, quality)
            if (isHlsUrl(s.url)) {
                throw Exception("HLS 流媒体暂不支持离线下载")
            }
            val ext = s.format.ifEmpty { "mp3" }
            val base = safe("${t.artist} - ${t.title}")
            var f = File(dir, "$base.$ext")
            if (f.exists()) f = File(dir, "$base ($safeId).$ext")
            val req = Request.Builder().url(s.url).header("User-Agent", "Mozilla/5.0").apply { MediaHeaders.forUrl(s.url).forEach { (k, v) -> header(k, v) } }.build()
            SourceApi.http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw Exception("HTTP ${r.code}")
                val body = r.body ?: throw Exception("空响应")
                val total = body.contentLength()
                var got = 0L; var last = 0L; var lastMs = 0L
                body.byteStream().use { inp -> tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); got += n
                        if (total > 0 && got - last > 256 * 1024) {
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastMs >= 120L) {
                                last = got; lastMs = nowMs
                                reportProgress(t.id, got.toFloat() / total)
                            }
                        }
                    }
                } }
            }
            if (!tmp.renameTo(f)) { tmp.copyTo(f, true); tmp.delete() }
            // 歌词：有翻译就合并成双语 LRC
            runCatching {
                val d = SourceApi.lyricFull(t.id)
                if (d.lrc.isNotBlank()) File(dir, f.nameWithoutExtension + ".lrc").writeText(if (d.tr.isNullOrBlank()) d.lrc else d.lrc + "\n" + d.tr)
            }
            // 歌词请求包在 runCatching 里会吞掉取消；落账前再确认这次请求还有效，取消了就把文件删掉
            val lrc = File(dir, f.nameWithoutExtension + ".lrc")
            val item = DlItem(t, f.absolutePath, ext.uppercase(), f.length(), System.currentTimeMillis())
            val keep = synchronized(lock) {
                (reqs[t.id] == seq).also { ok -> if (ok) setItems(listOf(item) + items.value.filter { it.track.id != t.id }) }
            }
            if (!keep) { f.delete(); lrc.delete(); return }
            Plat.impl.mediaScan(f)
            save()
        } catch (e: CancellationException) {
            tmp.delete()
        } catch (e: Exception) {
            tmp.delete()
            failed.update { it + (t.id to Triple(t, quality, e.message ?: "未知错误")) }
        } finally {
            finished(t.id, seq)
        }
    }

    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(120).ifEmpty { "track" }

    private fun save() {
        val a = JSONArray()
        items.value.forEach { a.put(JSONObject().put("t", it.track.toJson()).put("p", it.path).put("f", it.format).put("b", it.bytes).put("at", it.at)) }
        kv.edit().putString("list", a.toString()).apply()
    }
}

/** 自定义下载位置（空 = 平台默认）；已经下载的歌留在原来的位置 */
object DlPref {
    var custom by mutableStateOf("")
    fun load() { custom = Plat.prefs("ui").getString("dlDir", null) ?: "" }
    fun set(path: String) { custom = path; Plat.prefs("ui").edit().putString("dlDir", path).apply() }
}
