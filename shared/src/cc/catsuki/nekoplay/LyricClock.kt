package cc.catsuki.nekoplay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import kotlinx.coroutines.delay

/**
 * 逐字歌词用的单调播放时钟。
 *
 * 引擎进度是采样值：桌面端 mpv 每 200ms 轮询一次，Engine 再每 50~250ms 转发一次，拿到手时已经旧了 0~450ms。
 * 以前用「帧时间外推」直接和这个旧值比，差超过 120ms 就跳回旧值，结果高亮每隔几百毫秒往回退一截再重扫（#5）。
 *
 * 这里改成按「新采样到达的那一帧」外推出预计位置，显示值只调整走速去追它：
 * 走速限制在 0~2 倍，所以小误差永远不会让高亮倒退；误差超过 [snapMs]（拖动进度、卡顿恢复）才直接跳过去。
 * 引擎停住（缓冲）时最多外推 [maxExtrapolateMs]，避免一路跑到前面去。
 */
class LyricClock(private val snapMs: Long = 600, private val maxExtrapolateMs: Long = 500) {
    private var shown = 0L
    private var lastFrame = 0L
    private var sample = 0L
    private var sampleAt = 0L
    private var started = false

    fun tick(frameMs: Long, engineMs: Long): Long {
        if (!started || engineMs != sample) { sample = engineMs; sampleAt = frameMs }
        val predicted = sample + (frameMs - sampleAt).coerceIn(0L, maxExtrapolateMs)
        if (!started) {
            started = true; shown = sample; lastFrame = frameMs
            return shown
        }
        val dt = (frameMs - lastFrame).coerceAtLeast(0L)
        lastFrame = frameMs
        val err = predicted - (shown + dt)
        if (kotlin.math.abs(err) > snapMs) {
            shown = predicted
            return shown
        }
        var next = shown + dt + (err / 8).coerceIn(-dt, dt)
        // 引擎卡住时外推已经到头：停在原地等，不再往前跑
        if (frameMs - sampleAt >= maxExtrapolateMs) next = minOf(next, maxOf(shown, predicted))
        shown = next
        return shown
    }
}

/**
 * 歌词时间（已加偏移）：播放中每帧用 [LyricClock] 平滑推进，暂停时跟随拖动；换歌、播放 / 暂停、改偏移时重新校准。
 * 只在 derivedStateOf / 绘制阶段读它，扫色期间不会逐帧重组。[smooth] 为 false 时直接用引擎采样（不需要逐帧走的界面）。
 */
@Composable fun rememberLyricNow(trackId: String?, playing: Boolean, offset: Long, smooth: Boolean = true): LongState {
    if (smooth) DisposableEffect(Unit) { Engine.fastPos++; onDispose { Engine.fastPos-- } }
    val now = remember(trackId) { mutableLongStateOf(Engine.position.value + offset) }
    LaunchedEffect(trackId, playing, offset, smooth) {
        now.longValue = Engine.position.value + offset
        if (!playing || !smooth) Engine.position.collect { raw -> now.longValue = raw + offset } else runLyricClock(now, offset)
    }
    return now
}

/** 播放中每帧把 [now] 推进到平滑后的歌词时间；协程被取消（换行、暂停、改偏移）时结束 */
suspend fun runLyricClock(now: MutableLongState, offset: Long, lowMem: Boolean = false): Nothing {
    val clock = LyricClock()
    while (true) {
        withFrameMillis { f -> now.longValue = clock.tick(f, Engine.position.value + offset) }
        if (lowMem) delay(32)
    }
}
