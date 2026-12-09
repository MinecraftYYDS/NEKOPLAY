package cc.catsuki.nekoplay

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 插件底座接口（#55）：播放快照、跨设备曲目、播放接力、事件订阅。
 * 和 v3 / v4 一样只增不减，插件用 nk.host.has() 探测；宿主函数挂在 __nk5 上，JS 包装在 [prelude] 里。
 */
object PluginBase {
    val FEATURES = listOf("player.snapshot", "events.player", "player.resolveTrack", "player.handoff", "player.mode", "events.on")

    private val main = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    private fun need(s: JsSource, vararg perms: String) {
        if (perms.none { s.allowed(it) }) throw SourceError("插件「${s.name}」没有 ${perms.first()} 权限（未声明或已被收回）")
    }
    private fun obj(raw: Any?): JSONObject = (raw as? String)?.takeIf { it.isNotEmpty() && it != "null" }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    internal fun install(s: JsSource, q: QuickJs) {
        q.define("__nk5") {
            function("listen") { args -> s.addCap(args[0] as String); null }
            function("player") { args ->
                val op = args[0] as String
                val a = args.getOrNull(1) as? String
                when (op) {
                    "snapshot" -> { need(s, "player.read", "player.control"); PlayerSnapshot.json(obj(a).optBoolean("queue", true)).toString() }
                    "refOf" -> { need(s, "player.read", "player.control"); TrackRefs.refOf(PluginBridge.trackFrom(s, obj(a)))?.toString() ?: "null" }
                    "setMode" -> {
                        need(s, "player.control")
                        val m = PlayerSnapshot.modeOf(a?.let { org.json.JSONArray("[$it]").optString(0) }.orEmpty()) ?: throw SourceError("播放模式只能是 loop_all / loop_one / shuffle")
                        main.launch { Engine.setMode(m) }; null
                    }
                    else -> throw SourceError("不支持的播放操作：$op")
                }
            }
            function("async") { args ->
                val rid = (args[0] as Number).toLong()
                val op = args[1] as String
                val o = obj(args.getOrNull(2))
                when (op) {
                    "resolve" -> need(s, "player.read", "player.control")
                    "prepare", "release", "start" -> need(s, "player.control")
                    else -> throw SourceError("不支持的操作：$op")
                }
                s.asyncStart(rid) {
                    when (op) {
                        "resolve" -> TrackRefs.resolve(o)
                        "prepare" -> Handoff.prepare(s, o)
                        "release" -> Handoff.release()
                        else -> Handoff.start(o)
                    }.toString()
                }
                null
            }
        }
    }

    /** JS 部分：在 v3 prelude 之后注入 */
    val prelude = """
        (() => {
          // 事件订阅：nk.on('onPlayerChange', fn)；和在注册对象里导出同名函数等价，可以挂多个
          const L = {};
          nk.on = (ev, fn) => { ev = String(ev); if (typeof fn !== 'function') return () => {};
            (L[ev] = L[ev] || []).push(fn); __nk5.listen(ev); return () => nk.off(ev, fn); };
          nk.off = (ev, fn) => { const a = L[String(ev)]; if (!a) return; const i = a.indexOf(fn); if (i >= 0) a.splice(i, 1); };
          const caps0 = globalThis.__caps;
          globalThis.__caps = () => JSON.stringify(Array.from(new Set(JSON.parse(caps0()).concat(Object.keys(L).filter(k => L[k].length)))));
          const invoke0 = globalThis.__invoke;
          globalThis.__invoke = async (fn, args) => {
            const ls = L[fn];
            if (!ls || !ls.length) return invoke0(fn, args);
            const s = globalThis.source || {};
            const out = typeof s[fn] === 'function' ? await invoke0(fn, args) : null;
            const a = JSON.parse(args);
            for (const f of ls.slice()) { try { await f(...a); } catch (e) { nk.log('nk.on', fn, String(e && e.message || e)); } }
            return out;
          };
          const A = (op, o) => __later(id => __nk5.async(id, op, JSON.stringify(o == null ? {} : o))).then(JSON.parse);
          const P = (op, a) => { const r = __nk5.player(op, a == null ? null : JSON.stringify(a)); return r == null ? null : JSON.parse(r); };
          // 播放快照（#55）：{ rev, queueRev, at, playing, loading, ready, index, mode, position, duration, track, queueSize, queue }
          nk.player.snapshot = (o) => P('snapshot', o || {});
          nk.player.setMode = (m) => P('setMode', String(m));
          // 跨设备曲目引用：refOf(曲目) → 引用；resolveTrack(引用) → { ok, track, verified } 或 { ok:false, reason, message }
          nk.player.refOf = (t) => P('refOf', t || {});
          nk.player.resolveTrack = (ref) => A('resolve', ref);
          // 播放接力：prepare 准备好但不出声，release 暂停并返回最终进度，start 从指定进度开始
          nk.player.handoff = { prepare: (o) => A('prepare', o), release: () => A('release', {}), start: (o) => A('start', o) };
        })();
    """.trimIndent()
}
