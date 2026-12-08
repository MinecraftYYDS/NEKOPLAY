package cc.catsuki.nekoplay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * 浮窗识曲（#42）的内容：一个可拖动的小方块，点一下识别、再点停止，结果卡片在方块旁边展开。
 * 窗口位置、贴边由平台层管：[onDrag] 报手指移动的像素，[onDragEnd] 松手；[toRight] 方块在左半边、卡片往右展开。
 * 长按方块调 [onClose]。
 */
@Composable fun RecognizeBubble(
    open: () -> MicStream,
    toRight: Boolean,
    onDrag: (dx: Float, dy: Float) -> Unit,
    onDragEnd: () -> Unit,
    onClose: () -> Unit,
) {
    val p = c
    val ui = rememberListen()
    val result = ui.result
    val hits = (result as? ListenResult.Found)?.hits.orEmpty()
    // 结果卡片：有结果或者有话要说时展开，一段时间后自己收起
    var card by remember { mutableStateOf<BubbleCard?>(null) }
    LaunchedEffect(result, ui.silent) {
        card = when {
            ui.listening || result == null -> null
            hits.isNotEmpty() -> BubbleCard.Hit(hits.first())
            ui.silent -> BubbleCard.Note(tr("没录到声音：正在放的应用可能不让录"))
            result is ListenResult.Failed -> BubbleCard.Note(result.message)
            else -> BubbleCard.Note(tr("没有认出来，换一段再试"))
        }
        if (card != null) { delay(if (card is BubbleCard.Hit) 15_000 else 4_000); card = null }
    }
    val envState = ui.env.asState()

    Row(verticalAlignment = Alignment.CenterVertically) {
        val panel: @Composable () -> Unit = {
            AnimatedVisibility(card != null,
                enter = fadeIn(Motion.standard()) + expandHorizontally(Motion.standard(), expandFrom = if (toRight) Alignment.Start else Alignment.End),
                exit = fadeOut(Motion.quick()) + shrinkHorizontally(Motion.quick(), shrinkTowards = if (toRight) Alignment.Start else Alignment.End)) {
                // 退场动画期间 card 已经是 null，保留最后一张
                var last by remember { mutableStateOf<BubbleCard?>(null) }
                card?.let { last = it }
                last?.let { c0 ->
                    BubbleCardView(c0, onDismiss = { card = null }) { t ->
                        if (Plugins.ofOrNull(t.id) != null) { Engine.playList(listOf(t), 0); card = null }
                        else card = BubbleCard.Note(tr("需要「网易云音乐」插件：到 设置 → 插件 导入或打开"))
                    }
                }
            }
        }
        if (!toRight) panel()
        Box(Modifier.pointerInput(Unit) {
            detectDragGestures(onDragEnd = onDragEnd, onDragCancel = onDragEnd) { ch, d -> ch.consume(); onDrag(d.x, d.y) }
        }) {
            MicButton(ui.listening, ui.meter, ui.frame, envState, btn = 56.dp, idle = p.page, shadow = 6.dp, onLong = { ui.stop(); onClose() }) {
                // 连续识别（#44）跟识曲页的开关走
                if (ui.active) ui.stop() else { card = null; ui.start(Plat.prefs("ui").getBoolean("recogAuto", false), open) }
            }
        }
        if (toRight) panel()
    }
}

private sealed interface BubbleCard {
    data class Hit(val hit: AudioMatch.Hit) : BubbleCard
    data class Note(val text: String) : BubbleCard
}

@Composable private fun BubbleCardView(card: BubbleCard, onDismiss: () -> Unit, onPlay: (Track) -> Unit) {
    val p = c
    Row(Modifier.widthIn(max = 280.dp).shadow(6.dp).background(p.page).nbf(1.dp, p.k).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        when (card) {
            is BubbleCard.Hit -> {
                val t = card.hit.track
                Cover(t.cover, 44.dp, t.title)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f, fill = false).widthIn(min = 96.dp)) {
                    T(t.title, 14, w = 800, lines = 2, lh = 1.3f)
                    T(t.artist, 12, p.s)
                }
                Spacer(Modifier.width(8.dp))
                SquareBtn(NIcons.play, size = 36.dp, iconSize = 14.dp, filled = true) { onPlay(t) }
            }
            is BubbleCard.Note -> T(card.text, 13, p.s, lines = 3, lh = 1.4f, modifier = Modifier.widthIn(max = 200.dp).press(onClick = onDismiss))
        }
    }
}
