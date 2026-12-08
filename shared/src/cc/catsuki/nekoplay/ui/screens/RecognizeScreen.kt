package cc.catsuki.nekoplay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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

/** #34 听歌识曲：录音、边录边识别、结果。#40 动效：录音包络、声波、识别节点、结果卡片 */
@Composable fun RecognizePage() = RecognizePageWith(rememberListen())

/** 识曲页本体；[ui] 由外面给，测试可以换成假的识曲 */
@Composable internal fun RecognizePageWith(ui: ListenUi) {
    val nav = LocalNav.current
    val p = c
    val mic = Plat.impl.mic ?: return
    val dev = Plat.impl.deviceAudio
    val float = Plat.impl.floatRecognize
    val micPerm = mic.permission()
    val devPerm = dev?.permission()
    val floatToggle = float?.toggler()
    val floatOn by (float?.showing ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
    val st by Engine.state.collectAsState()
    val prefs = remember { Plat.prefs("ui") }
    // 声音来源（#42）：0 麦克风，1 本机正在放的声音
    var src by remember { mutableIntStateOf(if (dev != null) prefs.getInt("recogSrc", 0).coerceIn(0, 1) else 0) }
    // #44：连续识别、打开就开始听
    var auto by remember { mutableStateOf(prefs.getBoolean("recogAuto", false)) }
    var autoStart by remember { mutableStateOf(prefs.getBoolean("recogAutoStart", false)) }
    val device = src == 1 && dev != null
    val (allowed, ask) = if (device) devPerm!! else micPerm
    var waitPerm by remember { mutableStateOf(false) }
    val result = ui.result
    val history by RecognizeHistory.list.collectAsState()
    LaunchedEffect(Unit) { RecognizeHistory.load() }

    fun start() = ui.start(auto) { if (device) dev!!.open() else mic.open() }
    fun begin() = if (allowed) start() else { waitPerm = true; ask() }
    LaunchedEffect(allowed, waitPerm) { if (allowed && waitPerm) { waitPerm = false; start() } }
    // 打开就开始听；从桌面快捷方式进来也直接开始
    val openReq by RecognizeBus.openSeq.collectAsState()
    LaunchedEffect(openReq) {
        val fromShortcut = openReq > RecognizeBus.handled
        RecognizeBus.handled = openReq
        if ((fromShortcut || autoStart) && !ui.active) begin()
    }
    // 离开识曲页：浮窗没开的话收回录制授权
    DisposableEffect(Unit) { onDispose { dev?.release() } }

    val envState = ui.env.asState()
    val sec by remember { derivedStateOf { ui.frame.longValue; ui.meter.seconds.toInt() } }
    // 连续识别在等下一首：倒计时
    var waitLeft by remember { mutableIntStateOf(0) }
    LaunchedEffect(ui.waitUntil) {
        while (ui.waitUntil > 0L) { waitLeft = ((ui.waitUntil - System.currentTimeMillis() + 999) / 1000).toInt().coerceAtLeast(0); kotlinx.coroutines.delay(250) }
        waitLeft = 0
    }

    val hits = (result as? ListenResult.Found)?.hits.orEmpty()
    // 新一次识别开始时，上次的结果卡片淡出，内容留到淡出结束
    var lastHits by remember { mutableStateOf(emptyList<AudioMatch.Hit>()) }
    var lastRecAt by remember { mutableLongStateOf(0L) }
    if (hits.isNotEmpty() && hits != lastHits) { lastHits = hits; lastRecAt = ui.resultRecAt }
    val pluginOk = Plugins.ofOrNull(lastHits.firstOrNull()?.track?.id ?: "1") != null
    val playable = lastHits.isNotEmpty() && pluginOk
    val needPlugin = { nav.toast = tr("需要「网易云音乐」插件：到 设置 → 插件 导入或打开") }
    fun play(i: Int) { if (playable) Engine.playList(lastHits.map { it.track }, i) else needPlugin() }
    fun playHistory(e: RecognizeHistory.Entry) {
        if (Plugins.ofOrNull(e.track.id) == null) needPlugin()
        else history.map { it.track }.distinctBy { it.id }.let { l -> Engine.playList(l, l.indexOfFirst { it.id == e.track.id }.coerceAtLeast(0)) }
    }
    val groups = remember(history) { historyGroups(history) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 28.dp)) {
        item {
            Column {
                Tag("LISTEN"); Spacer(Modifier.height(4.dp))
                T(tr("听歌识曲"), Fs.HERO, w = 800, lh = 1.3f)
                T(tr("对着正在放的歌录几秒，最多 15 秒；结果来自网易云音乐"), 13, p.s, lines = 3, lh = 1.4f)
                if (dev != null) {
                    Spacer(Modifier.height(16.dp))
                    ChipRow(listOf("麦克风", "本机声音"), src) { i ->
                        ui.stop(); ui.clear(); waitPerm = false; src = i
                        prefs.edit().putInt("recogSrc", i).apply()
                    }
                }
                Spacer(Modifier.height(8.dp))
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    MicButton(ui.listening, ui.meter, ui.frame, envState) {
                        when {
                            ui.active -> ui.stop()
                            else -> begin()
                        }
                    }
                    ListenWave(ui.meter, ui.frame, envState, Modifier.fillMaxWidth().height(36.dp))
                    Spacer(Modifier.height(12.dp))
                    StatusLine(ui.listening, sec, result, hits.isNotEmpty(), !allowed && waitPerm, ui.silent, device, if (ui.active && !ui.listening) waitLeft else -1)
                    Spacer(Modifier.height(18.dp))
                    CheckpointTrack(ui.meter, ui.frame, envState, Modifier.fillMaxWidth())
                }
                AnimatedVisibility(hits.isNotEmpty(), enter = fadeIn(Motion.page()) + slideInVertically(Motion.page()) { it / 5 } + scaleIn(Motion.page(), initialScale = .97f),
                    exit = fadeOut(Motion.quick()) + slideOutVertically(Motion.quick()) { -it / 10 }) {
                    Column {
                        Spacer(Modifier.height(24.dp)); TagRow("RESULT"); Spacer(Modifier.height(12.dp))
                        lastHits.firstOrNull()?.let { h ->
                            HitCard(h, st.current?.id == h.track.id) { play(0) }
                            LiveLyric(h.track, h.startMs, lastRecAt, Modifier.padding(top = 14.dp))
                            Spacer(Modifier.height(12.dp))
                            HitActions(h.track, playable, needPlugin)
                        }
                        if (!playable) T(tr("装上「网易云音乐」插件后点歌就能播放"), 12, p.s, lines = 2, lh = 1.4f, modifier = Modifier.padding(top = 10.dp))
                        if (lastHits.size > 1) { Spacer(Modifier.height(22.dp)); TagRow(tr("其他可能")); Spacer(Modifier.height(6.dp)) }
                        // 候选只有几条，和卡片一起进出
                        lastHits.drop(1).forEachIndexed { i, h ->
                            key(h.track.id) { TrackRow(h.track, st.current?.id == h.track.id, tr("片段") + " " + mmss(h.startMs)) { play(i + 1) } }
                        }
                    }
                }
                // 结果紧跟在按钮下面，开关放在结果后面
                Spacer(Modifier.height(24.dp))
                SwitchRow("连续识别", "认出一首记一首，接着听下一首；再点一下按钮停止", auto) {
                    auto = it; prefs.edit().putBoolean("recogAuto", it).apply()
                    if (ui.active) start()
                }
                SwitchRow("打开就开始听", "进入听歌识曲时直接开始，不用再点按钮", autoStart) { autoStart = it; prefs.edit().putBoolean("recogAutoStart", it).apply() }
                if (floatToggle != null) SwitchRow("浮窗识曲", "在别的应用上层放一个小方块，点一下识别正在放的歌；长按关闭", floatOn) { floatToggle(it) }
            }
        }
        // 识曲记录（#44）
        if (history.isNotEmpty()) item(key = "histHead") {
            Column {
                Spacer(Modifier.height(28.dp))
                TagRow(tr("识曲记录")) { LinkBtn("清空", 13) { nav.sheet = SheetSpec(tr("清空识曲记录？"), null, listOf(SheetItem(tr("清空"), danger = true) { RecognizeHistory.clear() })) } }
            }
        }
        groups.forEach { (day, es) ->
            item(key = "d:$day") { Box(Modifier.padding(top = 14.dp, bottom = 2.dp)) { Tag(trKnown(day)) } }
            es.forEach { e ->
                item(key = "h:${e.at}:${e.track.id}") {
                    TrackRow(e.track, st.current?.id == e.track.id, Store.timeLabel(e.at), onLong = { historyActions(nav, e, Plugins.ofOrNull(e.track.id) != null) }) { playHistory(e) }
                }
            }
        }
    }
}

