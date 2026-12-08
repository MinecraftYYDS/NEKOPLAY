package cc.catsuki.nekoplay

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 把歌临时放到局域网上（#46，给 DLNA 之类的投放插件用）。
 * 平台只管「给一个文件开一个局域网地址」和「SSDP 搜索设备」，选哪首歌、怎么让设备播放都在插件里。
 */
interface LanHost {
    /** 一个开出去的地址 */
    class Served(val url: String, val size: Long)
    /** 设备 SSDP 回应：description 地址、类型、唯一名、服务器标识 */
    class Found(val location: String, val st: String, val usn: String, val server: String)

    /** 给 [file] 开一个局域网地址，归 [owner]（插件 id）；[peer] 是接收端地址，用来挑对着它的那块网卡 */
    fun serve(owner: String, file: File, name: String, mime: String, peer: String?): Served
    /** 收回地址；[url] 为 null 时收回 [owner] 开过的全部。返回收回了几个 */
    fun stop(owner: String, url: String?): Int
    /** 局域网里发 SSDP M-SEARCH，等 [timeoutMs] 收回应 */
    fun discover(st: String, timeoutMs: Long): List<Found>
}

internal object LanCast {
    /** 一次搜索最多等多久 */
    const val MAX_DISCOVER_MS = 6_000L

    /** 按扩展名给接收端的类型；不认识的格式不投（设备多半也放不了） */
    val MIME = mapOf(
        "mp3" to "audio/mpeg", "flac" to "audio/flac", "m4a" to "audio/mp4", "mp4" to "audio/mp4", "aac" to "audio/aac",
        "ogg" to "audio/ogg", "oga" to "audio/ogg", "opus" to "audio/ogg", "wav" to "audio/wav", "wma" to "audio/x-ms-wma", "ape" to "audio/x-ape",
    )

    /** 这首歌在本机的文件：本地歌、已下载的歌；别的（在线没下载、WebDAV）返回 null */
    fun fileOf(t: Track): File? {
        t.src?.takeIf { it.startsWith("file:") }?.let { src ->
            runCatching { File(java.net.URI(src)) }.getOrNull()?.takeIf { it.isFile }?.let { return it }
        }
        return Downloads.file(t.id)?.takeIf { it.isFile }
    }

    /** 文件名里只留安全字符（接收端拿它当标题兜底，有的设备看扩展名认格式） */
    fun safeName(title: String, ext: String): String {
        val base = title.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("").trim('_').take(60).ifEmpty { "track" }
        return "$base.$ext"
    }

    /** 插件的 nk.lan.serve：返回 {url, mime, size, name, title, artist, album, duration, cover} */
    fun serve(s: JsSource, host: LanHost, t: Track, peer: String?): JSONObject {
        if (peer != null && (peer.isBlank() || !NetAddr.isPrivate(peer))) throw SourceError("接收端要是局域网地址：$peer")
        if (t.src?.startsWith("dav:") == true) throw SourceError("WebDAV 上的歌暂不支持投放，先下载到本机")
        val f = fileOf(t) ?: throw SourceError("只能投放本地歌或已下载的歌")
        val ext = f.extension.lowercase()
        val mime = MIME[ext] ?: throw SourceError("不支持投放这种格式：.$ext")
        val r = host.serve(s.id, f, safeName(t.title, ext), mime, peer)
        return PluginBridge.trackJson(t).put("url", r.url).put("mime", mime).put("size", r.size).put("ext", ext)
    }

    fun discoverJson(host: LanHost, st: String, timeoutMs: Long): String = JSONArray().apply {
        host.discover(st.ifBlank { "ssdp:all" }.take(200), timeoutMs.coerceIn(300, MAX_DISCOVER_MS))
            // 只给局域网里的设备地址：插件拿 lan 权限去读设备说明
            .filter { f -> NetAddr.host(f.location)?.let { NetAddr.isPrivate(it) } == true }
            .forEach { put(JSONObject().put("location", it.location).put("st", it.st).put("usn", it.usn).put("server", it.server)) }
    }.toString()
}
