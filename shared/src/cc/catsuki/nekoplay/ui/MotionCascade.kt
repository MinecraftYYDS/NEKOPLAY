package cc.catsuki.nekoplay

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

internal class CascadeTicket {
    var x: Float = 0f
    var y: Float = 0f
    var placed: Boolean = false
    var waveOrder: Int = 0
    val placedSignal = CompletableDeferred<Unit>()
    /** < 0 表示命中默认保留显示区域或滚动直显，直接到位不播瀑布动画 */
    val delayMs = CompletableDeferred<Long>()
}

/**
 * 列表逐项瀑布错峰入场协调器（严格按屏幕视觉顺序从顶部依次展开）：
 * - 等待首次 onPlaced 落位到真实屏幕坐标后才参与排波，彻底屏蔽 LazyColumn 离屏 prefetch 抢跑；
 * - 支持动效插件配置默认保留显示区域（listKeepRatio）：保留区域内直接显示、不等加载，仅区域外边缘条目走瀑布滑入；
 * - 支持起始保留透明度（listMinAlpha）与滚动直显（listScrollInstant），向下滑动不留空白。
 */
object ListStagger {
    private val pending = ArrayList<CascadeTicket>()
    private var lastTailStartMs = 0L
    private var lastBigBatchMs = 0L

    internal fun register(t: CascadeTicket, x: Float, y: Float) {
        if (t.placed) return
        t.x = x; t.y = y; t.placed = true
        pending.add(t)
        t.placedSignal.complete(Unit)
    }

    internal fun cancel(t: CascadeTicket) {
        pending.remove(t)
        if (!t.delayMs.isCompleted) t.delayMs.complete(-1L)
    }

    internal fun flushBatch() {
        if (pending.isEmpty()) return
        val batch = ArrayList(pending)
        pending.clear()
        val step = (MotionEffects.listStaggerMs / Anim.f).toLong().coerceAtLeast(0L)
        val keepRatio = MotionEffects.listKeepRatio
        if (step <= 0L || AnimStyle.off || keepRatio >= 0.99f) {
            batch.forEach { if (!it.delayMs.isCompleted) it.delayMs.complete(if (keepRatio >= 0.99f) -1L else 0L) }
            return
        }
        val inh = OriginBus.activeInherit()
        if (inh != null) {
            batch.sortBy { t -> val dx = t.x - inh.origin.x; val dy = t.y - inh.origin.y; dx * dx + dy * dy }
        } else {
            batch.sortWith(compareBy<CascadeTicket> { kotlin.math.round(it.y / 8f) }.thenBy { it.x })
        }
        val now = System.currentTimeMillis()
        if (batch.size >= 4) lastBigBatchMs = now
        val hostH = OriginBus.hostSize.height.takeIf { it > 100f } ?: 900f
        val keepPx = hostH * keepRatio
        val isScrolling = batch.size <= 3 && (now - lastBigBatchMs > 260L)
        if (MotionEffects.listScrollInstant && isScrolling) {
            batch.forEach { if (!it.delayMs.isCompleted) it.delayMs.complete(-1L) }
            return
        }
        val minY = batch.first().y
        val maxQueueLag = (step * 4L).coerceAtMost(140L)
        val continueDown = batch.size <= 3 && minY > 400f && lastTailStartMs > now
        val baseStart = if (continueDown) minOf(lastTailStartMs + step, now + maxQueueLag) else now
        val maxSpan = step * 12L
        var tail = baseStart
        var waveIdx = 0
        batch.forEach { t ->
            if (keepPx > 1f && t.y <= keepPx) {
                if (!t.delayMs.isCompleted) t.delayMs.complete(-1L)
            } else {
                t.waveOrder = waveIdx
                val startAt = (baseStart + waveIdx * step).coerceAtMost(now + maxSpan)
                waveIdx++
                tail = startAt
                val d = (startAt - now).coerceAtLeast(0L)
                if (!t.delayMs.isCompleted) t.delayMs.complete(d)
            }
        }
        if (waveIdx > 0) lastTailStartMs = tail
    }
}

/** 外置动效插件驱动的列表逐项瀑布入场（未安装动效插件时直接返回原 Modifier，零开销；启用时严格按视觉从顶到底依次滑入） */
@Composable fun Modifier.cascadeEnter(): Modifier {
    if (AnimStyle.off || AnimStyle.pluginProfile == null) return this
    val slideDp = MotionEffects.listSlideDp; val stagger = MotionEffects.listStaggerMs
    if ((stagger <= 0 && slideDp < 1f) || MotionEffects.listKeepRatio >= 0.99f) return this
    val minAlpha = MotionEffects.listMinAlpha
    val ticket = remember { CascadeTicket() }
    val prog = remember { Animatable(0f) }
    DisposableEffect(ticket) { onDispose { ListStagger.cancel(ticket) } }
    LaunchedEffect(ticket) {
        ticket.placedSignal.await()
        withFrameMillis { }
        ListStagger.flushBatch()
        val d = ticket.delayMs.await()
        if (d < 0L) {
            prog.snapTo(1f)
            return@LaunchedEffect
        }
        if (d > 0L) delay(d)
        prog.animateTo(1f, Motion.page())
    }
    val inh = remember { OriginBus.activeInherit() }
    val vxDp = inh?.vector?.x ?: slideDp
    val vyDp = inh?.vector?.y ?: 0f
    return this.onPlaced { coords ->
        if (!ticket.placed) {
            val pos = coords.positionInRoot()
            ListStagger.register(ticket, pos.x - OriginBus.hostOrigin.x, pos.y - OriginBus.hostOrigin.y)
        }
    }.graphicsLayer {
        val p = prog.value; val inv = 1f - p
        val ord = ticket.waveOrder.coerceAtMost(8)
        val slantDp = if (inh == null && vxDp > 0f) ord * (vxDp * 0.22f).coerceIn(6f, 14f) else 0f
        val startAlpha = if (minAlpha > 0f) (minAlpha * (1f - ord * 0.085f)).coerceAtLeast(minAlpha * 0.35f) else 0f
        alpha = (startAlpha + (1f - startAlpha) * p).coerceIn(0f, 1f)
        translationX = inv * (vxDp + slantDp).dp.toPx()
        if (vyDp != 0f) translationY = inv * vyDp.dp.toPx()
        if (inh != null && inv > 0.001f) { val s = 1f - 0.04f * inv; scaleX = s; scaleY = s }
    }
}
