package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

/** 插件详情：完整介绍、展示图、能力、权限、版本信息与操作；已安装和订阅里未安装的插件都能看 */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun PluginDetailScreen(id: String) {
    val nav = LocalNav.current
    val p = c
    val scope = rememberCoroutineScope()
    val list by Plugins.list.collectAsState()
    LaunchedEffect(Unit) { if (PluginSubs.subs.isEmpty()) runCatching { PluginSubs.refresh() } }
    val inst = list.firstOrNull { it.id == id }
    val item = remember(PluginSubs.subs, id) { PluginSubs.itemOf(id) }
    LaunchedEffect(inst) { if (inst != null && Plugins.on(id) && inst.caps.isEmpty() && inst.error == null) inst.start() }
    if (inst == null && item == null) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { T(tr(if (PluginSubs.loading) "加载中…" else "找不到这个插件"), 13, p.s) }
        return
    }
    val on = inst != null && Plugins.on(id)
    val name = inst?.name ?: item!!.name
    val version = inst?.version ?: item!!.version
    val author = inst?.meta?.get("author") ?: item?.author.orEmpty()
    val desc = inst?.meta?.get("desc") ?: item?.desc.orEmpty()
    val details = inst?.details?.takeIf { it.isNotBlank() } ?: item?.details.orEmpty()
    val shots = item?.screenshots?.takeIf { it.isNotEmpty() } ?: inst?.let { PluginSubs.shotsOf(it) }.orEmpty()
    val kindKey = inst?.kind?.name?.lowercase() ?: item!!.type.lowercase()
    val isSource = inst?.isSource ?: !item!!.isFeature
    val minHost = inst?.minHost ?: item?.minHost.orEmpty()
    val perms = inst?.permissions ?: item?.permissions.orEmpty().split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    val upd = inst != null && item != null && PluginSubs.newer(item.version, inst.version)
    val tooOld = (minHost.isNotEmpty() && PluginSubs.newer(minHost, APP_VERSION)) || (inst?.apiVersion ?: item?.api ?: 1) > PluginBridge.API
    var busy by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf<String?>(null) }
    fun install() {
        val i = item ?: return
        if (busy) return
        confirmPluginNotice(nav) { installFromSub(nav, i) { busy = it } }
    }

    LazyColumn(Modifier.widthIn(max = 860.dp).fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 32.dp)) {
        item {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val badge = tr(when (kindKey) { "motion" -> "动效插件"; "page" -> "页面插件"; "feature" -> "功能插件"; else -> "音源插件" })
                    Box(Modifier.background(if (isSource) p.p else p.k).padding(horizontal = 6.dp, vertical = 2.dp)) { T(badge, 10, if (isSource) Color.White else p.tagFg, 800) }
                    Spacer(Modifier.width(8.dp)); T("v$version", 12, p.s, mono = true)
                    if (upd) { Spacer(Modifier.width(8.dp)); T("→ v${item!!.version}", 12, p.p, 700, mono = true) }
                }
                Spacer(Modifier.height(8.dp))
                T(name, Fs.HERO, w = 800, lines = 2, lh = 1.25f)
                if (author.isNotEmpty()) T("${tr("作者")} $author", 13, p.s, modifier = Modifier.padding(top = 2.dp))
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when {
                        busy -> T(tr("安装中…"), 14, p.s, modifier = Modifier.weight(1f))
                        inst == null -> PrimaryBar(if (tooOld) "需要更新 NEKOPLAY" else "安装", NIcons.plus, Modifier.weight(1f)) { if (!tooOld) install() }
                        upd -> PrimaryBar("更新到 v${item!!.version}", NIcons.download, Modifier.weight(1f)) { install() }
                        else -> T(tr(if (on) "已安装 · 已启用" else "已安装 · 已停用"), 14, if (on) p.p else p.s, 700, modifier = Modifier.weight(1f))
                    }
                    if (inst != null) { Spacer(Modifier.width(12.dp)); NSwitch(on) { v -> Plugins.set(id, v) } }
                }
                if (tooOld) T(tr("这个插件需要 NEKOPLAY $minHost 或更新版本"), 12, p.bad, modifier = Modifier.padding(top = 6.dp))
                if (inst != null && inst in PluginExtV4.legacyPlugins()) T(tr("这个插件使用旧版接口（API v1），没有声明权限，建议更新到新版或卸载"), 12, p.s, modifier = Modifier.padding(top = 6.dp))
                if (inst != null && on) FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (inst.has("render")) LinkBtn("打开设置页", 14, p.p) { nav.push(Page.PluginPage(id)) }
                    if (inst.canLogin) {
                        val acc by PluginStore.accounts.collectAsState()
                        val who = acc[id]
                        if (who == null) LinkBtn("登录", 14) { nav.push(Page.PluginLogin(id)) }
                        else LinkBtn("退出登录（$who）", 14) { confirmLogout(nav, name) { if (id == Plugins.main()?.id) Store.logout() else PluginStore.logout(id) } }
                    }
                    if (inst.has("action")) LinkBtn("执行", 14) {
                        scope.launch {
                            runCatching { Plugins.runFeatureAction(id, Engine.state.value.current) }.onSuccess { r ->
                                r?.open?.takeIf { it.isNotEmpty() }?.let { openPluginTarget(nav, it) }
                                r?.message?.let { nav.toast = it }
                            }.onFailure { nav.toast = "执行失败：${it.message}" }
                        }
                    }
                }
                inst?.error?.let { T("${tr("出错")}：$it", 12, p.bad, lines = 4, modifier = Modifier.padding(top = 10.dp)) }
                if (inst != null) OverlayFallbackNotes(inst, p)
            }
        }
        if (shots.isNotEmpty()) item {
            Column(Modifier.padding(top = 24.dp)) {
                zoom?.let { u ->
                    // 点开的大图：整宽按原比例显示，再点一下收起
                    Box(Modifier.fillMaxWidth().padding(bottom = 12.dp).nbf(1.dp, p.l2).press { zoom = null }) {
                        AsyncImage(u, null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                    }
                }
                val h = if (Screen.wide) 260.dp else 190.dp
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(shots, key = { i, u -> rowKey(i, u) }) { _, u ->
                        Box(Modifier.height(h).aspectRatio(1.6f).clipToBounds().background(p.l3).nbf(1.dp, if (zoom == u) p.p else p.l2).press { zoom = if (zoom == u) null else u }) {
                            AsyncImage(u, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        }
                    }
                }
                T(tr("点图片可放大"), 11, p.s, modifier = Modifier.padding(top = 6.dp))
            }
        }
        item {
            Column(Modifier.padding(top = 26.dp)) {
                TagRow("ABOUT", 12.dp)
                Spacer(Modifier.height(10.dp))
                T(desc.ifEmpty { tr("作者没有写介绍") }, 15, lines = 30, lh = 1.6f)
                details.split('\n').filter { it.isNotBlank() }.forEach { para ->
                    Row(Modifier.padding(top = 10.dp)) {
                        Box(Modifier.padding(top = 9.dp).size(5.dp).background(p.p)); Spacer(Modifier.width(10.dp))
                        T(para.trim(), 14, p.k, lines = 30, lh = 1.6f)
                    }
                }
            }
        }
        val caps = inst?.let { s -> CAP_NAMES.filterKeys { s.has(it) }.values.map { tr(it) } +
            PluginBridge.entriesOf(s).map { "${tr("入口")}：${it.title}" } + PluginBridge.actionsOf(s).map { "${tr("菜单")}：${it.title}" } + PluginBridge.menuHiddenOf(s).map { "${tr("隐藏菜单")}：$it" } +
            listOfNotNull(if (s.background) tr("常驻后台") else null) + hotkeyCaps(s) }.orEmpty()
        if (caps.isNotEmpty()) item {
            Column(Modifier.padding(top = 26.dp)) {
                TagRow("CAPABILITIES", 12.dp); Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    caps.forEach { cap -> Box(Modifier.nbf(1.dp, p.l2).padding(horizontal = 10.dp, vertical = 5.dp)) { T(cap, 12) } }
                }
            }
        }
        item {
            Column(Modifier.padding(top = 26.dp)) {
                TagRow("PERMISSIONS", 12.dp); Spacer(Modifier.height(10.dp))
                // 已安装：每项权限可以单独收回 / 重新授予，立即生效；未安装：只列出要什么
                var permRev by remember { mutableIntStateOf(0) }
                val shown = inst?.declared ?: perms
                if (shown.isEmpty()) T(tr("不需要额外权限"), 13, p.s)
                shown.sortedBy { PluginPerms.risk(it).ordinal }.forEach { pm ->
                    permRev
                    val perm = PluginPerms.of(pm)
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                T(perm?.label?.let { tr(it) } ?: pm, 14, w = 700)
                                if (perm?.risk == PluginPerms.Risk.HIGH) { Spacer(Modifier.width(6.dp)); T(tr("高风险"), 11, p.bad, 700) }
                            }
                            val hosts = inst?.hosts.orEmpty()
                            val extra = if (pm == "network") (if (hosts.isEmpty()) tr("（任意网站）") else "（${tr("仅")} ${hosts.joinToString("、")}）") else ""
                            T((perm?.desc?.let { tr(it) } ?: tr("本体不认识的权限，不会生效")) + extra, 12, p.s, lines = 3, lh = 1.4f)
                        }
                        when {
                            inst == null || perm == null -> {}
                            perm.risk == PluginPerms.Risk.LOW -> T(tr("自动授予"), 11, p.s)
                            else -> NSwitch(pm in inst.granted) { v ->
                                PluginPerms.set(id, pm, v); permRev++; Plugins.bump()
                                if (inst.isSource && pm == "network") { PluginStore.refresh(); Store.refreshAll() }
                                nav.toast = if (v) "已授予「${perm.label}」" else "已收回「${perm.label}」，插件用到时会被拦截"
                            }
                        }
                    }
                }
                // 配对过的服务器（net.session）：可以单独解除，已有的连接立刻断开
                val pairs = remember(permRev) { PluginSessions.paired(id).sorted() }
                if (inst != null && pairs.isNotEmpty()) {
                    T(tr("已配对的服务器"), 14, w = 700, modifier = Modifier.padding(top = 14.dp))
                    pairs.forEach { o ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            T(o, 12, p.s, mono = true, lines = 2, modifier = Modifier.weight(1f))
                            OutlineBtn("解除", 32.dp, 12, 12.dp) { PluginSessions.unpair(id, o); permRev++; nav.toast = "已解除配对" }
                        }
                    }
                }
            }
        }
        item {
            Column(Modifier.padding(top = 26.dp)) {
                TagRow("INFO", 12.dp); Spacer(Modifier.height(6.dp))
                listOfNotNull(
                    "ID" to id,
                    tr("已安装版本") to (inst?.version?.let { "v$it" } ?: tr("未安装")),
                    item?.let { tr("订阅里的最新版本") to "v${it.version}" },
                    minHost.takeIf { it.isNotEmpty() }?.let { tr("需要 NEKOPLAY") to "$it+" },
                    (inst?.apiVersion ?: item?.api)?.let { tr("插件接口") to "v$it" + if (it < PluginBridge.API) "（${tr("旧版")}）" else "" },
                    inst?.let { tr("安装来源") to originLabel(Plugins.originOf(id)) },
                    item?.let { tr("来自订阅") to it.from },
                ).forEach { (k, v) ->
                    Row(Modifier.fillMaxWidth().bottomLine().padding(vertical = 10.dp)) {
                        T(k, 13, p.s, modifier = Modifier.width(132.dp)); T(v, 13, mono = true, lines = 2, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        if (inst != null) item {
            FlowRow(Modifier.fillMaxWidth().padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinkBtn("重新加载", 13) {
                    scope.launch {
                        inst.close().join()
                        if (inst.start()) { Plugins.bump(); PluginStore.refresh().join(); Store.refreshAll(); nav.toast = "已重新加载" } else nav.toast = "加载失败：${inst.error}"
                    }
                }
                LinkBtn("删除插件", 13, p.bad) {
                    val del = SheetItem("删除", danger = true) { Plugins.delete(id); nav.toast = "已删除"; nav.back() }
                    nav.sheet = SheetSpec("删除插件「$name」？", "删除后它提供的功能都会消失；以后可以重新安装", listOf(del))
                }
            }
        }
    }
}

/** 画面插件的 layout(ctx) 进入降级时的错误（插件接口 v4 5.2）；插件更新后旧错误不再显示 */
@Composable private fun OverlayFallbackNotes(inst: JsSource, p: Pal) {
    val errs by PluginOverlayRuntime.fallbackErrors.collectAsState()
    val mine = errs.filter { (k, e) -> k.startsWith("${inst.id}:") && e.version == inst.version }
    if (mine.isEmpty()) return
    val specs = PluginExtV4.overlaysOf(inst).associateBy { it.fullKey }
    mine.forEach { (k, e) ->
        val spec = specs[k]
        T("${tr("画面已停用")}「${spec?.title ?: k.substringAfter(':')}」：${e.message}", 12, p.bad, lines = 4, modifier = Modifier.padding(top = 10.dp))
        // 没有「读取播放状态」权限的插件不会因换歌重算，提示里不提换歌
        val hint = when {
            spec?.surface == "desklyric" -> tr("桌面歌词已切回经典样式；问题解决后到「设置 → 歌词 → 桌面歌词样式」重新选择")
            inst.allowed("player.read") -> tr("浮窗暂不显示内容；关掉再打开、换歌或修改插件设置时会再试一次")
            else -> tr("浮窗暂不显示内容；关掉再打开或修改插件设置时会再试一次")
        }
        T(hint, 11, p.s, lines = 2, modifier = Modifier.padding(top = 4.dp))
    }
}

/** 插件声明的全局快捷键和注册状态（写法不对、冲突、被别的程序占用都在这里看到） */
private fun hotkeyCaps(s: JsSource): List<String> = PluginExtV4.commandsOf(s).filter { it.defaultHotkey.isNotBlank() }.map { cmd ->
    val keys = PluginHotkeys.parse(cmd.defaultHotkey)?.normalized ?: cmd.defaultHotkey
    val st = PluginHotkeys.statusOf(s, cmd)
    "${tr("快捷键")}：${cmd.title} $keys" + if (st.isEmpty()) "" else " · ${tr(st)}"
}
