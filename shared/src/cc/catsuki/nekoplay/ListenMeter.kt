package cc.catsuki.nekoplay

import kotlin.math.ln

/**
 * 识曲页（#40）的录音读数：录音线程写，界面每帧读，不触发重组。
 * 音量是一个环形缓冲，[level] 的 ago = 0 是最新一格；[phase] 把两格之间的时间折成 0..1，声波据此平滑滚动。
 */
internal class ListenMeter(val size: Int = 96) {
    /** 录音每一格的时长（AudioListen 每次读 1/20 秒） */
    val tickMs = 50L
    private val ring = FloatArray(size)
    private val attempts = IntArray(AudioMatch.ATTEMPTS.size) { -1 }
    @Volatile var ticks = 0; private set
    @Volatile var seconds = 0f; private set
    /** 这次录到的最大音量；内录时一直是 0 说明正在放的应用不让录（#42） */
    @Volatile var loudest = 0f; private set

    // 以下只在界面线程用
    private var seenTicks = -1
    private var seenAt = 0L

    fun reset() {
        ring.fill(0f); attempts.fill(-1); seconds = 0f; loudest = 0f; ticks = 0; seenTicks = -1
    }

    /** AudioListen 的 onTick */
    fun tick(sec: Float, level: Float) {
        val v = if (level.isNaN()) 0f else level.coerceIn(0f, 1f)
        ring[ticks % size] = v; seconds = sec; loudest = maxOf(loudest, v); ticks++
    }

    /** AudioListen 的 onAttempt */
    fun attempt(n: Int, s: AttemptState) { if (n in 1..attempts.size) attempts[n - 1] = s.ordinal }

    /** 第 [i] 个识别节点（0 起）的进展；还没发出是 null */
    fun attemptState(i: Int): AttemptState? = attempts.getOrNull(i)?.takeIf { it >= 0 }?.let { AttemptState.entries[it] }

    /** ago 格之前的音量（0..1）；还没录到的是 0 */
    fun level(ago: Int): Float {
        val t = ticks
        if (ago < 0 || ago >= t || ago >= size) return 0f
        return ring[(t - 1 - ago) % size]
    }

    /**
     * 声波显示高度（0..1）：整体大小跟最近 2 秒的峰值走（对数刻度，小声也看得见），
     * 每格相对峰值再加一点对比，音乐这种响度平稳的声音也有起伏。
     */
    fun shaped(ago: Int): Float {
        val lv = level(ago); if (lv <= 0f) return 0f
        var peak = 0f
        for (k in ago until minOf(ago + PEAK_TICKS, ticks, size)) peak = maxOf(peak, level(k))
        // 窗口从 ago 起算，peak >= lv > 0，不用设下限（下限会让极小声的最响一格画不满）
        val rel = (lv / peak).coerceIn(0f, 1f)
        return shape(peak) * rel * rel
    }

    /** 最新一格到现在过了多久，折成 0..1；[nowMs] 用帧时间 */
    fun phase(nowMs: Long): Float {
        val t = ticks
        if (t != seenTicks) { seenTicks = t; seenAt = nowMs }
        return ((nowMs - seenAt).toFloat() / tickMs).coerceIn(0f, 1f)
    }

    /** 已录秒数，两格之间按 [phase] 补上，进度条不一顿一顿 */
    fun smoothSeconds(nowMs: Long): Float =
        if (ticks == 0) 0f else (seconds + phase(nowMs) * tickMs / 1000f).coerceAtMost(AudioMatch.ATTEMPTS.last().toFloat())

    /** 录了至少 1 秒、全程几乎没声音 */
    val silent: Boolean get() = seconds >= 1f && loudest < SILENT

    companion object {
        /** 低于这个音量算没声音（16 位采样的 1~2 个量化级） */
        const val SILENT = 1e-4f
        private val LOG_MAX = ln(41f)
        /** 峰值看最近这么多格（2 秒） */
        const val PEAK_TICKS = 40
        fun shape(level: Float): Float = (ln(1f + level.coerceIn(0f, 1f) * 40f) / LOG_MAX).coerceIn(0f, 1f)
    }
}
