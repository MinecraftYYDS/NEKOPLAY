package cc.catsuki.nekoplay

import java.io.File
import java.lang.management.ManagementFactory
import java.text.SimpleDateFormat
import java.util.Date
import javax.swing.SwingUtilities

/**
 * 卡顿 / 卡死记录（桌面）。界面线程（AWT EDT）就是 Compose 重组、布局、绘制和处理输入的线程，
 * 它被占住多久，界面就卡多久、点击就延迟多久。
 *
 * - 卡顿采样：界面线程一次被占住超过 100ms，就每 20ms 抓一次它的调用栈，按调用栈累计；
 *   每 30 秒把「最费时的调用栈」汇总写到数据目录的 jank.txt（从启动累计）。用户说卡，就要这个文件。
 * - 卡死：超过 4 秒没响应，把所有线程的调用栈 + mpv 日志写到 freeze-*.txt（20 秒还没好再记一份，最多留 5 份）。
 */
object FreezeWatch {
    private const val SAMPLE_MS = 20L
    private const val JANK_MS = 100L
    private const val STALL_MS = 4000L

    val dir: File get() = File(System.getProperty("user.home"),
        if (System.getProperty("os.name").lowercase().contains("win")) "AppData/Roaming/NEKOPLAY" else ".nekoplay")

    @Volatile private var edt: Thread? = null
    @Volatile private var pingAt = 0L   // 0 = 没有在等的 ping
    private val started = System.currentTimeMillis()

    // 只在 freeze-watch 线程里碰
    private val stacks = HashMap<String, Int>()
    private var samples = 0
    private var stalls = 0; private var stallMs = 0L; private var over250 = 0; private var over1000 = 0
    private var dirty = false

    fun start() {
        Thread {
            var dumped = 0
            var stallFrom = 0L
            var last = System.currentTimeMillis()
            var lastWrite = last
            while (true) {
                Thread.sleep(SAMPLE_MS)
                val now = System.currentTimeMillis()
                // 电脑睡眠 / 休眠醒来：本线程自己也睡过头了，不算卡
                if (now - last > 2000) { pingAt = 0L; stallFrom = 0L }
                last = now
                val p = pingAt
                if (p == 0L) {
                    // 上一个 ping 已经回来：界面线程空闲，结算上一次卡顿
                    if (stallFrom != 0L) { endStall(now - stallFrom); stallFrom = 0L; dumped = 0 }
                    pingAt = now
                    SwingUtilities.invokeLater { edt = Thread.currentThread(); pingAt = 0L }
                } else if (now - p > JANK_MS) {
                    if (stallFrom == 0L) stallFrom = p
                    edt?.let { sample(it.stackTrace) }
                    val stall = now - p
                    if (stall > STALL_MS && (dumped == 0 || (dumped == 1 && stall > 20_000))) { dumped++; runCatching { dump(stall) } }
                }
                if (dirty && now - lastWrite > 30_000) { lastWrite = now; dirty = false; runCatching { writeJank() } }
            }
        }.apply { isDaemon = true; name = "freeze-watch"; priority = Thread.MAX_PRIORITY }.start()
    }

    private fun endStall(ms: Long) {
        stalls++; stallMs += ms
        if (ms > 250) over250++
        if (ms > 1000) over1000++
        dirty = true
    }

    private fun sample(st: Array<StackTraceElement>) {
        if (st.isEmpty()) return
        // 去掉事件循环这些每次都一样的底部帧，只留最上面 18 帧当「卡在哪」
        val key = st.take(18).joinToString("\n") { "    at $it" }
        stacks[key] = (stacks[key] ?: 0) + 1
        samples++
        if (stacks.size > 4000) stacks.entries.filter { it.value <= 1 }.map { it.key }.forEach { stacks.remove(it) }
    }

    private fun header(sb: StringBuilder) {
        sb.append("NEKOPLAY $APP_VERSION  ${Date()}\n")
        sb.append("os=${System.getProperty("os.name")} ${System.getProperty("os.version")} java=${System.getProperty("java.version")}")
        sb.append(" render=${System.getProperty("skiko.renderApi") ?: "default"}\n")
        val rt = Runtime.getRuntime()
        sb.append("heap ${(rt.totalMemory() - rt.freeMemory()) shr 20}M / ${rt.maxMemory() shr 20}M\n")
    }

    private fun writeJank() {
        val sb = StringBuilder()
        header(sb)
        val mins = (System.currentTimeMillis() - started) / 60000.0
        sb.append("运行 ${"%.1f".format(mins)} 分钟：界面线程卡顿（>${JANK_MS}ms）$stalls 次，共 ${stallMs}ms；>250ms $over250 次，>1s $over1000 次\n")
        sb.append("采样 $samples 次（每次约 ${SAMPLE_MS}ms）。下面按占用时间排序，最上面的就是最费时的地方。\n\n")
        stacks.entries.sortedByDescending { it.value }.take(25).forEach { (k, n) ->
            sb.append("== ${n * SAMPLE_MS}ms (${n} 次) ==\n").append(k).append("\n\n")
        }
        dir.mkdirs()
        File(dir, "jank.txt").writeText(sb.toString())
    }

    private fun dump(stall: Long) {
        val sb = StringBuilder()
        header(sb)
        sb.append("UI thread stalled ${stall}ms\n\n")
        // 界面线程放最前面
        val all = Thread.getAllStackTraces().entries.sortedByDescending { it.key === edt }
        for ((t, st) in all) {
            sb.append("\"${t.name}\" ${t.state}\n")
            st.take(60).forEach { sb.append("    at $it\n") }
            sb.append('\n')
        }
        ManagementFactory.getThreadMXBean().findDeadlockedThreads()?.let { sb.append("DEADLOCK threads: ${it.joinToString()}\n") }
        // 播放内核最近的日志：界面卡在 mpv 调用里时，看 mpv 当时在干什么
        File(dir, "mpv.log").takeIf { it.exists() }?.let { f ->
            sb.append("\n---- mpv.log (tail) ----\n")
            runCatching { f.readLines().takeLast(120).forEach { sb.append(it).append('\n') } }
        }
        dir.mkdirs()
        File(dir, "freeze-${SimpleDateFormat("yyyyMMdd-HHmmss").format(Date())}.txt").writeText(sb.toString())
        dir.listFiles { f -> f.name.startsWith("freeze-") }?.sortedByDescending { it.name }?.drop(5)?.forEach { it.delete() }
    }
}
