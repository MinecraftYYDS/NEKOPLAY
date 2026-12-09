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
    val FEATURES = listOf("player.snapshot", "events.player", "player.resolveTrack", "player.handoff", "player.mode", "events.on",
        "ui.confirm", "ui.prompt", "ui.choose", "net.session", "net.pair")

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
            function("session") { args ->
                if (s.isolated) throw SourceError("独立会话回调不支持插件配对或长连接")
                val op = args[0] as String
                when (op) {
                    "open" -> PluginSessions.open(s, obj(args.getOrNull(1)))
                    "send" -> PluginSessions.get(s.id, (args[1] as Number).toLong())?.send(args[2] as String) ?: false
                    "close" -> { PluginSessions.get(s.id, (args[1] as Number).toLong())?.close((args.getOrNull(2) as? Number)?.toInt() ?: 1000, args.getOrNull(3) as? String ?: ""); null }
                    "take" -> PluginSessions.get(s.id, (args[1] as Number).toLong())?.take()?.toString() ?: PluginSessions.takeOrphan(s.id, (args[1] as Number).toLong())
                    "paired" -> org.json.JSONArray(PluginSessions.paired(s.id).sorted()).toString()
                    "unpair" -> { PluginSessions.unpair(s.id, args.getOrNull(1) as? String); null }
                    else -> throw SourceError("不支持的长连接操作：$op")
                }
            }
            function("async") { args ->
                if (s.isolated) throw SourceError("独立会话回调不支持播放器和界面请求")
                val rid = (args[0] as Number).toLong()
                val op = args[1] as String
                val o = obj(args.getOrNull(2))
                when (op) {
                    "resolve" -> need(s, "player.read", "player.control")
                    "prepare", "release", "start" -> need(s, "player.control")
                    "confirm", "prompt", "choose" -> {}
                    "pair" -> {}
                    else -> throw SourceError("不支持的操作：$op")
                }
                s.asyncStart(rid) {
                    when (op) {
                        "resolve" -> TrackRefs.resolve(o)
                        "prepare" -> Handoff.prepare(s, o)
                        "release" -> Handoff.release()
                        "confirm" -> HostAsk.confirm(s.id, o)
                        "prompt" -> HostAsk.prompt(s.id, o)?.let { org.json.JSONObject.quote(it) } ?: "null"
                        "choose" -> HostAsk.choose(s.id, o)?.let { if (it is String) org.json.JSONObject.quote(it) else it.toString() } ?: "null"
                        "pair" -> PluginSessions.pair(s, o.optString("url"))
                        else -> Handoff.start(o)
                    }.let { if (it is String) it else it.toString() }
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
          // 本体弹窗：标题上写明插件名；取消返回 false / null
          nk.ui = nk.ui || {};
          nk.ui.confirm = (title, text, o) => A('confirm', Object.assign({}, o, { title, text }));
          nk.ui.prompt = (title, o) => A('prompt', Object.assign({}, o, { title }));
          nk.ui.choose = (title, items, o) => A('choose', Object.assign({}, o, { title,
            items: (items || []).map(i => typeof i === 'object' && i ? i : { id: String(i), label: String(i) }) }));
          // 长连接（net.session）：只能连 nk.net.pair 配对过的服务器；断线自动重连，切后台会挂起
          const S = {};
          globalThis.__sessEvt = (sid) => {
            const w = S[sid]; const evs = JSON.parse(__nk5.session('take', sid) || '[]');
            for (const e of evs) {
              if (!w) break;
              try {
                if (e.type === 'state') { w.state = e.state; if (e.state === 'closed') delete S[sid]; w.onState && w.onState(e.state); }
                else if (e.type === 'open') { w.protocol = e.protocol; w.onOpen && w.onOpen(); }
                else if (e.type === 'message') w.onMessage && w.onMessage(e.data, !!e.binary);
                else if (e.type === 'close') w.onClose && w.onClose({ code: e.code, reason: e.reason, willRetry: e.willRetry });
              } catch (err) { nk.log('nk.net.session', String(err && err.message || err)); }
            }
          };
          nk.net = {
            pair: (url) => A('pair', { url: String(url) }),
            paired: () => JSON.parse(__nk5.session('paired')),
            unpair: (url) => { __nk5.session('unpair', url == null ? null : String(url)); },
            session: (url, o) => {
              const sid = __nk5.session('open', JSON.stringify(Object.assign({}, o, { url: String(url) })));
              const w = { id: sid, state: 'connecting', protocol: null, onOpen: null, onMessage: null, onClose: null, onState: null,
                send: (t) => __nk5.session('send', sid, typeof t === 'string' ? t : JSON.stringify(t)),
                close: (code, reason) => { __nk5.session('close', sid, code || 1000, reason || ''); w.state = 'closed'; delete S[sid]; } };
              S[sid] = w; return w;
            },
          };
        })();
    """.trimIndent()
}
