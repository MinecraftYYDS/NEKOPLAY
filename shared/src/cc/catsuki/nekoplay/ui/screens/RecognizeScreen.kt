package cc.catsuki.nekoplay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** #34 听歌识曲：录音、边录边识别、结果。#40 动效：录音包络、声波、识别节点、结果卡片 */
@Composable fun RecognizePage() {
    val nav = LocalNav.current
    val p = c
    val mic = Plat.impl.mic ?: return
    val (allowed, ask) = mic.permission()
    val scope = rememberCoroutineScope()
    val st by Engine.state.collectAsState()
    val meter = remember { ListenMeter() }
    var job by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<ListenResult?>(null) }
    var waitPerm by remember { mutableStateOf(false) }
    val listening = job != null

    fun start() {
        result = null; meter.reset()
        job = scope.launch {
            val r = try { AudioListen.run(mic.open(), meter::tick, meter::attempt) }
            catch (e: SourceError) { ListenResult.Failed(e.message ?: "麦克风打不开") }
            result = r; job = null
        }
    }
    LaunchedEffect(allowed, waitPerm) { if (allowed && waitPerm) { waitPerm = false; start() } }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    // 录音包络和帧时钟：录音时、以及停下后包络落回 0 之前，每帧推进
    val env = remember { Animatable(0f) }
    val frame = remember { mutableLongStateOf(0L) }
    LaunchedEffect(listening) { env.animateTo(if (listening) 1f else 0f, Motion.page()) }
    LaunchedEffect(listening) { while (listening || env.value > 0.001f) withFrameMillis { frame.longValue = it } }
    val envState = env.asState()
    val sec by remember { derivedStateOf { frame.longValue; meter.seconds.toInt() } }

    val hits = (result as? ListenResult.Found)?.hits.orEmpty()
    // 新一次识别开始时，上次的结果卡片淡出，内容留到淡出结束
    var lastHits by remember { mutableStateOf(emptyList<AudioMatch.Hit>()) }
    if (hits.isNotEmpty() && hits != lastHits) lastHits = hits
    val playable = lastHits.isNotEmpty() && Plugins.ofOrNull(lastHits.first().track.id) != null
    fun play(i: Int) { if (playable) Engine.playList(lastHits.map { it.track }, i) else nav.toast = tr("需要「网易云音乐」插件：到 设置 → 插件 导入或打开") }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 28.dp)) {
        item {
            Column {
                Tag("LISTEN"); Spacer(Modifier.height(4.dp))
                T(tr("听歌识曲"), Fs.HERO, w = 800, lh = 1.3f)
                T(tr("对着正在放的歌录几秒，最多 15 秒；结果来自网易云音乐"), 13, p.s, lines = 3, lh = 1.4f)
                Spacer(Modifier.height(8.dp))
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    MicButton(listening, meter, frame, envState) {
                        when {
                            listening -> { job?.cancel(); job = null }
                            allowed -> start()
                            else -> { waitPerm = true; ask() }
                        }
                    }
                    ListenWave(meter, frame, envState, Modifier.fillMaxWidth().height(36.dp))
                    Spacer(Modifier.height(12.dp))
                    StatusLine(listening, sec, result, hits.isNotEmpty(), !allowed && waitPerm)
                    Spacer(Modifier.height(18.dp))
                    CheckpointTrack(meter, frame, envState, Modifier.fillMaxWidth())
                }
                AnimatedVisibility(hits.isNotEmpty(), enter = fadeIn(Motion.page()) + slideInVertically(Motion.page()) { it / 5 } + scaleIn(Motion.page(), initialScale = .97f),
                    exit = fadeOut(Motion.quick()) + slideOutVertically(Motion.quick()) { -it / 10 }) {
                    Column {
                        Spacer(Modifier.height(24.dp)); TagRow("RESULT"); Spacer(Modifier.height(12.dp))
                        lastHits.firstOrNull()?.let { HitCard(it, st.current?.id == it.track.id) { play(0) } }
                        if (!playable) T(tr("装上「网易云音乐」插件后点歌就能播放"), 12, p.s, lines = 2, lh = 1.4f, modifier = Modifier.padding(top = 10.dp))
                        if (lastHits.size > 1) { Spacer(Modifier.height(22.dp)); TagRow(tr("其他可能")); Spacer(Modifier.height(6.dp)) }
                        // 候选只有几条，和卡片一起进出
                        lastHits.drop(1).forEachIndexed { i, h ->
                            key(h.track.id) { TrackRow(h.track, st.current?.id == h.track.id, tr("片段") + " " + mmss(h.startMs)) { play(i + 1) } }
                        }
                    }
                }
            }
        }
    }
}

private enum class Status { Idle, Listening, NoPerm, Found, NotFound, Failed }

/** 状态文字：换状态时上下淡入淡出；录音中秒数原地刷新、不做过渡 */
@Composable private fun StatusLine(listening: Boolean, sec: Int, result: ListenResult?, found: Boolean, noPerm: Boolean) {
    val p = c
    val kind = when {
        listening -> Status.Listening
        result is ListenResult.Failed -> Status.Failed
        result == ListenResult.NotFound -> Status.NotFound
        found -> Status.Found
        noPerm -> Status.NoPerm
        else -> Status.Idle
    }
    AnimatedContent(kind, Modifier.fillMaxWidth(), transitionSpec = {
        val ms = Motion.crossfadeMs
        (fadeIn(tween(ms, easing = AnimStyle.activeEasing)) + slideInVertically(tween(ms, easing = AnimStyle.activeEasing)) { it / 3 }) togetherWith
            (fadeOut(tween((ms * .6f).toInt())) + slideOutVertically(tween((ms * .7f).toInt(), easing = AnimStyle.activeEasing)) { -it / 3 })
    }, label = "listenStatus") { k ->
        val msg = when (k) {
            Status.Listening -> tr("正在听") + " · ${mmss(sec * 1000L)}"
            Status.Failed -> (result as? ListenResult.Failed)?.message.orEmpty()
            Status.NotFound -> tr("没有认出来，靠近声音或者换一段再试")
            Status.Found -> tr("认出来了")
            Status.NoPerm -> tr("需要麦克风权限")
            Status.Idle -> tr("点一下开始听，再点一下停止")
        }
        T(msg, 14, if (k == Status.Failed) p.bad else if (k == Status.Listening) p.k else p.s, w = if (k == Status.Listening) 600 else 400,
            mono = k == Status.Listening, lines = 3, lh = 1.4f, align = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

/** 第一条结果：封面、歌名、歌手、专辑、片段位置，右边播放 */
@Composable private fun HitCard(h: AudioMatch.Hit, current: Boolean, onPlay: () -> Unit) {
    val p = c; val t = h.track
    Row(Modifier.fillMaxWidth().nbf(1.dp, p.k).press(.98f, onClick = onPlay).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(t.cover, 84.dp, t.title)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            T(t.title, 19, if (current) p.p else p.k, w = 800, lines = 2, lh = 1.3f)
            T(t.artist, 13, p.s, modifier = Modifier.padding(top = 2.dp))
            if (t.album.isNotEmpty()) T(t.album, 12, p.s)
            Box(Modifier.padding(top = 8.dp).background(p.tagBg).padding(horizontal = 7.dp, vertical = 1.dp)) {
                T(tr("片段") + " " + mmss(h.startMs), 11, p.tagFg, 700, mono = true, lh = 1.6f)
            }
        }
        Spacer(Modifier.width(10.dp))
        SquareBtn(NIcons.play, filled = true, onClick = onPlay)
    }
}

private fun mmss(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "${two((s / 60).toInt())}:${two((s % 60).toInt())}" }
