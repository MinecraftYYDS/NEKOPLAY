package cc.catsuki.nekoplay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/**
 * 听歌识曲（#34）：把声纹交给网易云 audio/match（不需要登录），结果是网易云的歌，
 * 曲目 id 和网易云插件的一致，装了网易云插件就能直接播放。接口见 docs/audio-match.md。
 */
internal object AudioMatch {
    const val URL = "https://interface.music.163.com/api/music/audio/match"
    /** 边录边试：录满这些秒数时各发一次，命中就停 */
    val ATTEMPTS = intArrayOf(3, 6, 9, 12, 15)

    data class Hit(val track: Track, val startMs: Long, val score: Double?)

    /** 一次识别（一段录音）用同一个会话标识 */
    fun newSession(): String {
        val h = (0 until 16).map { Random.nextInt(256) }.toMutableList()
        h[6] = (h[6] and 0x0f) or 0x40; h[8] = (h[8] and 0x3f) or 0x80
        val s = h.joinToString("") { it.toString(16).padStart(2, '0') }
        return "${s.substring(0, 8)}-${s.substring(8, 12)}-${s.substring(12, 16)}-${s.substring(16, 20)}-${s.substring(20)}"
    }

    suspend fun match(p: AudioPrint.Print, session: String, times: Int): List<Hit> = withContext(Dispatchers.IO) {
        val body = FormBody.Builder()
            .add("sessionId", session).add("algorithmCode", "shazam_v2").add("duration", p.duration.toString())
            .add("rawdata", p.rawdata).add("times", times.toString()).add("decrypt", "1").build()
        val req = Request.Builder().url(URL).post(body)
            .header("Origin", "chrome-extension://pgphbbekcgpfaekhcbjamjjkegcclhhd")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
            .build()
        val t0 = System.currentTimeMillis()
        val (code, text) = try {
            SourceApi.http.newCall(req).execute().use { r -> r.code to (r.body?.string() ?: "") }
        } catch (e: Exception) { throw SourceError("识曲服务连不上：${e.message ?: e::class.simpleName}") }
        Debug.log("audio/match", code, System.currentTimeMillis() - t0, "POST", text)
        if (code != 200) throw SourceError("识曲服务返回 HTTP $code")
        parse(text)
    }

    /** 解析返回；code 不是 200 时报错，没命中返回空列表 */
    fun parse(text: String): List<Hit> {
        val j = runCatching { JSONObject(text) }.getOrNull() ?: throw SourceError("识曲服务返回的不是 JSON")
        val code = j.optInt("code", 200)
        if (code != 200) throw SourceError((j.optString("message").ifEmpty { j.optString("msg") }.ifEmpty { "识曲失败" }) + "（$code）")
        val a = j.optJSONObject("data")?.optJSONArray("result") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { r ->
            val s = r.optJSONObject("song") ?: return@mapNotNull null
            val id = s.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return@mapNotNull null
            val ar = (s.optJSONArray("ar") ?: s.optJSONArray("artists") ?: JSONArray()).let { x -> (0 until x.length()).mapNotNull { x.optJSONObject(it) } }
            val al = s.optJSONObject("al") ?: s.optJSONObject("album")
            val names = ar.map { it.optString("name") }.filter { it.isNotEmpty() }
            val t = Track(
                id, s.optString("name"), names.joinToString(" / ").ifEmpty { "未知艺人" }, al?.optString("name").orEmpty(),
                s.optLong("dt").takeIf { it > 0 } ?: s.optLong("duration"),
                al?.optString("picUrl")?.takeIf { it.startsWith("http") }?.replaceFirst("http:", "https:"),
                ar.filter { it.optString("name").isNotEmpty() }.map { it.opt("id")?.toString().orEmpty() to it.optString("name") },
                al?.opt("id")?.toString()?.takeIf { it != "0" }.orEmpty(),
            )
            Hit(t, r.optLong("startTime"), if (r.has("score")) r.optDouble("score") else null)
        }.distinctBy { it.track.id }
    }
}
