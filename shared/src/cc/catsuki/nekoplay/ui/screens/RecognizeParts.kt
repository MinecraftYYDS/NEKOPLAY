package cc.catsuki.nekoplay

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/*
 * 听歌识曲页（#40）的三个动件。都只在绘制阶段读 [frame] 和 [ListenMeter]，录音时每帧重画、不重组。
 * [env] 是录音的包络：开始时 0→1、停止时 1→0，声波、扩散框、描边都乘上它，起落是连贯的。
 */

/** 麦克风按钮：底色过渡，录音时外圈两道随音量起伏的扩散框，外框按已录秒数描一圈 */
@Composable internal fun MicButton(
    listening: Boolean, meter: ListenMeter, frame: State<Long>, env: State<Float>, btn: Dp = 132.dp,
    /** 不录音时的底色；浮窗盖在别的应用上，要实色 */
    idle: Color = Color.Transparent, shadow: Dp = 0.dp,
    onLong: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val p = c
    val fill by animateColorAsState(if (listening) p.p else idle, Motion.standard(), label = "micFill")
    val ink by animateColorAsState(if (listening) Color.White else p.k, Motion.standard(), label = "micInk")
    val total = AudioMatch.ATTEMPTS.last().toFloat()
    // 外圈留给扩散框
    Box(Modifier.size(btn * 1.5f).drawBehind {
        val e = env.value; if (e <= 0.001f || AnimStyle.off) return@drawBehind
        val now = frame.value
        val side = btn.toPx(); val lv = meter.shaped(0)
        for (k in 0..1) {
            val t = ((now % 1800L) / 1800f + k * .5f) % 1f
            val grow = side * (1f + (.2f + .14f * lv) * t)
            val a = (1f - t) * (1f - t) * .5f * e
            drawRect(p.p.copy(alpha = a), Offset((this.size.width - grow) / 2, (this.size.height - grow) / 2), Size(grow, grow), style = Stroke(1.5.dp.toPx()))
        }
    }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(btn).then(if (shadow > 0.dp) Modifier.shadow(shadow) else Modifier).press(.96f, true, onLong = onLong, onClick = onClick).background(fill).nbf(1.dp, p.k).drawWithContent {
            drawContent()
            val e = env.value; if (e <= 0.001f) return@drawWithContent
            val f = (meter.smoothSeconds(frame.value) / total).coerceIn(0f, 1f)
            if (f > 0f) drawPerimeter(f, lerp(p.p, Color.White, .55f).copy(alpha = e), (btn / 33).toPx().coerceAtLeast(2.dp.toPx()))
        }, contentAlignment = Alignment.Center) {
            Box(Modifier.graphicsLayer {
                frame.value
                val s = 1f + .1f * meter.shaped(0) * env.value
                scaleX = s; scaleY = s
            }) { NIcon(NIcons.mic, btn * .4f, ink) }
        }
    }
}

/** 从顶边中点起顺时针描外框的 [f]（0..1） */
private fun DrawScope.drawPerimeter(f: Float, color: Color, w: Float) {
    val i = w / 2; val r = size.width - i; val b = size.height - i; val cx = size.width / 2
    val path = Path().apply { moveTo(cx, i); lineTo(r, i); lineTo(r, b); lineTo(i, b); lineTo(i, i); lineTo(cx, i) }
    val m = PathMeasure().apply { setPath(path, false) }
    val seg = Path(); m.getSegment(0f, m.length * f, seg, true)
    drawPath(seg, color, style = Stroke(w, cap = StrokeCap.Square))
}

/** 声波：上下对称的细条，新的从右边进来、按帧平滑左移；两端淡出 */
@Composable internal fun ListenWave(meter: ListenMeter, frame: State<Long>, env: State<Float>, modifier: Modifier = Modifier) {
    val p = c
    Canvas(modifier) {
        val e = env.value
        val ph = if (e > 0.001f) meter.phase(frame.value) else 1f
        val bw = 3.dp.toPx(); val step = bw + 3.dp.toPx(); val minH = 2.dp.toPx(); val maxH = size.height
        val color = lerp(p.k.copy(alpha = .2f), p.p, e)
        val n = (size.width / step).toInt() + 2
        for (i in 0 until n) {
            // 和左右邻居平均一下，起伏更圆润
            val v = meter.shaped(i) * .6f + (meter.shaped(i - 1) + meter.shaped(i + 1)) * .2f
            val h = minH + (maxH - minH) * v * e
            val x = size.width - (i + ph) * step - bw
            if (x < -bw) break
            val t = (x / size.width).coerceIn(0f, 1f)
            val fade = smooth(t / .3f) * smooth((1f - t) / .06f)
            drawRect(color.copy(alpha = color.alpha * fade), Offset(x, (size.height - h) / 2), Size(bw, h))
        }
    }
}

