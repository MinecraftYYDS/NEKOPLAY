package cc.catsuki.nekoplay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.win32.StdCallLibrary
import java.awt.EventQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * Windows 插件全局快捷键注册器（泛化自 PR #12 WinDeskLyricHotkeys）：
 * 仅注册已授权 `hotkeys` 权限的插件声明的指定组合键，不安装任何全局键盘钩子。
 */
@Composable
internal fun BindPluginGlobalHotkeys() {
    if (!System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)) return
    val worker = remember { WinPluginHotkeyWorker() }
    DisposableEffect(worker) {
        PluginHotkeys.available = true
        worker.start()
        onDispose {
            worker.stop()
            PluginHotkeys.available = false
            PluginHotkeys.statuses = emptyMap()
        }
    }
    Plugins.rev
    val (bindings, parseErrs) = remember(Plugins.rev) { PluginHotkeys.activeBindings() }
    SideEffect { worker.update(bindings, parseErrs) }
}

private class WinPluginHotkeyWorker {
    @Suppress("FunctionName")
    private interface User32 : StdCallLibrary {
        fun RegisterHotKey(hwnd: Pointer?, id: Int, modifiers: Int, vk: Int): Boolean
        fun UnregisterHotKey(hwnd: Pointer?, id: Int): Boolean
        fun PeekMessageW(message: Msg, hwnd: Pointer?, min: Int, max: Int, remove: Int): Boolean
        fun GetMessageW(message: Msg, hwnd: Pointer?, min: Int, max: Int): Int
        fun PostThreadMessageW(thread: Int, message: Int, wParam: Pointer?, lParam: Pointer?): Boolean
    }

    @Suppress("FunctionName")
    private interface Kernel32 : StdCallLibrary {
        fun GetCurrentThreadId(): Int
    }

    @Structure.FieldOrder("hwnd", "message", "wParam", "lParam", "time", "x", "y", "lPrivate")
    class Msg : Structure() {
        @JvmField var hwnd: Pointer? = null
        @JvmField var message = 0
        @JvmField var wParam: Pointer? = null
        @JvmField var lParam: Pointer? = null
        @JvmField var time = 0
        @JvmField var x = 0
        @JvmField var y = 0
        @JvmField var lPrivate = 0
    }

    private data class Request(val bindings: List<PluginHotkeys.Binding>, val parseErrs: Map<String, String>)
    private data class Endpoint(val u32: User32, val threadId: Int)

    private val latest = AtomicReference<Request?>(null)
    @Volatile private var endpoint: Endpoint? = null
    @Volatile private var closed = false

    fun start() {
        Thread({ loop() }, "neko-plugin-hotkeys").apply { isDaemon = true }.start()
    }

    fun stop() {
        closed = true
        endpoint?.let { it.u32.PostThreadMessageW(it.threadId, WM_QUIT, null, null) }
    }

    fun update(bindings: List<PluginHotkeys.Binding>, parseErrs: Map<String, String>) {
        if (closed) return
        val req = Request(bindings, parseErrs)
        if (req == latest.get()) return
        latest.set(req)
        endpoint?.let { it.u32.PostThreadMessageW(it.threadId, WM_RELOAD, null, null) }
    }

    private fun loop() {
        val u32 = runCatching { Native.load("user32", User32::class.java) }.getOrNull() ?: return
        val k32 = runCatching { Native.load("kernel32", Kernel32::class.java) }.getOrNull() ?: return
        val tid = k32.GetCurrentThreadId()
        val msg = Msg()
        u32.PeekMessageW(msg, null, 0, 0, 0) // 强制创建线程消息队列
        endpoint = Endpoint(u32, tid)
        val registered = HashMap<Int, PluginHotkeys.Binding>()

        fun applyLatest() {
            registered.keys.forEach { id -> runCatching { u32.UnregisterHotKey(null, id) } }
            registered.clear()
            val req = latest.get() ?: return
            val statusOut = LinkedHashMap<String, String>(req.parseErrs)
            req.bindings.forEachIndexed { idx, b ->
                val id = idx + 1
                val ok = runCatching { u32.RegisterHotKey(null, id, b.chord.modifiers or PluginHotkeys.MOD_NOREPEAT, b.chord.vk) }.getOrDefault(false)
                val fullId = "${b.pid}:${b.commandId}"
                if (ok) {
                    registered[id] = b
                    statusOut[fullId] = "已注册（${b.chord.normalized}）"
                } else {
                    statusOut[fullId] = "注册失败，可能已被其他程序占用（${b.chord.normalized}）"
                }
            }
            EventQueue.invokeLater { PluginHotkeys.statuses = statusOut }
        }

        try {
            applyLatest()
            while (!closed && u32.GetMessageW(msg, null, 0, 0) > 0) {
                when (msg.message) {
                    WM_RELOAD -> applyLatest()
                    WM_HOTKEY -> {
                        val id = msg.wParam?.let { Pointer.nativeValue(it).toInt() } ?: 0
                        val b = registered[id] ?: continue
                        EventQueue.invokeLater { dispatchPluginExtAction(b.pid, b.action, Keys.nav) }
                    }
                }
            }
        } finally {
            registered.keys.forEach { id -> runCatching { u32.UnregisterHotKey(null, id) } }
            endpoint = null
        }
    }

    companion object {
        private const val WM_QUIT = 0x0012
        private const val WM_HOTKEY = 0x0312
        private const val WM_RELOAD = 0x8001
    }
}
