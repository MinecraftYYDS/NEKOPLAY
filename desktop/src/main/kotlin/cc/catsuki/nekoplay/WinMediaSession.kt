package cc.catsuki.nekoplay

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.LongByReference
import java.awt.Window
import java.io.File
import java.net.URI
import javax.swing.Timer

/** Publishes the existing Engine session without a second player or process. Runs on the AWT EDT. */
internal object WinMediaSession {
    @Suppress("FunctionName")
    private interface Api : Library {
        fun neko_smtc_init(hwnd: Pointer): Int
        fun neko_smtc_track(title: WString, artist: WString, album: WString, cover: WString)
        fun neko_smtc_state(playing: Int, canNext: Int, canPrev: Int, posMs: Long, durationMs: Long)
        fun neko_smtc_poll(position: LongByReference): Int
        fun neko_smtc_clear()
        fun neko_smtc_close()
    }

    private data class Metadata(val id: String, val title: String, val artist: String, val album: String, val cover: String)
    private data class Timeline(val playing: Boolean, val next: Boolean, val prev: Boolean, val position: Long, val duration: Long)

    fun attach(window: Window): () -> Unit {
        if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return {}
        val candidates = listOfNotNull(
            System.getProperty("compose.application.resources.dir")?.let { File(it, "neko_smtc.dll") },
            File("resources/windows/neko_smtc.dll"), File("desktop/resources/windows/neko_smtc.dll"),
        )
        val lib = candidates.firstNotNullOfOrNull { dll ->
            if (dll.isFile) runCatching { Native.load(dll.absolutePath, Api::class.java) }.getOrNull() else null
        }
        if (lib == null) { WinMediaKeys.start(); return {} }
        var initialized = false
        var previousTrack: Metadata? = null
        var previousTimeline: Timeline? = null
        val requested = LongByReference()
        val timer = Timer(200, null)
        timer.addActionListener {
            if (!window.isDisplayable) return@addActionListener
            try {
                if (!initialized) {
                    if (lib.neko_smtc_init(Native.getWindowPointer(window)) != 1) {
                        timer.stop()
                        WinMediaKeys.start()
                        return@addActionListener
                    }
                    initialized = true
                }
                val state = Engine.state.value
                val track = state.current
                if (track == null) {
                    if (previousTrack != null) lib.neko_smtc_clear()
                    previousTrack = null
                    previousTimeline = null
                } else {
                    val metadata = Metadata(track.id, track.title, track.artist, track.album, coverUri(track.cover))
                    val duration = track.durationMs.coerceIn(0, 7L * 24 * 60 * 60 * 1000)
                    val pos = Engine.position.value.coerceIn(0L, duration)
                    val timeline = Timeline(state.playing && !state.loading, state.queue.size > 1 || state.fm,
                        state.queue.size > 1 || pos > 3000, pos, duration)
                    if (metadata != previousTrack) {
                        lib.neko_smtc_track(WString(metadata.title), WString(metadata.artist), WString(metadata.album), WString(metadata.cover))
                        previousTrack = metadata
                        previousTimeline = null
                    }
                    if (timeline != previousTimeline) {
                        lib.neko_smtc_state(timeline.playing.flag(), timeline.next.flag(), timeline.prev.flag(), pos, duration)
                        previousTimeline = timeline
                    }
                    repeat(16) {
                        val action = lib.neko_smtc_poll(requested)
                        if (action == 0) return@addActionListener
                        val current = Engine.state.value
                        if (current.current?.id != track.id) return@repeat
                        when (action) {
                            1 -> if (!(if (current.loading) current.want else Engine.isPlaying)) Engine.toggle()
                            2 -> if (if (current.loading) current.want else Engine.isPlaying) Engine.toggle()
                            3 -> if (timeline.next) Engine.next()
                            4 -> if (timeline.prev) Engine.prev()
                            5 -> if (duration > 0 && !current.loading) Engine.seek(requested.value.coerceIn(0, duration))
                        }
                    }
                }
            } catch (ex: Exception) {
                timer.stop()
                if (initialized) runCatching { lib.neko_smtc_close() }
                initialized = false
                WinMediaKeys.start()
                System.err.println("SMTC disabled: ${ex.message}")
            } catch (ex: LinkageError) {
                timer.stop()
                if (initialized) runCatching { lib.neko_smtc_close() }
                initialized = false
                WinMediaKeys.start()
            }
        }
        timer.start()
        return { timer.stop(); if (initialized) runCatching { lib.neko_smtc_close() }; Unit }
    }

    private fun Boolean.flag() = if (this) 1 else 0

    private fun coverUri(cover: String?): String {
        if (cover.isNullOrBlank()) return ""
        return runCatching {
            val uri = URI(cover)
            when (uri.scheme?.lowercase()) {
                "https", "http" -> if (uri.host != null && uri.userInfo == null) uri.toASCIIString() else ""
                "file" -> if (uri.authority.isNullOrEmpty()) uri.toASCIIString() else ""
                else -> ""
            }
        }.getOrDefault("")
    }
}