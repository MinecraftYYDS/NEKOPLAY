package cc.catsuki.nekoplay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本体弹窗（#55）：插件要用户确认、输入或选择时，由本体画弹窗，标题上始终写明是哪个插件。
 * 配对服务器、接备份、导入导出登录数据这些敏感操作也走这里，密码这类字段只在本体里用，不交给插件。
 * 每个插件同一时间只能有一个弹窗在等回答；5 分钟没人理当作取消。
 */
object HostAsk {
    const val TIMEOUT_MS = 5 * 60_000L
    const val MAX_TITLE = 80
    const val MAX_TEXT = 1000
    const val MAX_ITEMS = 50

    /** kind：text 文字、password 密码、check 开关、choice 单选（[options] 为可选项，value 为选中的 id） */
    class Field(val key: String, val kind: String, val label: String = "", val sub: String = "", val value: String = "", val on: Boolean = false,
        val options: List<Pair<String, String>> = emptyList(), val hint: String = "")

    class Req(val pid: String, val title: String, val text: String, val fields: List<Field>, val ok: String, val cancel: String, val danger: Boolean,
        val check: (suspend (JSONObject) -> String?)?) {
        internal val done = CompletableDeferred<JSONObject?>()
        /** check 返回的错误（比如密码不对），显示在弹窗里让用户再试 */
        var error by mutableStateOf<String?>(null)
        var busy by mutableStateOf(false)
        val from: String get() = Plugins.get(pid)?.name ?: pid
    }

    val queue = mutableStateListOf<Req>()

    /** 弹窗并等用户回答：取消或超时返回 null；确定返回各字段的值（check 为布尔，其余为字符串） */
    suspend fun ask(pid: String, title: String, text: String = "", fields: List<Field> = emptyList(), ok: String = "确定", cancel: String = "取消",
        danger: Boolean = false, check: (suspend (JSONObject) -> String?)? = null): JSONObject? {
        val r = synchronized(this) {
            if (queue.any { it.pid == pid }) throw SourceError("插件「${Plugins.get(pid)?.name ?: pid}」已经有一个弹窗在等回答")
            Req(pid, title.take(MAX_TITLE), text.take(MAX_TEXT), fields.take(MAX_ITEMS), ok, cancel, danger, check).also { queue += it }
        }
        try { return withTimeoutOrNull(TIMEOUT_MS) { r.done.await() } }
        finally { synchronized(this) { queue.remove(r) } }
    }

    /** 界面回答：values 为 null 表示取消 */
    fun cancel(r: Req) = finish(r, null)
    /** 回答后马上从队列拿掉（界面立刻关），等待方随后醒来 */
    private fun finish(r: Req, v: JSONObject?) { synchronized(this) { queue.remove(r) }; r.done.complete(v) }
    suspend fun submit(r: Req, values: JSONObject) {
        val c = r.check
        if (c == null) { finish(r, values); return }
        r.busy = true; r.error = null
        val err = try { c(values) } catch (e: Throwable) { e.message ?: e.toString() }
        r.busy = false
        if (err == null) finish(r, values) else r.error = err
    }

    /** 插件被关掉或删除：它的弹窗一起取消 */
    fun dropAll(pid: String) { synchronized(this) { queue.filter { it.pid == pid } }.forEach { cancel(it) } }

    // ---------- 给插件用的三种通用弹窗（nk.ui.confirm / prompt / choose） ----------
    suspend fun confirm(pid: String, o: JSONObject): Boolean =
        ask(pid, o.optString("title"), o.optString("text"), ok = o.optString("ok").ifEmpty { "确定" }.take(12), danger = o.optBoolean("danger")) != null

    suspend fun prompt(pid: String, o: JSONObject): String? = ask(pid, o.optString("title"), o.optString("text"),
        listOf(Field("v", if (o.optBoolean("password")) "password" else "text", value = o.optString("value").take(MAX_TEXT), hint = o.optString("hint").take(MAX_TITLE))),
        ok = o.optString("ok").ifEmpty { "确定" }.take(12))?.optString("v")

    /** 单选返回 id，多选返回 id 数组；取消返回 null */
    suspend fun choose(pid: String, o: JSONObject): Any? {
        val items = o.optJSONArray("items") ?: JSONArray()
        val opts = (0 until minOf(items.length(), MAX_ITEMS)).mapNotNull { i ->
            items.optJSONObject(i)?.let { it.optString("id").ifEmpty { null }?.let { id -> Triple(id, it.optString("label").ifEmpty { id }.take(MAX_TITLE), it.optString("sub").take(MAX_TITLE)) } }
        }
        if (opts.isEmpty()) throw SourceError("choose 至少要有一个选项（{ id, label }）")
        val sel = o.optJSONArray("selected")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
        val multi = o.optBoolean("multi")
        val fields = if (multi) opts.map { (id, l, s) -> Field(id, "check", l, s, on = id in sel) }
            else listOf(Field("choice", "choice", value = opts.firstOrNull { it.first in sel }?.first ?: opts[0].first, options = opts.map { it.first to it.second }))
        val r = ask(pid, o.optString("title"), o.optString("text"), fields, ok = o.optString("ok").ifEmpty { "确定" }.take(12)) ?: return null
        return if (multi) JSONArray(opts.map { it.first }.filter { r.optBoolean(it) }) else r.optString("choice")
    }
}
