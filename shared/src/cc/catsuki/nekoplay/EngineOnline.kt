package cc.catsuki.nekoplay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal object EngineOnline {
    fun prefetch(scope: CoroutineScope, state: PlayState, quality: Int, cached: (String) -> Pair<String, String>?) {
        if (state.mode == Mode.SHUFFLE || state.queue.size < 2) return
        val track = state.queue[(state.index + 1) % state.queue.size]
        scope.launch {
            if (track.src == null && Downloads.file(track.id) == null && cached(track.id) == null) {
                runCatching { SourcePlayback.resolve(track.id, quality, MediaPurpose.PRELOAD) }
            }
        }
    }

    fun queue(audio: Audio, prefs: KV?, track: Track, result: SourcePlayback.Result): Stream? {
        if (result.restricted) return null // Resolve again at the playback boundary, before handing anything to audio.
        val stream = result.requireStream()
        val key = EngineCache.key(track.id, stream.level)
        audio.queueNext(stream.url, key, track)
        prefs?.edit()?.putString("fmt_$key", stream.format)?.apply()
        return stream
    }

    fun open(audio: Audio, prefs: KV?, track: Track, result: SourcePlayback.Result, at: Long, play: Boolean): SourcePlayback.Result {
        val borrowed = result.borrowed
        if (borrowed != null) {
            if (play && borrowed.use { audio.openOnline(result.requireStream().url, at, true, track) }) return result
            return open(audio, prefs, track, checkNotNull(result.fallback), at, play)
        }
        val stream = result.requireStream()
        if (result.restricted) {
            audio.openOnline(stream.url, at, play, track)
        } else {
            val key = EngineCache.key(track.id, stream.level)
            audio.open(stream.url, key, at, play, track)
            prefs?.edit()?.putString("fmt_$key", stream.format)?.apply()
        }
        return result
    }
}
