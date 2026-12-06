package cc.catsuki.nekoplay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.math.abs

/**
 * 浮窗节点树状态流契约（见 docs/plugin-api-v4.md 5.8）：
 * - tree == null && !fallback：首次计算中，渲染器画空；
 * - fallback == true：连续 3 次超时/不合法或脚本抛异常，窗口宿主回落经典样式。
 */
data class OverlayTreeState(
    val tree: JSONObject? = null,
    val fallback: Boolean = false,
    val rev: Long = 0L,
)

/**
 * Plugin API v4 动态浮窗运行时（纯数据与调度层，不依赖界面）：
 * 负责 layout(ctx) 后台调用、ctx 组装、7 种重算触发与尺寸防抖、50ms 超时保帧、
 * 节点树上限校验（<=200 节点 / 深度 <=8 / 单 text <=500 字）以及连续 3 次失败降级。
 */
object PluginOverlayRuntime {
    const val MAX_NODES = 200
    const val MAX_DEPTH = 8
    const val MAX_TEXT_LEN = 500
    const val MAX_CONSECUTIVE_FAILURES = 3
    const val SIZE_THRESHOLD_DP = 4
    const val SIZE_DEBOUNCE_MS = 40L
    @Volatile var timeoutMs: Long = 50L

    data class ThemeInfo(val dark: Boolean = true, val accent: String = "#5580F7")

