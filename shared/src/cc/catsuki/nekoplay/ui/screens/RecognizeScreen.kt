package cc.catsuki.nekoplay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** #34 听歌识曲：录音、边录边识别、结果列表 */
@Composable fun RecognizePage() {
    val nav = LocalNav.current
    val p = c
    val mic = Plat.impl.mic ?: return
    val (allowed, ask) = mic.permission()
    val scope = rememberCoroutineScope()
    val st by Engine.state.collectAsState()
    var job by remember { mutableStateOf<Job?>(null) }
    var seconds by remember { mutableFloatStateOf(0f) }
    val levels = remember { mutableStateListOf<Float>() }
    var result by remember { mutableStateOf<ListenResult?>(null) }
    var waitPerm by remember { mutableStateOf(false) }
    val listening = job?.isActive == true

    fun start() {
        result = null; seconds = 0f; levels.clear()
        job = scope.launch {
            val r = try { AudioListen.run(mic.open(), { s, l -> seconds = s; levels.add(l); if (levels.size > 40) levels.removeAt(0) }) }
            catch (e: SourceError) { ListenResult.Failed(e.message ?: "麦克风打不开") }
            result = r; job = null
        }
    }
    LaunchedEffect(allowed, waitPerm) { if (allowed && waitPerm) { waitPerm = false; start() } }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    val hits = (result as? ListenResult.Found)?.hits.orEmpty()
    val playable = hits.isNotEmpty() && Plugins.ofOrNull(hits.first().track.id) != null
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 28.dp)) {
        item {
            Column {
                Tag("LISTEN"); Spacer(Modifier.height(4.dp))
                T(tr("听歌识曲"), Fs.HERO, w = 800, lh = 1.3f)
                T(tr("对着正在放的歌录几秒，最多 15 秒；结果来自网易云音乐"), 13, p.s, lines = 3, lh = 1.4f)
                Spacer(Modifier.height(24.dp))
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(132.dp).press(.96f, true) {
                        when {
                            listening -> { job?.cancel(); job = null }
                            allowed -> start()
                            else -> { waitPerm = true; ask() }
                        }
                    }.background(if (listening) p.p else androidx.compose.ui.graphics.Color.Transparent).nbf(1.dp, p.k), contentAlignment = Alignment.Center) {
                        NIcon(NIcons.mic, 52.dp, if (listening) androidx.compose.ui.graphics.Color.White else p.k)
                    }
                    Spacer(Modifier.height(16.dp))
                    // 音量条：最近两秒
                    Row(Modifier.height(28.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (i in 0 until 40) {
                            val l = levels.getOrNull(i - (40 - levels.size)) ?: 0f
                            Box(Modifier.width(3.dp).height((2f + 26f * (l * 4f).coerceAtMost(1f)).dp).background(if (listening) p.p else p.k.copy(alpha = .2f)))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val msg = when {
                        listening -> tr("正在听") + " · ${two(seconds.toInt())} / 15"
                        result is ListenResult.Failed -> (result as ListenResult.Failed).message
                        result == ListenResult.NotFound -> tr("没有认出来，靠近声音或者换一段再试")
                        hits.isNotEmpty() -> tr("认出来了")
                        !allowed && waitPerm -> tr("需要麦克风权限")
                        else -> tr("点一下开始听，再点一下停止")
                    }
                    T(msg, 14, if (result is ListenResult.Failed) p.bad else p.s, lines = 3, lh = 1.4f, align = androidx.compose.ui.text.style.TextAlign.Center)
                }
                if (hits.isNotEmpty()) {
                    Spacer(Modifier.height(22.dp)); TagRow("RESULT")
                    if (!playable) T(tr("装上「网易云音乐」插件后点歌就能播放"), 12, p.s, lines = 2, lh = 1.4f, modifier = Modifier.padding(top = 8.dp))
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
        itemsIndexed(hits, key = { i, h -> rowKey(i, h.track.id) }) { i, h ->
            TrackRow(h.track, st.current?.id == h.track.id, tr("片段") + " " + mmss(h.startMs)) {
                if (playable) Engine.playList(hits.map { it.track }, i) else nav.toast = tr("需要「网易云音乐」插件：到 设置 → 插件 导入或打开")
            }
        }
    }
}

private fun mmss(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "${two((s / 60).toInt())}:${two((s % 60).toInt())}" }
