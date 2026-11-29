package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

private data class CanvasNodeDef(val id: String, val label: String, val baseX: Float, val baseY: Float, val w: Float, val h: Float, val defZ: Float)

private val PLAYER_CANVAS_NODES = listOf(
    CanvasNodeDef("player.cover", "封面", 18f, 18f, 92f, 92f, 220f),
    CanvasNodeDef("player.title", "歌名/歌手", 18f, 118f, 110f, 34f, 230f),
    CanvasNodeDef("player.controls", "播控条", 18f, 160f, 118f, 36f, 240f),
    CanvasNodeDef("player.lyrics", "歌词区", 150f, 18f, 146f, 178f, 200f),
)

/** 所见即所得播放页拖拽画布：直接拖曳封面/歌名/播控/歌词调整偏移，点选后可精调缩放、旋转、透明度与 Z-Index */
@Composable internal fun SkinDragCanvas(
    editing: SkinPack,
    previewPal: Pal,
    onUpdate: (SkinPack) -> Unit,
) {
    val p = c
    var selectedId by remember { mutableStateOf("player.cover") }
    val curEditing by rememberUpdatedState(editing)
    val curOnUpdate by rememberUpdatedState(onUpdate)
    val dens = LocalDensity.current

    val selDef = PLAYER_CANVAS_NODES.firstOrNull { it.id == selectedId } ?: PLAYER_CANVAS_NODES.first()
    val selNode = editing.nodes[selDef.id] ?: SkinNodeStyle(zIndex = selDef.defZ)

    fun updateNode(id: String, transform: (SkinNodeStyle) -> SkinNodeStyle) {
        val cur = curEditing
        val defZ = PLAYER_CANVAS_NODES.firstOrNull { it.id == id }?.defZ ?: 200f
        val old = cur.nodes[id] ?: SkinNodeStyle(zIndex = defZ)
        val nextMap = cur.nodes.toMutableMap()
        nextMap[id] = transform(old)
        curOnUpdate(cur.copy(nodes = nextMap))
    }

    Column(Modifier.fillMaxWidth().studioCard().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { TagRow("VISUAL CANVAS · 拖拽定位") }
            LinkBtn("重置全部位置", 11) { onUpdate(editing.copy(nodes = emptyMap())) }
        }
        T(tr("按住画布里的方块直接拖动即可调整播放页对应组件的偏移位置，点选可微调层级与变换"), 11, p.s, lines = 2, lh = 1.4f)

        // 交互式迷你画布（1:1 映射节点偏移与层级）
        Box(
            Modifier.fillMaxWidth().height(216.dp).clipToBounds()
                .background(previewPal.page)
                .border(1.dp, previewPal.k.copy(alpha = 0.25f))
        ) {
            PLAYER_CANVAS_NODES.forEach { def ->
                val node = editing.nodes[def.id] ?: SkinNodeStyle(zIndex = def.defZ)
                val ox = (node.x as? SkinDim.DpVal)?.dp ?: 0f
                val oy = (node.y as? SkinDim.DpVal)?.dp ?: 0f
                val z = node.zIndex ?: def.defZ
                val isSel = selectedId == def.id
                val shape = node.shape ?: if (def.id == "player.cover") editing.coverShape ?: editing.defaultShape else editing.defaultShape
                val border = node.border ?: if (def.id == "player.cover") editing.coverBorder ?: editing.defaultBorder else editing.defaultBorder
                Box(
                    Modifier
                        .zIndex(z)
                        .offset(x = (def.baseX + ox * 0.45f).dp, y = (def.baseY + oy * 0.45f).dp)
                        .size(def.w.dp, def.h.dp)
                        .graphicsLayer {
                            scaleX = node.scale
                            scaleY = node.scale
                            rotationZ = node.rotation
                            alpha = if (node.visible) node.alpha else 0.2f
                        }
                        .skinSurface(node.surface, border, shape, previewPal, fallbackBg = previewPal.sheet.copy(alpha = 0.85f))
                        .border(if (isSel) 2.dp else 0.dp, if (isSel) previewPal.p else Color.Transparent)
                        .pointerInput(def.id) {
                            detectDragGestures(
                                onDragStart = { selectedId = def.id },
                            ) { ch, drag ->
                                ch.consume()
                                val dxDp = drag.x / dens.density / 0.45f
                                val dyDp = drag.y / dens.density / 0.45f
                                updateNode(def.id) { n ->
                                    val nx = (((n.x as? SkinDim.DpVal)?.dp ?: 0f) + dxDp).coerceIn(-240f, 240f)
                                    val ny = (((n.y as? SkinDim.DpVal)?.dp ?: 0f) + dyDp).coerceIn(-240f, 240f)
                                    n.copy(x = SkinDim.DpVal(nx.roundToInt().toFloat()), y = SkinDim.DpVal(ny.roundToInt().toFloat()))
                                }
                            }
                        }
                        .press { selectedId = def.id },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        T(def.label, 11, if (isSel) previewPal.p else previewPal.k, 800)
                        T("Z:${z.roundToInt()} (${ox.roundToInt()},${oy.roundToInt()})", 9, previewPal.s, mono = true)
                    }
                }
            }
        }

        // 选中节点的精调面板
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            T("${tr("已选")}：${selDef.label}", 13, p.p, 800, modifier = Modifier.weight(1f))
            LinkBtn(if (selNode.visible) "显示中" else "已隐藏", 11) { updateNode(selDef.id) { it.copy(visible = !it.visible) } }
            LinkBtn("重置", 11) {
                val m = editing.nodes.toMutableMap(); m.remove(selDef.id); onUpdate(editing.copy(nodes = m))
            }
        }
        NodeSlider("层级 Z", selNode.zIndex ?: selDef.defZ, 0f..399f, "Z:${(selNode.zIndex ?: selDef.defZ).roundToInt()}") { v ->
            updateNode(selDef.id) { it.copy(zIndex = v.roundToInt().toFloat()) }
        }
        NodeSlider("缩放", selNode.scale, 0.5f..1.6f, "%.2f×".format(selNode.scale)) { v ->
            updateNode(selDef.id) { it.copy(scale = (v * 20f).roundToInt() / 20f) }
        }
        NodeSlider("旋转", selNode.rotation, -30f..30f, "${selNode.rotation.roundToInt()}°") { v ->
            updateNode(selDef.id) { it.copy(rotation = v.roundToInt().toFloat()) }
        }
        NodeSlider("透明度", selNode.alpha, 0.1f..1f, "${(selNode.alpha * 100f).roundToInt()}%") { v ->
            updateNode(selDef.id) { it.copy(alpha = (v * 20f).roundToInt() / 20f) }
        }
    }
}