private enum class Status { Idle, Listening, Waiting, NoPerm, Found, NotFound, Silent, Failed }

/** 状态文字：换状态时上下淡入淡出；录音中秒数原地刷新、不做过渡 */
@Composable private fun StatusLine(listening: Boolean, sec: Int, result: ListenResult?, found: Boolean, noPerm: Boolean, silent: Boolean, device: Boolean, waitLeft: Int) {
    val p = c
    val kind = when {
        listening -> Status.Listening
        waitLeft >= 0 -> Status.Waiting
        result is ListenResult.Failed -> Status.Failed
        silent -> Status.Silent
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
            Status.Waiting -> tr("连续识别：过一会儿再听") + " · ${mmss(waitLeft * 1000L)}"
            Status.Failed -> (result as? ListenResult.Failed)?.message.orEmpty()
            Status.NotFound -> if (device) tr("没有认出来，换一段再试") else tr("没有认出来，靠近声音或者换一段再试")
            Status.Silent -> tr("没录到声音：正在放的应用可能不让录，换成麦克风试试")
            Status.Found -> tr("认出来了")
            Status.NoPerm -> if (device) tr("需要录音权限和系统的录制确认") else tr("需要麦克风权限")
            Status.Idle -> if (device) tr("先在别的应用里放歌，再点一下开始") else tr("点一下开始听，再点一下停止")
        }
        T(msg, 14, if (k == Status.Failed || k == Status.Silent) p.bad else if (k == Status.Listening) p.k else p.s, w = if (k == Status.Listening) 600 else 400,
            mono = k == Status.Listening || k == Status.Waiting, lines = 3, lh = 1.4f, align = TextAlign.Center, modifier = Modifier.fillMaxWidth())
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
