package cc.catsuki.nekoplay

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64

internal fun desktopSourceSessionVault(): SourceSessionVault? = when {
    Platform.isWindows() -> {
        val local = System.getenv("LOCALAPPDATA") ?: File(System.getProperty("user.home"), "AppData/Local").path
        WindowsSessionVault(File(local, "NEKOPLAY/source-sessions"))
    }
    Platform.isMac() -> MacSessionVault
    Platform.isLinux() -> SecretServiceVault.create()
    else -> null
}

internal class WindowsSessionVault(private val dir: File) : SourceSessionVault {
    @Structure.FieldOrder("size", "bytes")
    class Blob : Structure() {
        @JvmField var size: Int = 0
        @JvmField var bytes: Pointer? = null
    }

    interface Crypt : StdCallLibrary {
        fun CryptProtectData(input: Blob, description: Pointer?, entropy: Blob, reserved: Pointer?, prompt: Pointer?, flags: Int, output: Blob): Boolean
        fun CryptUnprotectData(input: Blob, description: Pointer?, entropy: Blob, reserved: Pointer?, prompt: Pointer?, flags: Int, output: Blob): Boolean
    }

    interface Kernel : StdCallLibrary { fun LocalFree(pointer: Pointer): Pointer? }

    private val crypt by lazy { Native.load("crypt32", Crypt::class.java) }
    private val kernel by lazy { Native.load("kernel32", Kernel::class.java) }
    private fun blob(data: ByteArray) = Blob().apply {
        size = data.size
        bytes = com.sun.jna.Memory(size.toLong()).apply { write(0, data, 0, data.size) }
    }

    private fun crypt(data: ByteArray, key: String, protect: Boolean): ByteArray {
        val input = blob(data)
        val entropy = blob(key.encodeToByteArray())
        val out = Blob()
        val ok = if (protect) crypt.CryptProtectData(input, null, entropy, null, null, 1, out)
            else crypt.CryptUnprotectData(input, null, entropy, null, null, 1, out)
        check(ok)
        val bytes = checkNotNull(out.bytes)
        return try { bytes.getByteArray(0, out.size) } finally { kernel.LocalFree(bytes) }
    }

    private fun file(key: String) = File(dir, Hash.md5(key.encodeToByteArray()))

    override fun read(key: String): String? = file(key).takeIf { it.exists() }
        ?.let { crypt(Base64.decode(it.readText()), key, false).decodeToString() }

    override fun write(key: String, value: String?) {
        val file = file(key)
        if (value == null) check(!file.exists() || file.delete())
        else {
            dir.mkdirs()
            file.writeTextAtomic(Base64.encode(crypt(value.encodeToByteArray(), key, true)))
        }
    }
}

internal object MacSessionVault : SourceSessionVault {
    interface Security : Library {
        fun SecKeychainFindGenericPassword(keychain: Pointer?, sl: Int, service: ByteArray, kl: Int, key: ByteArray,
            length: IntByReference?, data: PointerByReference?, item: PointerByReference?): Int
        fun SecKeychainAddGenericPassword(keychain: Pointer?, sl: Int, service: ByteArray, kl: Int, key: ByteArray,
            length: Int, data: ByteArray, item: PointerByReference?): Int
        fun SecKeychainItemModifyAttributesAndData(item: Pointer, attrs: Pointer?, length: Int, data: ByteArray): Int
        fun SecKeychainItemDelete(item: Pointer): Int
        fun SecKeychainItemFreeContent(attrs: Pointer?, data: Pointer): Int
    }
    interface Foundation : Library { fun CFRelease(pointer: Pointer) }
    interface SystemLibrary : Library { fun gethostuuid(uuid: ByteArray, timeout: Timeout): Int }
    @Structure.FieldOrder("seconds", "nanoseconds")
    class Timeout : Structure() {
        @JvmField var seconds = 2L
        @JvmField var nanoseconds = 0L
    }

    private val sec by lazy { Native.load("/System/Library/Frameworks/Security.framework/Security", Security::class.java) }
    private val cf by lazy { Native.load("/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation", Foundation::class.java) }
    private val service by lazy {
        val host = ByteArray(16)
        check(Native.load("System", SystemLibrary::class.java).gethostuuid(host, Timeout()) == 0)
        "cc.catsuki.nekoplay.source-session.${Base64.encode(host)}".encodeToByteArray()
    }
    private const val NOT_FOUND = -25300

    override fun read(key: String): String? {
        val k = key.encodeToByteArray()
        val size = IntByReference()
        val data = PointerByReference()
        val result = sec.SecKeychainFindGenericPassword(null, service.size, service, k.size, k, size, data, null)
        if (result == NOT_FOUND) return null
        check(result == 0)
        return try { data.value.getByteArray(0, size.value).decodeToString() }
        finally { sec.SecKeychainItemFreeContent(null, data.value) }
    }

    override fun write(key: String, value: String?) {
        val k = key.encodeToByteArray()
        val data = value?.encodeToByteArray()
        val item = PointerByReference()
        val result = sec.SecKeychainFindGenericPassword(null, service.size, service, k.size, k, null, null, item)
        if (result == NOT_FOUND) {
            if (data != null) check(sec.SecKeychainAddGenericPassword(null, service.size, service, k.size, k, data.size, data, null) == 0)
            return
        }
        check(result == 0)
        try {
            if (data == null) check(sec.SecKeychainItemDelete(item.value) == 0)
            else check(sec.SecKeychainItemModifyAttributesAndData(item.value, null, data.size, data) == 0)
        } finally { cf.CFRelease(item.value) }
    }
}

private class SecretServiceVault(private val executable: File, private val device: String) : SourceSessionVault {
    companion object {
        fun create(): SourceSessionVault? {
            val binary = listOf("/usr/bin/secret-tool", "/bin/secret-tool").map(::File).firstOrNull { it.canExecute() } ?: return null
            val machine = runCatching { File("/etc/machine-id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
            return SecretServiceVault(binary, machine)
        }
    }

    private fun run(command: List<String>, key: String, value: String? = null): Pair<Int, String> {
        val args = listOf(executable.path) + command + listOf("application", "cc.catsuki.nekoplay.source-session", "device", device, "slot", key)
        val process = ProcessBuilder(args).redirectErrorStream(true).start()
        try {
            process.outputStream.use { if (value != null) it.write(value.encodeToByteArray()) }
            val output = java.util.concurrent.CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readText() } }
            check(process.waitFor(8, TimeUnit.SECONDS))
            return process.exitValue() to output.get(1, TimeUnit.SECONDS).trimEnd('\r', '\n')
        } finally { if (process.isAlive) process.destroyForcibly() }
    }

    override fun read(key: String): String? {
        val (code, value) = run(listOf("lookup"), key)
        check(code == 0 || (code == 1 && value.isEmpty()))
        return value.takeIf { code == 0 && it.isNotEmpty() }
    }

    override fun write(key: String, value: String?) {
        if (value != null) check(run(listOf("store", "--label=NEKOPLAY playback session"), key, value).first == 0)
        else {
            val (code, message) = run(listOf("clear"), key)
            check(code == 0 || (message.isEmpty() && read(key) == null))
        }
    }
}
