package cc.catsuki.nekoplay

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.LongByReference
import java.awt.EventQueue
import java.awt.Window
import java.io.File
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Publishes the existing Engine session without a second player or process. Runs JNA/WinRT off the AWT EDT. */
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
    private data class StatusKey(val playing: Boolean, val next: Boolean, val prev: Boolean, val duration: Long)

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

        val stopped = AtomicBoolean(false)
        val worker = Thread({
            var initialized = false
            var hwnd: Pointer? = null
            var previousTrack: Metadata? = null
            var previousStatus: StatusKey? = null
            var lastSyncPos = -1L
            var lastSyncWall = 0L
            val requested = LongByReference()
            try {
                while (!stopped.get()) {
                    if (!initialized) {
                        val ptr = hwnd ?: resolveWindowPointer(window)?.also { hwnd = it }
                        if (ptr == null) { Thread.sleep(150); continue }
                        if (lib.neko_smtc_init(ptr) != 1) {
                            WinMediaKeys.start()
                            return@Thread
                        }
                        initialized = true
                    }
                    val state = Engine.state.value
                    val track = state.current
                    if (track == null) {
                        if (previousTrack != null) lib.neko_smtc_clear()
                        previousTrack = null
                        previousStatus = null
                        lastSyncPos = -1L
                    } else {
                        val metadata = Metadata(track.id, track.title, track.artist, track.album, coverUri(track.cover))
                        val duration = track.durationMs.coerceIn(0, 7L * 24 * 60 * 60 * 1000)
                        val pos = Engine.position.value.coerceIn(0L, duration)
                        val playing = state.playing && !state.loading
                        val canNext = state.queue.size > 1 || state.fm
                        val canPrev = state.queue.size > 1 || pos > 3000
                        val status = StatusKey(playing, canNext, canPrev, duration)
                        if (metadata != previousTrack) {
                            lib.neko_smtc_track(WString(metadata.title), WString(metadata.artist), WString(metadata.album), WString(metadata.cover))
                            previousTrack = metadata
                            previousStatus = null
                            lastSyncPos = -1L
                        }
                        val now = System.currentTimeMillis()
                        val expectedPos = if (lastSyncPos >= 0L && playing) lastSyncPos + (now - lastSyncWall) else lastSyncPos
                        val drifted = lastSyncPos < 0L || abs(pos - expectedPos) > 1500L
                        if (status != previousStatus || drifted) {
                            lib.neko_smtc_state(playing.flag(), canNext.flag(), canPrev.flag(), pos, duration)
                            previousStatus = status
                            lastSyncPos = pos
                            lastSyncWall = now
                        }
                        repeat(16) {
                            val action = lib.neko_smtc_poll(requested)
                            if (action == 0) return@repeat
                            val seekTo = requested.value
                            EventQueue.invokeLater {
                                val current = Engine.state.value
                                if (current.current?.id != track.id) return@invokeLater
                                when (action) {
                                    1 -> if (!(if (current.loading) current.want else Engine.isPlaying)) Engine.toggle()
                                    2 -> if (if (current.loading) current.want else Engine.isPlaying) Engine.toggle()
                                    3 -> if (canNext) Engine.next()
                                    4 -> if (canPrev) Engine.prev()
                                    5 -> if (duration > 0 && !current.loading) Engine.seek(seekTo.coerceIn(0, duration))
                                }
                            }
                        }
                    }
                    Thread.sleep(200)
                }
            } catch (_: InterruptedException) {
            } catch (ex: Throwable) {
                WinMediaKeys.start()
                System.err.println("SMTC disabled: ${ex.message}")
            } finally {
                if (initialized) runCatching { lib.neko_smtc_close() }
            }
        }, "neko-win-smtc").apply { isDaemon = true }
        worker.start()
        return {
            stopped.set(true)
            worker.interrupt()
        }
    }

    private fun resolveWindowPointer(window: Window): Pointer? {
        var result: Pointer? = null
        runCatching {
            if (EventQueue.isDispatchThread()) {
                if (window.isDisplayable) result = Native.getWindowPointer(window)
            } else {
                EventQueue.invokeAndWait {
                    if (window.isDisplayable) result = Native.getWindowPointer(window)
                }
            }
        }
        return result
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
