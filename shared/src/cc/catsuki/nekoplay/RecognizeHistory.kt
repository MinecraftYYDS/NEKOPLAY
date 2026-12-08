package cc.catsuki.nekoplay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 识曲记录（#44）：识曲页和浮窗认出来的歌，新的在前。存在 recognize.json，只在本机。
 * 同一首歌 [SAME_MS] 之内又认出来（连续识别时很常见）只刷新时间，不重复记。
 */
internal object RecognizeHistory {
    data class Entry(val track: Track, val at: Long, val startMs: Long)

    const val MAX = 500
    const val SAME_MS = 10 * 60_000L

    val list = MutableStateFlow<List<Entry>>(emptyList())
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var saveJob: Job? = null
    private var loaded = false
    private val file get() = File(Plat.impl.filesDir, "recognize.json")

    /** 新记录放最前；和最新一条是同一首、隔得不久就只更新那一条 */
    fun added(l: List<Entry>, e: Entry): List<Entry> {
        val head = l.firstOrNull()
        return if (head != null && head.track.id == e.track.id && e.at - head.at in 0 until SAME_MS) listOf(e) + l.drop(1)
        else (listOf(e) + l).take(MAX)
    }

    fun add(hit: AudioMatch.Hit, at: Long = System.currentTimeMillis()) {
        load(); list.value = added(list.value, Entry(hit.track, at, hit.startMs)); save()
    }

    fun remove(e: Entry) { load(); list.value = list.value - e; save() }
    fun clear() { load(); list.value = emptyList(); save() }

    fun load() {
        if (loaded) return
        loaded = true
        list.value = runCatching { if (file.exists()) decode(file.readText()) else emptyList() }.getOrDefault(emptyList())
    }

    private fun save() {
        val snap = list.value
        saveJob?.cancel()
        saveJob = io.launch { delay(300); runCatching { file.writeText(encode(snap)) } }
    }

    fun encode(l: List<Entry>): String =
        JSONArray().also { a -> l.forEach { a.put(JSONObject().put("t", it.track.toJson()).put("at", it.at).put("s", it.startMs)) } }.toString()

    fun decode(s: String): List<Entry> {
        val a = JSONArray(s)
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            runCatching { Entry(Track.fromJson(o.getJSONObject("t")), o.optLong("at"), o.optLong("s")) }.getOrNull()
        }.take(MAX)
    }
}

/** 识曲结果的时间推算（#44） */
internal object RecognizeClock {
    /** 连续识别：认出来后最多隔这么久再听一次（中途切歌也能接上） */
    const val MAX_WAIT_MS = 30_000L
    /** 没认出来时隔一会儿再听 */
    const val RETRY_MS = 2_000L

    /** 歌现在放到哪：片段开始的位置 + 开始录音到现在过了多久 */
    fun songPos(startMs: Long, recAt: Long, now: Long): Long = startMs + (now - recAt).coerceAtLeast(0)

    /** 认出来以后等多久再听：这首剩下的时间，最多 [MAX_WAIT_MS]；不知道时长按最长等 */
    fun waitAfterHit(durationMs: Long, posMs: Long): Long =
        if (durationMs <= 0) MAX_WAIT_MS else (durationMs - posMs).coerceIn(0, MAX_WAIT_MS)

    /**
     * 这次识别完下一步：null 停下；否则过多少毫秒再听。
     * 不是连续识别、出错、全程没声音（多半不让录，再听也一样）都停下。
     */
    fun next(auto: Boolean, r: ListenResult, quiet: Boolean, recAt: Long, now: Long): Long? = when {
        !auto || r is ListenResult.Failed || quiet -> null
        r is ListenResult.Found -> r.hits.first().let { waitAfterHit(it.track.durationMs, songPos(it.startMs, recAt, now)) }
        else -> RETRY_MS
    }

    /** 新结果要不要换掉显示的：连续识别时没认出来就留着上一首 */
    fun replaces(auto: Boolean, r: ListenResult, shown: ListenResult?): Boolean =
        !auto || r !is ListenResult.NotFound || shown !is ListenResult.Found
}
