package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** 设置 → 外观 → 皮肤工坊：内置皮肤切换、JSON 导入导出、以及实时边框/形状/按钮/位置/层级编辑器 */
@Composable fun SkinStudioPage() {
    val nav = LocalNav.current
    val p = c
    val copy = rememberCopy()
    val active = SkinStore.active()

    var editing by remember(active?.id) {
        mutableStateOf(
            active?.copy(builtin = false) ?: SkinPack(
                id = "custom_" + System.currentTimeMillis(),
                name = "我的皮肤",
                author = "自定义",
                palette = ThemePack(
                    id = "custom_pal", name = "我的皮肤", author = "自定义",
                    dark = p.dark, flat = Look.flat,
                    page = if (p.dark) "#1F242B" else "#D3E5EA",
                    sheet = if (p.dark) "#282E37" else "#E2EDEE",
                    bar = if (p.dark) "#1B2027" else "#CBE0E7",
                    accent = if (p.dark) "#5580F7" else "#1A4BE0",
                    ink = if (p.dark) "#E6EDF3" else "#0E1117",
                    muted = if (p.dark) "#9DA7B3" else "#46505E",
                ),
                defaultBorder = SkinBorder(SkinBorderMode.Solid, 1f, "\$ink@35"),
                defaultShape = SkinShape.uniform(8f),
                coverShape = SkinShape.uniform(10f),
            )
        )
    }

    val curBorder = editing.defaultBorder ?: SkinBorder(SkinBorderMode.None, 0f)
    val curShape = editing.defaultShape ?: SkinShape.uniform(0f)
    val curBtn = editing.buttons["default"] ?: SkinButtonStyle()
    val curPlay = editing.buttons["btn.play"] ?: SkinButtonStyle()
    val curShell = editing.shell
    val coverNode = editing.nodes["player.cover"] ?: SkinNodeStyle()
    val lyricNode = editing.nodes["player.lyrics"] ?: SkinNodeStyle()
    val previewPal = remember(editing.palette, p) { editing.palette?.toPal() ?: p }
    val pickSkinFile = Plat.impl.filePicker { bytes ->
        val raw = bytes.decodeToString()
        val sk = runCatching { SkinStore.importJson(raw) }.getOrElse { nav.toast = "皮肤文件无效：${it.message}"; return@filePicker }
        editing = sk
        nav.toast = "已导入并应用皮肤：${sk.name}"
    }
    val saveSkinFile = Plat.impl.fileSaver { loc ->
        if (loc != null) nav.toast = "已导出皮肤文件到：$loc"
    }

    fun commitLive(next: SkinPack) {
        editing = next
        SkinStore.livePreview = next
    }
    DisposableEffect(Unit) {
        onDispose { SkinStore.livePreview = null }
    }

    LazyColumn(
        Modifier.widthIn(max = 860.dp).fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column {
                Tag("SKIN STUDIO · NEKOSKIN V1"); Spacer(Modifier.height(4.dp))
                T(tr("皮肤工坊"), Fs.HERO, w = 800, lh = 1.3f)
                T(tr("自定义颜色、四边独立边框、圆角切角、按钮皮肤、壳层位置与 Z 轴层级（支持 JSON 一键分享）"), 13, p.s, lines = 2, lh = 1.45f)
                Spacer(Modifier.height(12.dp)); Rule()
            }
        }

        // ---------- 皮肤列表 ----------
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    val on = SkinStore.activeId.isEmpty()
                    Column(Modifier.width(104.dp).press { SkinStore.livePreview = null; SkinStore.select("") }
                        .background(p.sheet).border(if (on) 2.dp else 1.dp, if (on) p.p else p.l2).padding(8.dp)) {
                        Row(Modifier.fillMaxWidth().height(26.dp)) {
                            Box(Modifier.weight(1f).fillMaxHeight().background(p.page))
                            Box(Modifier.width(16.dp).fillMaxHeight().background(p.p))
                        }
                        Spacer(Modifier.height(6.dp))
                        T(if (on) "✓ 默认" else "关闭皮肤", 12, if (on) p.p else p.k, 700, lines = 1)
                    }
                }
                items(SkinStore.all, key = { it.id }) { sk ->
                    val on = SkinStore.activeId == sk.id
                    val pal = remember(sk) { sk.palette?.toPal() ?: p }
                    val cardShape = sk.defaultShape.toComposeShape()
                    Column(
                        Modifier.width(104.dp).press(onLong = {
                            if (!sk.builtin) {
                                nav.sheet = SheetSpec(sk.name, "自定义皮肤", listOf(
                                    SheetItem("复制皮肤 JSON") { copy(SkinStore.exportJson(sk), "皮肤 JSON") },
                                    SheetItem("删除皮肤", danger = true) { SkinStore.deleteCustom(sk.id); nav.toast = "已删除皮肤 ${sk.name}" },
                                ))
                            } else copy(SkinStore.exportJson(sk), "皮肤 JSON")
                        }) { SkinStore.livePreview = null; SkinStore.select(sk.id) }
                            .skinSurface(sk.defaultSurface, sk.defaultBorder, sk.defaultShape, pal, fallbackBg = pal.page)
                            .then(if (on) Modifier.border(2.dp, pal.p, cardShape) else Modifier)
                            .padding(8.dp)
                    ) {
                        Row(Modifier.fillMaxWidth().height(26.dp)) {
                            Box(Modifier.weight(1f).fillMaxHeight().background(pal.sheet))
                            Box(Modifier.width(18.dp).fillMaxHeight().background(pal.p))
                        }
                        Spacer(Modifier.height(6.dp))
                        T((if (on) "✓ " else "") + sk.name, 12, pal.k, 700, lines = 1)
                    }
                }
            }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlineBtn("导出 JSON", height = 36.dp, size = 12, pad = 10.dp) {
                    copy(SkinStore.exportCurrent(p), "皮肤 JSON")
                }
                OutlineBtn("导入 JSON", height = 36.dp, size = 12, pad = 10.dp) {
                    nav.input = InputSpec("导入皮肤 JSON", "粘贴 nekoplay-skin-v1 或 nekoplay-theme-v1 JSON") { raw ->
                        val sk = runCatching { SkinStore.importJson(raw) }.getOrElse { nav.toast = "皮肤 JSON 无效：${it.message}"; return@InputSpec }
                        editing = sk
                        nav.toast = "已导入并应用皮肤：${sk.name}"
                    }
                }
                if (saveSkinFile != null) OutlineBtn("导出文件", height = 36.dp, size = 12, pad = 10.dp) {
                    val fn = (editing.name.ifBlank { "nekoplay" }) + ".nekoskin.json"
                    saveSkinFile(fn, SkinStore.exportCurrent(p).encodeToByteArray())
                }
                if (pickSkinFile != null) OutlineBtn("导入文件", height = 36.dp, size = 12, pad = 10.dp) {
                    pickSkinFile()
                }
            }
        }

        // ---------- 1. 名称与实时预览 ----------
        item {
            Column(Modifier.fillMaxWidth().studioCard().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TagRow("LIVE PREVIEW")
                Row(
                    Modifier.fillMaxWidth()
                        .skinSurface(editing.defaultSurface, curBorder, curShape, previewPal, fallbackBg = previewPal.page)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(44.dp).skinSurface(null, editing.coverBorder ?: curBorder, editing.coverShape ?: curShape, previewPal, fallbackBg = previewPal.bar),
                        contentAlignment = Alignment.Center) {
                        NIcon(NIcons.disc, 20.dp, previewPal.p)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        T(editing.name.ifBlank { "未命名皮肤" }, 15, previewPal.k, 800)
                        T("${tr("边框")} ${tr(curBorder.mode.label)} ${curBorder.widthDp}dp · ${tr(if (curShape.isCut) "切角" else "圆角")} ${curShape.tl.roundToInt()}dp", 11, previewPal.s, mono = true)
                    }
                    val playShape = curPlay.shape ?: curBtn.shape ?: curShape
                    val playBorder = curPlay.border ?: curBtn.border
                    Box(
                        Modifier.size((curPlay.w ?: 40f).dp, (curPlay.h ?: 40f).dp)
                            .skinSurface(curPlay.surface, playBorder, playShape, previewPal, fallbackBg = previewPal.p),
                        contentAlignment = Alignment.Center,
                    ) { NIcon(NIcons.play, 16.dp, Color.White) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    T(tr("名称"), 12, p.s, modifier = Modifier.width(36.dp))
                    Box(Modifier.weight(1f).height(36.dp).nbf(1.dp, p.l2).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                        BasicTextField(editing.name, { editing = editing.copy(name = it) }, Modifier.fillMaxWidth(), singleLine = true,
                            textStyle = TextStyle(color = p.k, fontSize = 13.sp, fontFamily = Typo.family), cursorBrush = SolidColor(p.p))
                    }
                }
            }
        }

        // ---------- 2. 边框与形状 ----------
        item {
            Column(Modifier.fillMaxWidth().studioCard().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TagRow("BORDER & SHAPE")
                ChipRow(SkinBorderMode.entries.map { it.label }, SkinBorderMode.entries.indexOf(curBorder.mode)) { idx ->
                    val mode = SkinBorderMode.entries[idx]
                    val w = if (mode == SkinBorderMode.None) 0f else curBorder.widthDp.coerceAtLeast(1f)
                    commitLive(editing.copy(defaultBorder = curBorder.copy(mode = mode, widthDp = w)))
                }
                if (curBorder.mode != SkinBorderMode.None) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        T(tr("粗细"), 12, p.s, modifier = Modifier.width(42.dp))
                        Box(Modifier.weight(1f)) {
                            NSlider(curBorder.widthDp, 0.5f..4f, onDone = {}) { v ->
                                commitLive(editing.copy(defaultBorder = curBorder.copy(widthDp = (v * 2f).roundToInt() / 2f)))
                            }
                        }
                        T("${curBorder.widthDp}dp", 12, p.p, 700, mono = true, modifier = Modifier.width(44.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        T(tr("四边"), 12, p.s, modifier = Modifier.width(42.dp))
                        SideToggle("上", curBorder.top) { commitLive(editing.copy(defaultBorder = curBorder.copy(top = it))) }
                        SideToggle("右", curBorder.right) { commitLive(editing.copy(defaultBorder = curBorder.copy(right = it))) }
                        SideToggle("下", curBorder.bottom) { commitLive(editing.copy(defaultBorder = curBorder.copy(bottom = it))) }
                        SideToggle("左", curBorder.left) { commitLive(editing.copy(defaultBorder = curBorder.copy(left = it))) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    T(tr("边角"), 12, p.s, modifier = Modifier.width(42.dp))
                    ChipRow(listOf("圆角", "45°切角"), if (curShape.isCut) 1 else 0) { idx ->
                        val cut = idx == 1
                        commitLive(editing.copy(
                            defaultShape = curShape.copy(cornerStyle = if (cut) "cut" else "round"),
                            coverShape = (editing.coverShape ?: curShape).copy(cornerStyle = if (cut) "cut" else "round"),
                        ))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(tr("半径"), 12, p.s, modifier = Modifier.width(42.dp))
                    Box(Modifier.weight(1f)) {
                        NSlider(curShape.tl, 0f..24f, onDone = {}) { v ->
                            val r = v.roundToInt().toFloat()
                            commitLive(editing.copy(
                                defaultShape = SkinShape.uniform(r, curShape.isCut),
                                coverShape = SkinShape.uniform(r, curShape.isCut),
                            ))
                        }
                    }
                    T("${curShape.tl.roundToInt()}dp", 12, p.p, 700, mono = true, modifier = Modifier.width(44.dp))
                }
            }
        }

        // ---------- 3. 按钮皮肤 ----------
        item {
            Column(Modifier.fillMaxWidth().studioCard().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TagRow("BUTTON SKIN")
                val btnShapeKinds = listOf("直角" to SkinShape.uniform(0f), "圆角" to SkinShape.uniform(10f), "胶囊/圆形" to SkinShape.uniform(999f), "切角" to SkinShape("cut", 10f, 0f, 10f, 0f))
                val curBtnIdx = when {
                    curBtn.shape?.isCut == true -> 3
                    (curBtn.shape?.tl ?: 0f) >= 100f -> 2
                    (curBtn.shape?.tl ?: 0f) > 0f -> 1
                    else -> 0
                }
                ChipRow(btnShapeKinds.map { it.first }, curBtnIdx) { idx ->
                    val sh = btnShapeKinds[idx].second
                    val nextBtns = editing.buttons.toMutableMap()
                    nextBtns["default"] = curBtn.copy(shape = sh)
                    nextBtns["primary"] = (nextBtns["primary"] ?: SkinButtonStyle()).copy(shape = sh)
                    nextBtns["btn.play"] = curPlay.copy(shape = sh)
                    commitLive(editing.copy(buttons = nextBtns))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(tr("播放键"), 12, p.s, modifier = Modifier.width(48.dp))
                    Box(Modifier.weight(1f)) {
                        NSlider(curPlay.w ?: 40f, 36f..60f, onDone = {}) { v ->
                            val sz = v.roundToInt().toFloat()
                            val nextBtns = editing.buttons.toMutableMap()
                            nextBtns["btn.play"] = curPlay.copy(w = sz, h = sz)
                            commitLive(editing.copy(buttons = nextBtns))
                        }
                    }
                    T("${(curPlay.w ?: 40f).roundToInt()}dp", 12, p.p, 700, mono = true, modifier = Modifier.width(44.dp))
                }
            }
        }

        // ---------- 4. 壳层位置与节点层级 ----------
        item {
            Column(Modifier.fillMaxWidth().studioCard().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TagRow("POSITION & Z-INDEX")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    T(tr("侧栏"), 12, p.s, modifier = Modifier.width(42.dp))
                    val sideOpts = listOf("left" to "左侧", "right" to "右侧", "hidden" to "隐藏")
                    ChipRow(sideOpts.map { it.second }, sideOpts.indexOfFirst { it.first == curShell.sidebarPos }.coerceAtLeast(0)) { idx ->
                        commitLive(editing.copy(shell = curShell.copy(sidebarPos = sideOpts[idx].first)))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    T(tr("底栏"), 12, p.s, modifier = Modifier.width(42.dp))
                    val barOpts = listOf("bottom" to "贴底", "floatBottom" to "悬浮")
                    ChipRow(barOpts.map { it.second }, barOpts.indexOfFirst { it.first == curShell.miniBarPos }.coerceAtLeast(0)) { idx ->
                        val fl = barOpts[idx].first == "floatBottom"
                        commitLive(editing.copy(shell = curShell.copy(
                            miniBarPos = barOpts[idx].first,
                            miniBarMarginDp = if (fl) curShell.miniBarMarginDp.coerceAtLeast(12f) else 0f,
                            miniBarShape = if (fl) (curShell.miniBarShape ?: SkinShape.uniform(16f, curShape.isCut)) else null,
                        )))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(tr("封面层级"), 12, p.s, modifier = Modifier.width(64.dp))
                    Box(Modifier.weight(1f)) {
                        NSlider(coverNode.zIndex ?: 220f, 100f..350f, onDone = {}) { v ->
                            val nextNodes = editing.nodes.toMutableMap()
                            nextNodes["player.cover"] = coverNode.copy(zIndex = v.roundToInt().toFloat())
                            commitLive(editing.copy(nodes = nextNodes))
                        }
                    }
                    T("Z:${(coverNode.zIndex ?: 220f).roundToInt()}", 12, p.p, 700, mono = true, modifier = Modifier.width(50.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(tr("歌词层级"), 12, p.s, modifier = Modifier.width(64.dp))
                    Box(Modifier.weight(1f)) {
                        NSlider(lyricNode.zIndex ?: 200f, 100f..350f, onDone = {}) { v ->
                            val nextNodes = editing.nodes.toMutableMap()
                            nextNodes["player.lyrics"] = lyricNode.copy(zIndex = v.roundToInt().toFloat())
                            commitLive(editing.copy(nodes = nextNodes))
                        }
                    }
                    T("Z:${(lyricNode.zIndex ?: 200f).roundToInt()}", 12, p.p, 700, mono = true, modifier = Modifier.width(50.dp))
                }
            }
        }

        // ---------- 5. 可视化拖拽画布 ----------
        item { SkinDragCanvas(editing, previewPal) { commitLive(it) } }

        // ---------- 6. 图层面板（背景/前景装饰层与 Z-Index 管理） ----------
        item { SkinLayerManager(editing) { commitLive(it) } }

        // ---------- 7. 保存与应用 ----------
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryBar("保存并应用皮肤", NIcons.chevronRight, Modifier.weight(1f)) {
                    val saveId = if (editing.id.startsWith("skin_")) "custom_" + System.currentTimeMillis() else editing.id
                    val saved = editing.copy(id = saveId, name = editing.name.trim().ifEmpty { "自定义皮肤" }, builtin = false)
                    SkinStore.livePreview = null
                    SkinStore.saveCustom(saved)
                    editing = saved
                    nav.toast = "已保存并应用皮肤：${saved.name}"
                }
                OutlineBtn("复制 JSON", height = 48.dp, size = 13, pad = 14.dp) {
                    copy(SkinStore.exportJson(editing), "皮肤 JSON")
                }
            }
        }
    }
}

@Composable private fun SideToggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val p = c
    val sh = SkinStore.active()?.defaultShape.toComposeShape()
    Box(
        Modifier.press { onChange(!on) }
            .background(if (on) p.p else Color.Transparent, sh)
            .border(1.dp, if (on) p.p else p.l2, sh)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) { T(label, 12, if (on) Color.White else p.k, 700) }
}
