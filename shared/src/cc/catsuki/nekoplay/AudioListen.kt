package cc.catsuki.nekoplay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.sqrt

/** 一次听歌识曲（#34）的结果 */
internal sealed interface ListenResult {
    data class Found(val hits: List<AudioMatch.Hit>) : ListenResult
    data object NotFound : ListenResult
    data class Failed(val message: String) : ListenResult
}

/** 一次识别请求的进展：发出、没命中、命中、出错 */
internal enum class AttemptState { Sent, Missed, Hit, Failed }

internal object AudioListen {
    /** 录音提前结束时，至少要有这么多秒才再试最后一次 */
    private const val MIN_TAIL = 2.0

    /**
     * 边录边识别：录满 [AudioMatch.ATTEMPTS] 里的秒数时各发一次（同一个会话，times 从 1 递增，录音不停），
     * 任何一次命中就停止录音并返回；全部没命中是 NotFound，每次请求都出错才是 Failed。
     * 录音提前结束（stream 读不到了）时用已有的部分再试一次。结束、出错、被取消都会关掉 [stream]。
     * [onTick]：已录秒数、这一小段的音量（0..1），在录音线程上调用。
     * [onAttempt]：第几次请求（从 1 开始）和它的进展，在后台线程上调用；被取消的请求不报结束。
     */
    suspend fun run(
        stream: MicStream,
        onTick: (seconds: Float, level: Float) -> Unit = { _, _ -> },
        onAttempt: (n: Int, state: AttemptState) -> Unit = { _, _ -> },
        matcher: suspend (AudioPrint.Print, String, Int) -> List<AudioMatch.Hit> = AudioMatch::match,
    ): ListenResult = coroutineScope {
        val rate = stream.sampleRate
        if (rate <= 0) { stream.close(); return@coroutineScope ListenResult.Failed("麦克风采样率不对：$rate") }
        val max = AudioMatch.ATTEMPTS.last() * rate
        val buf = FloatArray(max)
        val chunk = FloatArray((rate / 20).coerceAtLeast(1))
        val session = AudioMatch.newSession()
        val found = CompletableDeferred<List<AudioMatch.Hit>>()
        val jobs = ArrayList<Deferred<String?>>()
        var n = 0; var next = 0
        fun attempt(len: Int) {
            val snap = buf.copyOf(len); val times = jobs.size + 1
            onAttempt(times, AttemptState.Sent)
            jobs += async(Dispatchers.Default) {
                try {
                    val p = AudioPrint.of(snap, rate) ?: return@async null.also { onAttempt(times, AttemptState.Missed) }
                    val h = matcher(p, session, times)
                    onAttempt(times, if (h.isNotEmpty()) AttemptState.Hit else AttemptState.Missed)
                    if (h.isNotEmpty()) found.complete(h)
                    null
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    onAttempt(times, AttemptState.Failed)
                    e.message ?: e::class.simpleName ?: "识曲失败"
                }
            }
        }
        try {
            withContext(Dispatchers.IO) {
                // 被取消（用户点了停止）就马上停下，麦克风在 finally 里关；read 是阻塞的，靠每读一小段查一次
                while (isActive && n < max && !found.isCompleted) {
                    val k = stream.read(chunk)
                    if (k <= 0) break
                    val m = min(k, max - n)
                    chunk.copyInto(buf, n, 0, m); n += m
                    var sq = 0.0; for (i in 0 until m) sq += chunk[i] * chunk[i]
                    onTick(n.toFloat() / rate, sqrt(sq / m).toFloat().coerceIn(0f, 1f))
                    while (next < AudioMatch.ATTEMPTS.size && n >= AudioMatch.ATTEMPTS[next] * rate) { next++; attempt(n) }
                }
            }
        } finally { runCatching { stream.close() } }
        // 录音提前结束：剩下的够长就再试一次
        if (!found.isCompleted && next < AudioMatch.ATTEMPTS.size && n >= MIN_TAIL * rate && (next == 0 || n > AudioMatch.ATTEMPTS[next - 1] * rate)) attempt(n)
        while (!found.isCompleted && jobs.any { it.isActive }) delay(20)
        jobs.forEach { it.cancel() }
        when {
            found.isCompleted -> ListenResult.Found(found.await())
            jobs.isEmpty() -> ListenResult.Failed("录到的声音太短，至少要 ${MIN_TAIL.toInt()} 秒")
            jobs.all { it.await() != null } -> ListenResult.Failed(jobs.last().await()!!)
            else -> ListenResult.NotFound
        }
    }
}