/** 皮肤工坊里的分组卡片：跟随当前（或正在预览的）皮肤的边框与形状 */
@Composable internal fun Modifier.studioCard(): Modifier {
    val sk = SkinStore.active()
    return skinSurface(null, sk?.defaultBorder ?: SkinBorder(SkinBorderMode.Solid, 1f, "\$ink@20"), sk?.defaultShape, c, fallbackBg = c.sheet)
}

@Composable private fun NodeSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, text: String, onChange: (Float) -> Unit) {
    val p = c
    Row(verticalAlignment = Alignment.CenterVertically) {
        T(label, 12, p.s, modifier = Modifier.width(52.dp))
        Box(Modifier.weight(1f)) { NSlider(value, range, onDone = {}, onChange = onChange) }
        T(text, 11, p.p, 700, mono = true, modifier = Modifier.width(52.dp))
    }
}

/** 图层面板：增删与排序自定义装饰层（矩形框 / 动态模板文字 / 图片贴纸），控制 Z-Index、作用域与显隐 */
@Composable internal fun SkinLayerManager(
    editing: SkinPack,
    onUpdate: (SkinPack) -> Unit,
) {
    val nav = LocalNav.current
    val p = c
    val pickSticker = Plat.impl.imagePicker { bytes ->
        val path = SkinStore.saveAsset(editing.id, bytes)
        val next = SkinLayer(
            id = "img_" + System.currentTimeMillis(),
            page = "player", type = "image",
            anchor = SkinAnchor.BottomEnd, x = SkinDim.DpVal(-18f), y = SkinDim.DpVal(-18f),
            w = SkinDim.DpVal(84f), h = SkinDim.DpVal(84f),
            zIndex = 345f, hitTest = false, alpha = 0.85f,
            shape = editing.defaultShape, asset = path,
        )
        onUpdate(editing.copy(layers = editing.layers + next))
        nav.toast = "已添加图片贴纸图层"
    }

    val sorted = remember(editing.layers) { editing.layers.sortedByDescending { it.zIndex } }

    Column(Modifier.fillMaxWidth().studioCard().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TagRow("LAYERS · 图层面板 (${editing.layers.size})")
        T(tr("支持背景层(0~99)、内容层(100~299)、前景层(300~399)；系统弹窗固定在 500+ 不会被遮挡"), 11, p.s, lines = 2, lh = 1.4f)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlineBtn("＋ 边框相框", height = 34.dp, size = 12, pad = 10.dp) {
                val next = SkinLayer(
                    id = "rect_" + System.currentTimeMillis(),
                    page = "global", type = "rect",
                    anchor = SkinAnchor.Center, w = SkinDim.Pct(0.98f), h = SkinDim.Pct(0.98f),
                    zIndex = 360f, hitTest = false,
                    border = editing.defaultBorder ?: SkinBorder(SkinBorderMode.Solid, 1.5f, "\$accent@40"),
                    shape = editing.defaultShape,
                )
                onUpdate(editing.copy(layers = editing.layers + next))
            }
            OutlineBtn("＋ 动态角标", height = 34.dp, size = 12, pad = 10.dp) {
                val next = SkinLayer(
                    id = "txt_" + System.currentTimeMillis(),
                    page = "player", type = "text",
                    anchor = SkinAnchor.TopEnd, x = SkinDim.DpVal(-18f), y = SkinDim.DpVal(14f),
                    zIndex = 350f, hitTest = false,
                    text = "{{audio.format}} · {{audio.kbps}}",
                    textSize = 11f, textColor = "\$accent@75",
                )
                onUpdate(editing.copy(layers = editing.layers + next))
            }
            OutlineBtn("＋ 图片贴纸", height = 34.dp, size = 12, pad = 10.dp) { pickSticker() }
        }

        if (sorted.isEmpty()) {
            T(tr("暂无自定义装饰图层，可点击上方按钮添加边框、角标或图片贴纸"), 12, p.s)
        } else {
            sorted.forEach { layer ->
                fun patchLayer(fn: (SkinLayer) -> SkinLayer) {
                    onUpdate(editing.copy(layers = editing.layers.map { if (it.id == layer.id) fn(it) else it }))
                }
                Row(
                    Modifier.fillMaxWidth().background(p.page.copy(alpha = 0.55f)).nbf(1.dp, p.l2).padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        val kindName = when (layer.type) { "text" -> "文字"; "image" -> "贴纸"; else -> "矩形框" }
                        T("$kindName · ${layer.id.take(16)}", 12, if (layer.visible) p.k else p.s, 700)
                        T("${if (layer.page == "global") "全局" else "播放页"} · Z:${layer.zIndex.roundToInt()} · 锚点:${layer.anchor.key}", 10, p.s, mono = true)
                    }
                    LinkBtn(if (layer.page == "global") "全局" else "播放", 11) {
                        patchLayer { it.copy(page = if (it.page == "global") "player" else "global") }
                    }
                    LinkBtn("Z+", 11) { patchLayer { it.copy(zIndex = (it.zIndex + 20f).coerceAtMost(399f)) } }
                    LinkBtn("Z-", 11) { patchLayer { it.copy(zIndex = (it.zIndex - 20f).coerceAtLeast(0f)) } }
                    LinkBtn(if (layer.visible) "显" else "隐", 11) { patchLayer { it.copy(visible = !it.visible) } }
                    LinkBtn("删", 11, p.bad) { onUpdate(editing.copy(layers = editing.layers.filterNot { it.id == layer.id })) }
                }
            }
        }
    }
}
