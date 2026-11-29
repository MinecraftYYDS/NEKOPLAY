package cc.catsuki.nekoplay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 安装 / 更新插件前的权限确认。所有界面上的安装入口都走 installFromSub / importScript，
 * 中高风险权限必须经用户确认（可以逐项取消），来源不是订阅时额外提醒。
 */
object PluginConsent {
    class Req(val info: PluginPerms.Inspect, val origin: String, val go: (approved: Set<String>, shown: Set<String>) -> Unit, val cancel: () -> Unit)
    var req by mutableStateOf<Req?>(null)
}
private val io = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** 来源说明：sub:脚本地址 / url:网址 / file / restore */
fun originLabel(origin: String): String = when {
    origin.startsWith("sub:") -> origin.removePrefix("sub:").let { u ->
        val sub = PluginSubs.subs.values.firstOrNull { s -> s.items.any { it.url == u } }?.name
        if ("acnekot/NEKOPLAY_PLUGINS" in u) tr("官方插件仓库") else "${tr("订阅")}：${sub ?: PluginNet.hostOf(u)}"
    }
    origin.startsWith("url:") -> "${tr("网址")}：${PluginNet.hostOf(origin.removePrefix("url:"))}"
    origin == "file" -> tr("本地文件")
    origin == "restore" -> tr("备份恢复")
    else -> tr("未记录（旧版本安装）")
}
private fun fromSub(origin: String) = origin.startsWith("sub:")

/** 弹确认框；订阅来源且没有新的中高风险权限时直接放行 */
fun askConsent(info: PluginPerms.Inspect, origin: String, go: (Set<String>, Set<String>) -> Unit, cancel: () -> Unit = {}) {
    if (info.need.isEmpty() && (fromSub(origin) || info.update)) { go(emptySet(), emptySet()); return }
    PluginConsent.req = PluginConsent.Req(info, origin, go, cancel)
}

/** 从订阅安装 / 更新：下载 → 校验 → 确认权限 → 安装 */
fun installFromSub(nav: Nav, i: PluginSubs.Item, busy: (Boolean) -> Unit = {}) {
    busy(true)
    io.launch {
        val text = runCatching { PluginSubs.download(i) }.getOrElse { nav.toast = "安装失败：${it.message}"; busy(false); return@launch }
        val info = runCatching { PluginPerms.inspect(text) }.getOrElse { nav.toast = "安装失败：${it.message}"; busy(false); return@launch }
        askConsent(info, "sub:${i.url}", { ok, shown ->
            io.launch {
                runCatching { PluginSubs.install(i, text, ok, shown) }.onSuccess { nav.toast = "已${if (info.update) "更新" else "安装"}「${it.name}」${it.version}"; Store.refreshAll() }
                    .onFailure { nav.toast = "安装失败：${it.message}" }
                busy(false)
            }
        }) { busy(false) }
    }
}

/** 导入单个脚本（网址 / 文件）：确认权限 → 导入 */
fun importScript(nav: Nav, text: String, origin: String, busy: (Boolean) -> Unit = {}) {
    val info = runCatching { PluginPerms.inspect(text) }.getOrElse { nav.toast = "导入失败：${it.message}"; busy(false); return }
    askConsent(info, origin, { ok, shown ->
        busy(true)
        io.launch {
            runCatching { Plugins.import(text, ok, origin, shown) }.onSuccess { nav.toast = "已导入${it.kind.label}「${it.name}」${it.version}"; Store.refreshAll() }
                .onFailure { nav.toast = "导入失败：${it.message}" }
            busy(false)
        }
    }) { busy(false) }
}

/** 全部更新：只自动更新不需要新权限的；需要新权限的留给用户逐个确认 */
suspend fun updateAllQuiet(ups: List<PluginSubs.Item>): Pair<Int, List<String>> {
    var ok = 0; val needAsk = ArrayList<String>()
    for (i in ups) runCatching {
        val text = PluginSubs.download(i)
        if (PluginPerms.inspect(text).need.isNotEmpty()) { needAsk += i.name; return@runCatching }
        PluginSubs.install(i, text, emptySet()); ok++
    }
    return ok to needAsk
}

