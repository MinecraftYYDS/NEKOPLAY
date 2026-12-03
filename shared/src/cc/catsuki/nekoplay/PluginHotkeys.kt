package cc.catsuki.nekoplay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 插件全局快捷键解析与注册表（纯逻辑层，泛化自 PR #12）。
 * 只有声明并获授 `hotkeys` 权限的插件，其 commands[].defaultHotkey 才会进入系统注册表。
 */
object PluginHotkeys {
    const val MOD_ALT = 0x0001
    const val MOD_CTRL = 0x0002
    const val MOD_SHIFT = 0x0004
    const val MOD_WIN = 0x0008
    const val MOD_NOREPEAT = 0x4000

    data class Chord(val modifiers: Int, val vk: Int, val normalized: String)
    data class Binding(val pid: String, val commandId: String, val title: String, val action: String, val chord: Chord)

    /** 平台热键线程是否可用，以及各命令注册状态（key = "pid:commandId"） */
    var available by mutableStateOf(false)
    var statuses by mutableStateOf<Map<String, String>>(emptyMap())

    /** 解析如 "Ctrl+Alt+D" / "Ctrl+Shift+F9" 为标准修饰键掩码 + Win32 VK 码；不合法返回 null */
    fun parse(raw: String): Chord? {
        val parts = raw.split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        var mods = 0
        val modNames = mutableListOf<String>()
        for (i in 0 until parts.lastIndex) {
            when (parts[i].lowercase()) {
                "ctrl", "control" -> if ((mods and MOD_CTRL) == 0) { mods = mods or MOD_CTRL; modNames += "Ctrl" }
                "alt", "option" -> if ((mods and MOD_ALT) == 0) { mods = mods or MOD_ALT; modNames += "Alt" }
                "shift" -> if ((mods and MOD_SHIFT) == 0) { mods = mods or MOD_SHIFT; modNames += "Shift" }
                "win", "meta", "cmd", "super" -> if ((mods and MOD_WIN) == 0) { mods = mods or MOD_WIN; modNames += "Win" }
                else -> return null
            }
        }
        if (mods == 0) return null
        val keyToken = parts.last().uppercase()
        val vk = keyToVk(keyToken) ?: return null
        return Chord(mods, vk, (modNames + keyToken).joinToString("+"))
    }

    private fun keyToVk(token: String): Int? = when {
        token.length == 1 && token[0] in 'A'..'Z' -> token[0].code
        token.length == 1 && token[0] in '0'..'9' -> token[0].code
        token.startsWith("F") && token.drop(1).toIntOrNull() in 1..12 -> 0x70 + (token.drop(1).toInt() - 1)
        token == "SPACE" -> 0x20
        token == "UP" -> 0x26
        token == "DOWN" -> 0x28
        token == "LEFT" -> 0x25
        token == "RIGHT" -> 0x27
        else -> null
    }

    /** 收集所有已启用且获授 `hotkeys` 权限的插件快捷键绑定（按注册顺序去重，冲突者丢弃并记录） */
    fun activeBindings(): Pair<List<Binding>, Map<String, String>> {
        val out = mutableListOf<Binding>()
        val used = HashMap<Pair<Int, Int>, String>()
        val errs = LinkedHashMap<String, String>()
        for (s in Plugins.enabled) {
            if (!s.allowed("hotkeys")) continue
            for (cmd in PluginExtV4.commandsOf(s)) {
                if (cmd.defaultHotkey.isBlank()) continue
                val fullId = "${s.id}:${cmd.id}"
                val chord = parse(cmd.defaultHotkey)
                if (chord == null) {
                    errs[fullId] = "无效快捷键：${cmd.defaultHotkey}"
                    continue
                }
                val key = chord.modifiers to chord.vk
                val owner = used[key]
                if (owner != null) {
                    errs[fullId] = "与 $owner 冲突（${chord.normalized}）"
                    continue
                }
                used[key] = fullId
                out += Binding(s.id, cmd.id, cmd.title, cmd.action, chord)
            }
        }
        return out to errs
    }
}