/** 进度轨道：3、6、9、12、15 秒五个识别节点，到点亮起，请求中的节点有呼吸光圈 */
@Composable internal fun CheckpointTrack(meter: ListenMeter, frame: State<Long>, env: State<Float>, modifier: Modifier = Modifier) {
    val p = c
    val total = AudioMatch.ATTEMPTS.last().toFloat()
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            val now = frame.value; val e = env.value
            val node = 8.dp.toPx(); val inset = node
            val w = size.width - inset * 2; val cy = size.height / 2
            fun xAt(sec: Float) = inset + w * (sec / total)
            drawRect(p.l2, Offset(inset, cy - .5.dp.toPx()), Size(w, 1.dp.toPx()))
            val f = (meter.smoothSeconds(now) / total).coerceIn(0f, 1f)
            if (f > 0f) drawRect(lerp(p.k.copy(alpha = .45f), p.p, e), Offset(inset, cy - 1.dp.toPx()), Size(w * f, 2.dp.toPx()))
            AudioMatch.ATTEMPTS.forEachIndexed { i, sec ->
                val x = xAt(sec.toFloat()); val s = meter.attemptState(i)
                val sz = if (s == AttemptState.Hit) node * 1.5f else node
                val tl = Offset(x - sz / 2, cy - sz / 2)
                when (s) {
                    null -> { drawRect(p.page, tl, Size(sz, sz)); drawRect(p.l3, tl, Size(sz, sz), style = Stroke(1.dp.toPx())) }
                    AttemptState.Sent -> {
                        drawRect(p.p, tl, Size(sz, sz))
                        if (!AnimStyle.off) {
                            val t = (now % 1200L) / 1200f; val g = sz * (1f + 1.2f * t)
                            drawRect(p.p.copy(alpha = (1f - t) * .6f), Offset(x - g / 2, cy - g / 2), Size(g, g), style = Stroke(1.dp.toPx()))
                        }
                    }
                    AttemptState.Hit -> drawRect(p.p, tl, Size(sz, sz))
                    AttemptState.Missed -> drawRect(p.k.copy(alpha = .55f), tl, Size(sz, sz))
                    AttemptState.Failed -> { drawRect(p.page, tl, Size(sz, sz)); drawRect(p.bad, tl, Size(sz, sz), style = Stroke(1.5.dp.toPx())) }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().height(16.dp)) {
            val inset = 8.dp; val w = maxWidth - inset * 2
            AudioMatch.ATTEMPTS.forEach { sec ->
                Box(Modifier.offset(x = inset + w * (sec / total) - 12.dp).width(24.dp), contentAlignment = Alignment.Center) {
                    T("${sec}s", 10, p.s, mono = true)
                }
            }
        }
    }
}

private fun smooth(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3f - 2f * t) }

/**
 * 一次次识曲的状态（识曲页和浮窗共用，#42）：录音包络、帧时钟、结果。
 * [frame] 只在录音时、以及停下后包络落回 0 之前每帧推进。
 */
@Stable internal class ListenUi(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val matcher: suspend (AudioPrint.Print, String, Int) -> List<AudioMatch.Hit> = AudioMatch::match,
) {
    val meter = ListenMeter()
    val frame = mutableLongStateOf(0L)
    val env = androidx.compose.animation.core.Animatable(0f)
    var job by mutableStateOf<kotlinx.coroutines.Job?>(null); private set
    var result by mutableStateOf<ListenResult?>(null); private set
    /** 这次全程没录到声音（内录时多半是正在放的应用不让录） */
    var silent by mutableStateOf(false); private set
    /** 正在录音（连续识别等下一首时是 false，但 [active] 还是 true） */
    var recording by mutableStateOf(false); private set
    /** 连续识别在等：到这个时刻（毫秒）再听；0 表示没在等 */
    var waitUntil by mutableLongStateOf(0L); private set
    /** [result] 那次录音开始的时刻，结果卡片据此推算歌放到哪（#44） */
    var resultRecAt = 0L; private set
    private var recAt = 0L
    val active get() = job != null
    val listening get() = recording

    /**
     * 开始识别。[auto] 连续识别：认出来记下、等这首差不多放完（最多 30 秒）再听，没认出来隔 2 秒再听，
     * 直到 [stop] 或者出错。每次认出来都记进识曲记录。
     */
    fun start(auto: Boolean = false, open: () -> MicStream) {
        stop(); result = null; silent = false; meter.reset()
        job = scope.launch {
            val me = coroutineContext[kotlinx.coroutines.Job]
            try {
                while (true) {
                    meter.reset(); recording = true; waitUntil = 0L; recAt = 0L
                    val r = try {
                        AudioListen.run(open(), { s, lv -> if (recAt == 0L) recAt = System.currentTimeMillis() - (s * 1000).toLong(); meter.tick(s, lv) }, meter::attempt, matcher)
                    } catch (e: SourceError) { ListenResult.Failed(e.message ?: "麦克风打不开") }
                    recording = false
                    val quiet = r == ListenResult.NotFound && meter.silent
                    if (r is ListenResult.Found) RecognizeHistory.add(r.hits.first())
                    if (RecognizeClock.replaces(auto, r, result)) { result = r; silent = quiet; resultRecAt = recAt }
                    val wait = RecognizeClock.next(auto, r, quiet, recAt, System.currentTimeMillis()) ?: break
                    waitUntil = System.currentTimeMillis() + wait
                    kotlinx.coroutines.delay(wait)
                }
            } finally { if (job === me) { recording = false; waitUntil = 0L; job = null } }
        }
    }
    fun stop() { job?.cancel(); job = null; recording = false; waitUntil = 0L }
    fun clear() { result = null; silent = false }
}

@Composable internal fun rememberListen(): ListenUi {
    val scope = rememberCoroutineScope()
    val ui = remember { ListenUi(scope) }
    val on = ui.listening
    LaunchedEffect(on) { ui.env.animateTo(if (on) 1f else 0f, Motion.page()) }
    LaunchedEffect(on) { while (on || ui.env.value > 0.001f) androidx.compose.runtime.withFrameMillis { ui.frame.longValue = it } }
    DisposableEffect(Unit) { onDispose { ui.stop() } }
    return ui
}
