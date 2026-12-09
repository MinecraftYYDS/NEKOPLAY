package cc.catsuki.nekoplay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/** The platform vault is deliberately outside of plugin preferences and app backups. */
interface SourceSessionVault {
    fun read(key: String): String?
    fun write(key: String, value: String?)
}

internal object SourceSessions {
    val features get() = if (Plat.impl.sourceSessionVault == null) emptyList() else
        listOf("source.sessions", "auth.slot", "source.resolvePlayback") +
            if (Plat.impl.hasIsolatedWebView) listOf("auth.slot.web") else emptyList()

    private val slotName = Regex("[A-Za-z0-9_-]{1,48}")
    fun slot(source: JsSource): String? = source.meta["playbackSession"]
        ?.takeIf { source.isSource && slotName.matches(it) && Plat.impl.sourceSessionVault != null }

    data class Lease(val key: String, val revision: Long)
    class Snapshot(val lease: Lease, val credential: Any?, val status: String)
    private val lock = Any()
    private val io = Mutex()
    private val revisions = mutableMapOf<String, Long>()
    private val updating = mutableSetOf<String>()
    private val expiredHere = mutableSetOf<String>()
    val changes = MutableStateFlow(0L)

    private fun key(source: JsSource, slot: String) = "${source.id}:$slot"
    private fun own(source: JsSource, slot: String) = slot(source) == slot && Plugins.get(source.id) === source && Plugins.on(source.id)
    private fun revision(key: String) = revisions[key] ?: 0L

    suspend fun snapshot(source: JsSource, slot: String): Snapshot = withContext(Dispatchers.IO) {
        io.withLock {
            val key = key(source, slot)
            val lease = begin(source, slot) ?: return@withLock Snapshot(Lease(key, 0L), null, "unsupported")
            if (synchronized(lock) { key in expiredHere }) return@withLock Snapshot(lease, null, "relogin")
            val raw = Plat.impl.sourceSessionVault!!.read(key)
            val credential = raw?.let { JSONObject(it).opt("credential") }?.takeUnless { it == JSONObject.NULL }
            Snapshot(lease, credential, if (credential != null) "ready" else if (raw != null) "relogin" else "empty")
        }
    }

    fun current(source: JsSource, slot: String, lease: Lease): Boolean = synchronized(lock) {
        own(source, slot) && key(source, slot) == lease.key && lease.key !in updating && revision(lease.key) == lease.revision
    }

    fun begin(source: JsSource, slot: String): Lease? = synchronized(lock) {
        if (!own(source, slot)) return@synchronized null
        val key = key(source, slot)
        Lease(key, revision(key))
    }

    fun use(source: JsSource, slot: String, lease: Lease, action: () -> Unit): Boolean = synchronized(lock) {
        if (!current(source, slot, lease)) return@synchronized false
        action()
        true
    }

    fun invalidate(source: JsSource) = synchronized(lock) {
        val slot = slot(source) ?: return@synchronized
        val key = key(source, slot)
        revisions[key] = revision(key) + 1
        changes.value++
    }

    suspend fun completeLogin(source: JsSource, slot: String, lease: Lease, result: Any?): Boolean {
        val response = result as? JSONObject
        val credential = response?.takeIf { it.optString("state") == "done" }?.opt("credential")
        if (credential !is JSONObject && (credential !is String || credential.isBlank())) throw SourceError("插件未确认独立会话登录成功")
        val raw = JSONObject().put("credential", credential).toString()
        if (raw.encodeToByteArray().size > 32 * 1024) throw SourceError("登录凭证过长")
        return change(source, slot, lease, raw)
    }

    suspend fun remove(source: JsSource, slot: String) = change(source, slot, null, null)
    suspend fun expire(source: JsSource, slot: String, lease: Lease) = change(source, slot, lease, "{}", expired = true)

    private suspend fun change(source: JsSource, slot: String, lease: Lease?, raw: String?, expired: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        io.withLock {
            coroutineContext.ensureActive()
            val key = key(source, slot)
            val accepted = synchronized(lock) {
                if (!own(source, slot) || (lease != null && !current(source, slot, lease))) false
                else updating.add(key)
            }
            if (!accepted) return@withLock false
            var changed = false
            try {
                try { Plat.impl.sourceSessionVault!!.write(key, raw) }
                catch (e: Exception) { if (!expired) throw e }
                changed = true
            } finally {
                synchronized(lock) {
                    updating.remove(key)
                    if (changed) {
                        // A confirmed revocation invalidates in-flight resolutions even if the vault is temporarily locked.
                        if (expired) expiredHere.add(key) else expiredHere.remove(key)
                        revisions[key] = revision(key) + 1
                        changes.value++
                    }
                }
            }
            true
        }
    }
}
