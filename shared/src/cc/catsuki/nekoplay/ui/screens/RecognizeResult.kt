package cc.catsuki.nekoplay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/*
 * 识曲结果（#44）：卡片下面的同步歌词、喜欢 / 加入歌单 / 更多，以及识曲记录列表。
 */

/**
 * 按识别出的位置推算歌现在放到哪，显示当前这句和下一句（像 Shazam 的实时歌词）。
 * 没装能取歌词的插件、没有歌词、或者歌已经放完时不占位置。
 */
@Composable internal fun LiveLyric(t: Track, startMs: Long, recAt: Long, modifier: Modifier = Modifier) {
    val p = c
    var lines by remember(t.id) { mutableStateOf<List<LyricLine>>(emptyList()) }
    LaunchedEffect(t.id) { lines = runCatching { liveLyricSource(t.id) }.getOrDefault(emptyList()).filter { it.text.isNotBlank() } }
    var idx by remember(t.id, recAt) { mutableIntStateOf(-1) }
    LaunchedEffect(lines, startMs, recAt) {
        if (lines.isEmpty() || recAt <= 0L) return@LaunchedEffect
        while (true) {
            val pos = RecognizeClock.songPos(startMs, recAt, System.currentTimeMillis())
            idx = liveLine(lines, pos, t.durationMs)
            if (idx == LIVE_DONE) break
            delay(120)
        }
    }
    val i = idx
    if (lines.isEmpty() || i < 0) return
    AnimatedContent(i, modifier.fillMaxWidth(), transitionSpec = {
        val ms = Motion.crossfadeMs
        (fadeIn(tween(ms)) + slideInVertically(tween(ms, easing = AnimStyle.activeEasing)) { it / 2 }) togetherWith
            (fadeOut(tween((ms * .6f).toInt())) + slideOutVertically(tween(ms, easing = AnimStyle.activeEasing)) { -it / 2 })
    }, label = "liveLyric") { k ->
        Column {
            val cur = lines.getOrNull(k)
            if (cur != null) {
                T(cur.text, 15, p.k, w = 700, lines = 2, lh = 1.4f)
                cur.tr?.takeIf { it.isNotBlank() }?.let { T(it, 12, p.s, lines = 2, lh = 1.4f) }
            }
            lines.getOrNull(k + 1)?.let { T(it.text, 13, p.s, lines = 1, lh = 1.5f, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}

/** 同步歌词从哪取；测试换成固定的 */
internal var liveLyricSource: suspend (String) -> List<LyricLine> = { LyricCache.get(it) }

/** 放完了 */
internal const val LIVE_DONE = -2

/** [pos] 时该显示哪一句：还没到第一句是 -1，超过时长是 [LIVE_DONE] */
internal fun liveLine(lines: List<LyricLine>, pos: Long, durationMs: Long): Int = when {
    lines.isEmpty() -> -1
    durationMs > 0 && pos > durationMs -> LIVE_DONE
    pos < lines.first().t -> -1
    else -> Lrc.indexAt(lines, pos)
}

/** 结果卡片下面的一排操作：喜欢、加入歌单、更多；没装网易云音乐插件时点了提示去装 */
@Composable internal fun HitActions(t: Track, playable: Boolean, onNeedPlugin: () -> Unit) {
    val nav = LocalNav.current
    val liked by Store.likedIds.collectAsState()
    val on = t.id in liked
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SquareBtn(if (on) NIcons.heart else NIcons.heartLine, size = 40.dp, iconSize = 16.dp) {
            if (!playable) onNeedPlugin() else { Store.toggleLike(t) { nav.toast = it }; nav.toast = tr(if (on) "已取消喜欢" else "已加入「我喜欢」") }
        }
        SquareBtn(NIcons.plus, size = 40.dp, iconSize = 16.dp) { if (!playable) onNeedPlugin() else addToPlaylist(nav, t) }
        SquareBtn(NIcons.more, size = 40.dp, iconSize = 16.dp) { if (!playable) onNeedPlugin() else trackActions(nav, t) }
    }
}

/** 识曲记录的一行被长按：曲目菜单，末尾加「从识曲记录删除」 */
internal fun historyActions(nav: Nav, e: RecognizeHistory.Entry, playable: Boolean) {
    if (playable) trackActions(nav, e.track)
    val del = SheetItem(tr("从识曲记录删除"), danger = true) { RecognizeHistory.remove(e) }
    nav.sheet = nav.sheet?.takeIf { playable }?.let { it.copy(items = it.items + del) } ?: SheetSpec(e.track.title, e.track.artist, listOf(del))
}

/** 识曲记录按天分组：（这一天的标题, 这一天的记录） */
internal fun historyGroups(l: List<RecognizeHistory.Entry>, now: Long = System.currentTimeMillis()): List<Pair<String, List<RecognizeHistory.Entry>>> =
    l.groupBy { Store.dayKey(it.at) }.map { (day, es) -> Store.dayLabel(day, now) to es }
