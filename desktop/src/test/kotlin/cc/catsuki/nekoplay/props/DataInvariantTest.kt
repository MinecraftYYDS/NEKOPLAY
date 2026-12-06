package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.Downloads
import cc.catsuki.nekoplay.Lrc
import cc.catsuki.nekoplay.PluginExtV4
import cc.catsuki.nekoplay.Plugins
import cc.catsuki.nekoplay.TestEnv
import cc.catsuki.nekoplay.importAll
import cc.catsuki.nekoplay.spectroSlices
import cc.catsuki.nekoplay.Vol
import cc.catsuki.nekoplay.deleteAsLatest
import cc.catsuki.nekoplay.nextWriteVersion
import cc.catsuki.nekoplay.writeTextAtomic
import cc.catsuki.nekoplay.writeTextAtomicIfNewer
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 数据处理的隐含不变量（第四条） */
class DataInvariantTest {
    /** 逐字歌词（yrc）：歌词定位用二分查找，解析结果必须按时间排好序，不管源文件里行的顺序 */
    @Test fun parsedYrcIsSortedSoBinarySearchWorks() = runBlocking<Unit> {
        val line = Arb.bind(Arb.int(0..300_000), Arb.int(100..9000), Arb.int(1..4)) { t, d, n ->
            val wd = d / n
            "[$t,$d]" + (0 until n).joinToString("") { "(${t + it * wd},$wd,0)字" }
        }
        checkAll(2000, Arb.list(line, 0..12)) { rows ->
            val out = Lrc.parseYrc(rows.joinToString("\n"), null)
            assertEquals(out.map { it.t }.sorted(), out.map { it.t }, "解析结果没按时间排序：\n${rows.joinToString("\n")}")
        }
    }

    /** 原子写入被多个线程同时调用（统计、最近播放、插件安装都会在不同线程写同一个文件）：每次调用都要成功，最后是某一次的完整内容 */
    @Test fun concurrentAtomicWritesToOneFileAllSucceedAndLeaveAWholeVersion() = runBlocking<Unit> {
        val dir = File(System.getProperty("java.io.tmpdir"), "inv-atomic-${System.nanoTime()}").apply { mkdirs() }
        try {
            checkAll(60, Arb.int(2..6), Arb.int(1_000..60_000)) { writers, size ->
                val f = File(dir, "a.json")
                val versions = (0 until writers).map { w -> "{\"w\":$w,\"pad\":\"" + "x".repeat(size + w) + "\"}" }
                val gate = CyclicBarrier(writers)
                val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
                versions.map { v -> thread { gate.await(); runCatching { f.writeTextAtomic(v) }.onFailure { errors += "$it" } } }.forEach { it.join() }
                assertTrue(errors.isEmpty(), "$writers 个线程同时写，${errors.size} 次失败：${errors.firstOrNull()}")
                assertTrue(f.readText() in versions, "$writers 个线程同时写，最后的文件不是任何一个完整版本（${f.length()} 字节）")
            }
        } finally { dir.deleteRecursively() }
    }

    /** 带版本号的写入：不管各线程以什么顺序落盘，最后留下的都是版本号最大的那份 */
    @Test fun versionedWritesAlwaysEndOnTheNewestVersion() = runBlocking<Unit> {
        val dir = File(System.getProperty("java.io.tmpdir"), "inv-versioned-${System.nanoTime()}").apply { mkdirs() }
        try {
            checkAll(80, Arb.int(2..8)) { writers ->
                val f = File(dir, "q.json"); f.deleteAsLatest()
                val versions = List(writers) { nextWriteVersion() }.shuffled()
                val gate = CyclicBarrier(writers)
                versions.map { v -> thread { gate.await(); f.writeTextAtomicIfNewer(v, "v$v") } }.forEach { it.join() }
                assertEquals("v${versions.max()}", f.readText(), "写入顺序 $versions")
            }
        } finally { dir.deleteRecursively() }
    }

    private sealed class DlOp {
        data object Add : DlOp()
        data object Cancel : DlOp()
        /** 某一次旧请求的任务现在才结束 */
        data class FinishOld(val nth: Int) : DlOp()
        data object FinishCurrent : DlOp()
    }