    data class Snapshot(
        val widthDp: Int = 860,
        val heightDp: Int = 170,
        val playing: Boolean = false,
        val track: Track? = null,
        val lines: List<LyricLine> = emptyList(),
        val index: Int = -1,
        val posMs: Long = 0L,
        val theme: ThemeInfo = ThemeInfo(),
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val sessions = HashMap<String, OverlaySession>()

    /** 进入降级时的错误（5.2）：会话释放后仍保留，插件详情页按「插件版本一致」显示；同一浮窗再次算出合法节点树时清掉 */
    data class FallbackError(val version: String, val message: String)
    private val _fallbackErrors = MutableStateFlow<Map<String, FallbackError>>(emptyMap())
    val fallbackErrors: StateFlow<Map<String, FallbackError>> = _fallbackErrors.asStateFlow()

    private fun recordFallback(spec: PluginExtV4.OverlaySpec, msg: String) {
        val v = Plugins.get(spec.pid)?.version.orEmpty()
        _fallbackErrors.value = _fallbackErrors.value + (spec.fullKey to FallbackError(v, msg))
    }

    private fun clearFallback(key: String) {
        if (key in _fallbackErrors.value) _fallbackErrors.value = _fallbackErrors.value - key
    }

    /** 校验节点树是否满足 5.2 护栏 3：节点数 <= 200、嵌套深度 <= 8、单 text <= 500 字；合法返回 null */
    fun validateTree(root: JSONObject?): String? {
        if (root == null) return "节点树为空"
        val type = root.optString("type").trim()
        if (type.isEmpty()) return "根节点缺少 type"
        var count = 0
        fun walk(node: JSONObject, depth: Int): String? {
            if (depth > MAX_DEPTH) return "节点嵌套深度超过上限 $MAX_DEPTH"
            count++
            if (count > MAX_NODES) return "节点总数超过上限 $MAX_NODES"
            val textVal = node.opt("text")
            if (textVal is String && textVal.length > MAX_TEXT_LEN) {
                return "单个 text 长度超过上限 $MAX_TEXT_LEN"
            }
            val children = node.optJSONArray("children")
            if (children != null) {
                for (i in 0 until children.length()) {
                    val child = children.optJSONObject(i) ?: continue
                    walk(child, depth + 1)?.let { return it }
                }
            }
            return null
        }
        return walk(root, 1)
    }

    /** 按 5.2 规范组装完整 ctx 对象 */
    fun buildCtx(spec: PluginExtV4.OverlaySpec, reason: String, input: Snapshot): JSONObject {
        // 歌曲、歌词、进度和播放状态要有「读取播放状态」权限才交给脚本，和事件、歌词管道同一规则
        val snap = if (canReadPlayer(spec.pid)) input
            else input.copy(track = null, lines = emptyList(), index = -1, posMs = 0L, playing = false)
        val lines = snap.lines
        val idx = if (lines.isEmpty()) -1 else snap.index.coerceIn(-1, lines.lastIndex)
        fun lineObj(i: Int): Any {
            val ln = lines.getOrNull(i) ?: return JSONObject.NULL
            val endT = lines.getOrNull(i + 1)?.t ?: snap.track?.durationMs?.takeIf { it > ln.t } ?: (ln.t + 4000L)
            return JSONObject()
                .put("text", ln.text)
                .put("tr", ln.tr.orEmpty())
                .put("roma", "")
                .put("t", ln.t)
                .put("endT", endT)
                .put("hasWords", !ln.words.isNullOrEmpty())
        }
        val trackObj: Any = snap.track?.let { t ->
            JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("album", t.album)
        } ?: JSONObject.NULL
        val hasTr = lines.any { !it.tr.isNullOrBlank() }
        val instrumental = PluginView.isIdle(lines, idx, snap.posMs)
        val fallbackText = snap.track?.let { t ->
            if (t.artist.isNotBlank()) "${t.title} - ${t.artist}" else t.title
        }.orEmpty().ifEmpty { "NEKOPLAY" }
        val settingsObj = PluginExtV4.settingValues(spec.pid)
        return JSONObject()
            .put("reason", reason)
            .put("w", snap.widthDp)
            .put("h", snap.heightDp)
            .put("platform", Plat.impl.name)
            .put("lang", I18n.active)
            .put("theme", JSONObject().put("dark", snap.theme.dark).put("accent", snap.theme.accent))
            .put("playing", snap.playing)
            .put("track", trackObj)
            .put("index", idx)
            .put("total", lines.size)
            .put("line", lineObj(idx))
            .put("prev", lineObj(idx - 1))
            .put("next", lineObj(idx + 1))
            .put("hasTranslation", hasTr)
            .put("instrumental", instrumental)
            .put("settings", settingsObj)
            .put("fallback", fallbackText)
    }

    /** 这些时机只和播放数据有关：没有「读取播放状态」权限时 ctx 不含这些数据，不重算，也不让插件借此知道时机 */
    private val PLAYER_REASONS = setOf("line", "track", "play")
    private fun canReadPlayer(pid: String) = Plugins.get(pid)?.allowed("player.read") == true

    /** 获取或创建指定浮窗的运行会话 */
    fun session(spec: PluginExtV4.OverlaySpec): OverlaySession = synchronized(sessions) {
        sessions.getOrPut(spec.fullKey) { OverlaySession(spec, scope) }.also { it.updateSpec(spec) }
    }

    /** 释放并移除已关闭或已卸载浮窗的会话 */
    fun release(fullKey: String) = synchronized(sessions) { sessions.remove(fullKey) }?.close()

    /** 清空全部会话（测试用） */
    internal fun clearAll() = synchronized(sessions) {
        sessions.values.forEach { it.close() }
        sessions.clear()
        _fallbackErrors.value = emptyMap()
    }

    /** 单个浮窗的动态布局调度器与护栏状态机 */
    class OverlaySession(
        @Volatile var spec: PluginExtV4.OverlaySpec,
        private val parentScope: CoroutineScope,
    ) {
        private val _state = MutableStateFlow(
            if (spec.dynamicLayout) OverlayTreeState(tree = null, fallback = false, rev = 0L)
            else OverlayTreeState(tree = spec.layout, fallback = false, rev = 1L)
        )
        val state: StateFlow<OverlayTreeState> = _state.asStateFlow()

        @Volatile var lastError: String? = null; private set
        private var failures = 0
        private var lastSizeW = -1
        private var lastSizeH = -1
        private var revSeq = if (spec.dynamicLayout) 0L else 1L
        private var evalJob: Job? = null
        private var sizeJob: Job? = null
        /** 首次显示时各时机同一帧一起触发、互相取消；第一次算出结果之前一律按 init 报给脚本 */
        @Volatile private var initPending = true

        internal fun updateSpec(next: PluginExtV4.OverlaySpec) {
            val changed = spec.dynamicLayout != next.dynamicLayout || spec.layout.toString() != next.layout.toString()
            spec = next
            if (!next.dynamicLayout && changed) {
                failures = 0; lastError = null
                _state.value = OverlayTreeState(tree = next.layout, fallback = false, rev = ++revSeq)
            }
        }

        /** 触发一次非尺寸原因的重算（init / line / track / settings / play / theme） */
        fun trigger(reason: String, snap: Snapshot) {
            if (!spec.dynamicLayout) return
            if (reason in PLAYER_REASONS && !canReadPlayer(spec.pid)) return
            if (_state.value.fallback) {
                // 5.2 护栏 2：降级后仅在换歌或改设置时重试一次
                if (reason != "track" && reason != "settings") return
            }
            if (lastSizeW < 0) { lastSizeW = snap.widthDp; lastSizeH = snap.heightDp }
            scheduleEval(reason, snap)
        }

        /** 窗口尺寸变化：>= 4dp 才触发，40ms 防抖合并 */
        fun triggerResize(snap: Snapshot) {
            if (!spec.dynamicLayout) return
            if (_state.value.fallback) return
            if (lastSizeW >= 0 && abs(snap.widthDp - lastSizeW) < SIZE_THRESHOLD_DP && abs(snap.heightDp - lastSizeH) < SIZE_THRESHOLD_DP) {
                return
            }
            sizeJob?.cancel()
            sizeJob = parentScope.launch {
                delay(SIZE_DEBOUNCE_MS)
                lastSizeW = snap.widthDp
                lastSizeH = snap.heightDp
                scheduleEval("size", snap)
            }
        }

        private fun scheduleEval(reason: String, snap: Snapshot) {
            evalJob?.cancel()
            val r = if (initPending) "init" else reason
            evalJob = parentScope.launch { evaluate(r, snap) }
        }

        /** 供单元测试直接同步验证一次求值 */
        internal suspend fun evaluate(reason: String, snap: Snapshot) {
            val curSpec = spec
            if (!curSpec.dynamicLayout) return
            val src = Plugins.get(curSpec.pid)
            if (src == null || !Plugins.on(curSpec.pid)) {
                // 停用 / 卸载不是插件出错，不记到详情页（重新启用后不该看到过时的错误）
                markFallback("插件未启用或已卸载", record = false)
                return
            }
            val ctxJson = buildCtx(curSpec, reason, snap).toString()
            val rawResult = try {
                withTimeoutOrNull(timeoutMs) { src.call("__overlayLayout", curSpec.id, ctxJson) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 脚本抛异常：立即进入降级
                markFallback("layout(ctx) 执行异常：${e.message ?: e}")
                return
            }
            currentCoroutineContext().ensureActive()
            initPending = false
            if (rawResult == null) {
                recordSoftFailure("layout(ctx) 超时或返回空（>${timeoutMs}ms）")
                return
            }
            val tree = when (rawResult) {
                is JSONObject -> rawResult
                is String -> runCatching { JSONObject(rawResult) }.getOrNull()
                else -> null
            }
            val err = validateTree(tree)
            if (err != null) {
                recordSoftFailure("layout(ctx) 返回不合法：$err")
                return
            }
            failures = 0
            lastError = null
            clearFallback(curSpec.fullKey)
            _state.value = OverlayTreeState(tree = tree, fallback = false, rev = ++revSeq)
        }

        private fun recordSoftFailure(msg: String) {
            failures++
            lastError = msg
            if (failures >= MAX_CONSECUTIVE_FAILURES) {
                markFallback(msg)
            }
            // < 3 次：保留上一棵有效节点树，不更新 _state
        }

        private fun markFallback(msg: String, record: Boolean = true) {
            failures = MAX_CONSECUTIVE_FAILURES
            lastError = msg
            if (record) recordFallback(spec, msg)
            _state.value = OverlayTreeState(tree = null, fallback = true, rev = ++revSeq)
        }

        fun close() {
            evalJob?.cancel()
            sizeJob?.cancel()
        }
    }
}