@Composable fun PluginConsentDialog() {
    val p = c
    var last by remember { mutableStateOf<PluginConsent.Req?>(null) }
    PluginConsent.req?.let { last = it }
    val show = PluginConsent.req != null
    fun close(r: PluginConsent.Req, approved: Set<String>?) { PluginConsent.req = null; if (approved == null) r.cancel() else r.go(approved, r.info.need) }
    AnimatedVisibility(show, enter = fadeIn(Motion.standard()), exit = fadeOut(Motion.quick())) {
        Box(Modifier.fillMaxSize().background(Color(0x80000000)).pointerInput(Unit) { detectTapGestures { } })
    }
    AnimatedVisibility(show, Modifier.fillMaxSize(), enter = fadeIn(Motion.standard()), exit = fadeOut(Motion.quick())) {
        val r = last ?: return@AnimatedVisibility
        val info = r.info
        val known = info.need.filter { PluginPerms.of(it) != null }
        val unknown = info.declared.filter { PluginPerms.of(it) == null }
        var on by remember(r) { mutableStateOf(known.toSet()) }
        val readsData = info.declared.any { it in setOf("player.read", "player.control", "library.read", "lyric") }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(Modifier.padding(horizontal = 24.dp).widthIn(max = 460.dp).fillMaxWidth().heightIn(max = 620.dp).background(p.sheet).nb(1.dp, p.k).topLine()
                .pointerInput(Unit) { detectTapGestures { } }.padding(18.dp)) {
                Tag(if (info.update) "UPDATE" else "INSTALL")
                T("${tr(if (info.update) "更新" else "安装")}「${info.name}」", 18, w = 800, lines = 2, modifier = Modifier.padding(top = 8.dp))
                T("v${info.version} · ${originLabel(r.origin)}", 12, p.s, mono = true, lines = 2, modifier = Modifier.padding(top = 2.dp))
                if (!fromSub(r.origin)) T(tr("这个插件不是从订阅安装的，本体无法核对它的来源。请只安装你信任的作者的插件。"), 12, p.bad, lines = 3, lh = 1.4f, modifier = Modifier.padding(top = 10.dp))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 14.dp)) {
                    if (known.isEmpty()) T(tr("不需要额外权限（只用本地存储等低风险能力）。"), 13, p.s, lines = 2)
                    else T(tr(if (info.update) "新版本新增了这些权限，可以逐项取消：" else "插件需要这些权限，可以逐项取消："), 13, w = 700, lines = 2)
                    known.forEach { id ->
                        val perm = PluginPerms.of(id)!!
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    T(tr(perm.label), 14, w = 700)
                                    if (perm.risk == PluginPerms.Risk.HIGH) { Spacer(Modifier.width(6.dp)); T(tr("高风险"), 11, p.bad, 700) }
                                }
                                val extra = if (id == "network") (if (info.hosts.isEmpty()) tr("（任意网站）") else "（${tr("仅")} ${info.hosts.joinToString("、")}）") else ""
                                T(tr(perm.desc) + extra, 12, p.s, lines = 3, lh = 1.4f)
                            }
                            NSwitch(id in on) { v -> on = if (v) on + id else on - id }
                        }
                    }
                    if (readsData && "network" in info.declared) T(tr("这个插件既能读取你的听歌数据又能联网，可能会把数据发送到它的服务器。"), 12, p.bad, lines = 3, lh = 1.4f, modifier = Modifier.padding(top = 12.dp))
                    if (unknown.isNotEmpty()) T("${tr("本体不认识的权限（不会生效）")}：${unknown.joinToString()}", 12, p.s, lines = 3, modifier = Modifier.padding(top = 10.dp))
                    if (info.update) T(tr("其余权限沿用你之前的设置；装好后也可以在插件详情页随时收回。"), 12, p.s, lines = 2, modifier = Modifier.padding(top = 12.dp))
                    else T(tr("装好后可以在插件详情页随时收回某项权限。"), 12, p.s, lines = 2, modifier = Modifier.padding(top = 12.dp))
                }
                Spacer(Modifier.height(16.dp))
                Row {
                    Box(Modifier.weight(1f)) { OutlineBtn("取消", 44.dp) { close(r, null) } }
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f).press(.96f) { close(r, on) }.height(44.dp).background(p.p), contentAlignment = Alignment.Center) {
                        T(tr(if (info.update) "允许并更新" else "允许并安装"), 15, Color.White, 700)
                    }
                }
            }
        }
    }
}