    /** 下载：旧任务晚结束时只清理自己那次请求，取消后马上重下的那次不会被清掉（TLA+ 模型 Downloads 的反例 8） */
    @Test fun aStaleFinishNeverDropsANewerDownloadRequest() = runBlocking<Unit> {
        TestEnv.init()
        val t = cc.catsuki.nekoplay.Track("inv-dl-1", "歌", "人", "专辑", 1000L, null)
        val ops = Arb.choice(
            Arb.element(listOf<DlOp>(DlOp.Add)), Arb.element(listOf<DlOp>(DlOp.Cancel)),
            Arb.int(0..5).map { DlOp.FinishOld(it) }, Arb.element(listOf<DlOp>(DlOp.FinishCurrent)),
        )
        checkAll(1000, Arb.list(ops, 1..25)) { script ->
            Downloads.cancelAll(); Downloads.cancel(t.id)
            val issued = mutableListOf<Long>()
            var current: Long? = null
            for (op in script) {
                when (op) {
                    DlOp.Add -> { Downloads.download(t, 1); if (current == null) { current = Downloads.requestOf(t.id); issued += current!! } }
                    DlOp.Cancel -> { Downloads.cancel(t.id); current = null }
                    is DlOp.FinishOld -> issued.filter { it != current }.getOrNull(op.nth)?.let { Downloads.finished(t.id, it) }
                    DlOp.FinishCurrent -> current?.let { Downloads.finished(t.id, it); current = null }
                }
                assertEquals(current != null, t.id in Downloads.active.value, "执行到 $op 时状态不对\nscript=$script")
                assertEquals(current, Downloads.requestOf(t.id), "有效请求不对\nscript=$script")
            }
        }
        Downloads.cancel(t.id)
    }

    /** 音量：任何输入（含 NaN）都落在 0..1，不会把 NaN 存进配置 */
    @Test fun volumeAlwaysStaysWithinZeroAndOne() = runBlocking<Unit> {
        TestEnv.init()
        val prev = Vol.v
        try {
            checkAll(500, Arb.element(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -0.5f, 0.3f, 1.7f, -0f)) { x ->
                Vol.set(x, save = false)
                assertTrue(Vol.v in 0f..1f, "Vol.set($x) 之后音量是 ${Vol.v}")
            }
        } finally { Vol.set(prev, save = false) }
    }

    /** 频谱图切片：宽度都不能是负数，哪怕仪表比一列还窄 */
    @Test fun spectrogramSlicesAreNeverNegative() = runBlocking<Unit> {
        checkAll(5000, Arb.int(1..20_000), Arb.int(20..160), Arb.int(0..1000)) { w100, c20, s ->
            val w = w100 / 100f; val colPx = c20 / 20f
            val cols = (w / colPx).toInt().coerceAtLeast(1)
            val (iw, left, right) = spectroSlices(w, cols, s % cols, colPx)
            assertTrue(iw >= 0 && left >= 0 && right >= 0, "w=$w colPx=$colPx → $iw / $left / $right")
        }
    }

    /** 滑块设置：插件用 nk.storage 写进去的字符串数字，和设置页写的数字一样读得回来 */
    @Test fun sliderValuesWrittenAsStringsReadBackTheSame() = runBlocking<Unit> {
        TestEnv.init()
        val s = Plugins.importAll("""
            // @id _inv_slider
            // @name _inv_slider
            // @type feature
            // @version 1.0.0
            // @api 4
            // @permissions storage, overlay
            nk.registerFeature({ settings: [{ section: 'a', key: 'k', type: 'slider', min: -50, max: 50, default: 1 }] });
        """.trimIndent())
        Plugins.set(s.id, true)
        try {
            checkAll(300, Arb.int(-5000..5000)) { c ->
                val v = c / 100.0
                PluginExtV4.writeStore(s.id, "k", v.toString())
                assertEquals(v, PluginExtV4.settingValues(s.id).getDouble("k"), "写入字符串 \"$v\" 后读回的值不同")
            }
        } finally { Plugins.delete(s.id) }
    }
}
