package cc.catsuki.nekoplay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal enum class MediaPurpose { PLAYBACK, PRELOAD, DOWNLOAD }

internal object SourcePlayback {
    data class Borrowed(val source: JsSource, val slot: String, val lease: SourceSessions.Lease, val badge: String) {
        fun current() = SourceSessions.current(source, slot, lease)
        fun use(action: () -> Unit) = SourceSessions.use(source, slot, lease, action)
    }

    data class Result(
        val stream: Stream?, val error: String, val restricted: Boolean = false,
        val borrowed: Borrowed? = null, val fallback: Result? = null,
    ) {
        fun requireStream() = stream ?: throw SourceError(error)
    }

    private data class Key(val source: JsSource, val id: String, val quality: Int, val purpose: MediaPurpose?)
    private data class Cached(val result: JSONObject, val at: Long)
    private val cache = mutableMapOf<Key, Cached>()
    private val lock = Mutex()
    private const val TTL = 8 * 60_000L

    suspend fun forget(id: String) = lock.withLock { cache.keys.removeAll { it.id == id } }

    private suspend fun primary(source: JsSource, id: String, quality: Int, purpose: MediaPurpose, slot: String?): JSONObject {
        // Legacy plugins retain the shared address cache used by gapless playback.
        val key = Key(source, id, quality, purpose.takeIf { slot != null })
        val now = System.currentTimeMillis()
        lock.withLock { cache[key]?.takeIf { now - it.at < TTL } }?.let { return it.result }
        val result = if (slot == null) source.call("stream", Plugins.raw(id), quality)
            else source.call("stream", Plugins.raw(id), quality, JSONObject().put("purpose", purpose.name.lowercase()))
        val json = result as? JSONObject ?: JSONObject()
        if (json.optString("url").isNotEmpty() && json.optString("restriction").isEmpty()) lock.withLock {
            cache.entries.removeAll { now - it.value.at >= TTL }
            cache[key] = Cached(json, now)
        }
        return json
    }

    private fun stream(json: JSONObject): Stream? {
        val url = json.optString("url").takeIf { it.isNotBlank() } ?: return null
        val trial = if (json.optBoolean("trial")) json.optString("message").ifEmpty { "当前只能放试听片段" } else null
        val format = json.optString("ext").ifEmpty { url.substringBefore('?').substringAfterLast('.', "mp3") }
        return Stream(url, format, json.optInt("kbps"), json.optString("level", "standard"), trial)
    }

    suspend fun resolve(id: String, quality: Int, purpose: MediaPurpose): Result {
        val source = Plugins.of(id)
        val slot = SourceSessions.slot(source)
        val primary = primary(source, id, quality, purpose, slot)
        val stream = stream(primary)
        val error = primary.optString("error").ifEmpty { "插件没有给出播放地址" }
        val eligibleSlot = slot?.takeIf { primary.optString("restriction") == "vip" && (stream == null || stream.trial != null) }
        val base = Result(stream, error, eligibleSlot != null)
        if (purpose != MediaPurpose.PLAYBACK || eligibleSlot == null || !source.has("resolvePlayback")) return base
        return borrow(source, eligibleSlot, id, quality, primary, base)
    }

    private suspend fun borrow(source: JsSource, slot: String, id: String, quality: Int, primary: JSONObject, base: Result): Result {
        val session = try { SourceSessions.snapshot(source, slot) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { return base.withMessage("暂时无法读取独立播放会话") }
        val credential = session.credential ?: return if (session.status == "relogin") base.withMessage("独立播放会话需要重新登录") else base
        val isolated = source.isolatedCopy()
        try {
            val ctx = JSONObject().put("purpose", "playback").put("slot", slot).put("credential", credential)
            val resolved = isolated.call("resolvePlayback", Plugins.raw(id), quality, primary, ctx) as? JSONObject ?: return base
            if (!SourceSessions.current(source, slot, session.lease)) return base
            when (resolved.optString("status")) {
                "relogin" -> if (SourceSessions.expire(source, slot, session.lease)) return base.withMessage("独立播放会话需要重新登录")
                "temporaryError" -> return base.withMessage("独立播放会话暂时不可用")
                "ok" -> {
                    val borrowed = stream(resolved)?.takeIf { it.trial == null && isOnline(it.url) } ?: return base
                    val badge = resolved.optString("badge").trim().take(40).ifEmpty { "借用 VIP" }
                    return Result(borrowed, base.error, borrowed = Borrowed(source, slot, session.lease, badge), fallback = base)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (SourceSessions.current(source, slot, session.lease)) return base.withMessage("独立播放会话暂时不可用")
        } finally {
            isolated.close()
        }
        return base
    }

    private fun Result.withMessage(message: String) = copy(
        stream = stream?.copy(trial = "${stream.trial} · $message"),
        error = message,
    )

    private fun isOnline(url: String) = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
}
