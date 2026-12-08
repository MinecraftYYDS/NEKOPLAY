package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.Downloads
import cc.catsuki.nekoplay.Store
import cc.catsuki.nekoplay.TestEnv
import cc.catsuki.nekoplay.Track
import cc.catsuki.nekoplay.writeTextAtomic
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 文件写入和下载状态的并发属性测试。
 * - 0.7.0「队列文件写坏」：连续快速切歌时多次保存播放队列，并发写同一个临时文件写出半截 JSON
 * - 0.6.2「FileKV / 配置非原子写入」：写到一半时读到的内容必须是完整的旧版本或新版本
 * - 0.7.0「下载任务丢失」：下载进度刷新和新加入下载在不同线程同时改状态，新任务被覆盖
 */
class StoragePropertyTest {
    private fun tracks(seed: Int, n: Int) = (0 until n).map { Track("s$seed-$it", "歌$it".repeat(1 + it % 7), "A", "Al", 1000L * it, null) }

    @Test fun rapidQueueSavesLeaveTheLastSnapshotAndNeverAHalfFile() = runBlocking<Unit> {
        TestEnv.init(); Store.init()
        val file = Store.tracksFile("queue")
        // 每次切歌存一份队列：份数、每份长度随机；大的队列写得慢，更容易和下一次写入重叠
        checkAll(60, Arb.list(Arb.int(0..400), 2..25)) { sizes ->
            val snaps = sizes.mapIndexed { i, n -> tracks(i, n) }
            val torn = AtomicReference<String?>(null)
            val stop = AtomicBoolean(false)
            val reader = thread {
                while (!stop.get()) {
                    val text = runCatching { file.readText() }.getOrNull() ?: continue
                    if (runCatching { JSONArray(text) }.isFailure) torn.compareAndSet(null, text.take(80) + "…（${text.length} 字）")
                }
            }
            for ((i, q) in snaps.withIndex()) Store.saveQueue(q, i % (q.size.coerceAtLeast(1)), 0)
            Store.awaitWrites()
            stop.set(true); reader.join()
            assertNull(torn.get(), "读到了半截队列文件")
            val saved = JSONArray(file.readText())
            assertEquals(snaps.last().map { it.id }, (0 until saved.length()).map { saved.getJSONObject(it).getString("id") }, "最后留下的不是最新的一份队列")
        }
    }

    @Test fun atomicWritesAreSeenWholeOrNotAtAll() = runBlocking<Unit> {
        TestEnv.init() // 装上桌面端的原子替换（#49）
        val dir = File(System.getProperty("user.home"), "atomic-prop").apply { mkdirs() }
        checkAll(40, Arb.list(Arb.int(1..200_000), 2..12)) { lens ->
            val f = File(dir, "kv.txt")
            // 每个版本的内容都能自证完整：长度写在开头，后面是同一个字符
            val versions = lens.mapIndexed { i, n -> "$n:" + ('a' + i % 26).toString().repeat(n) }
            f.writeTextAtomic(versions.first())
            val bad = AtomicReference<String?>(null)
            val stop = AtomicBoolean(false)
            val reader = thread {
                while (!stop.get()) {
                    val t = runCatching { f.readText() }.getOrNull() ?: continue
                    if (t !in versions) bad.compareAndSet(null, t.take(40) + "…（${t.length} 字）")
                }
            }
            for (v in versions.drop(1)) f.writeTextAtomic(v)
            stop.set(true); reader.join()
            assertNull(bad.get(), "读到了写了一半的内容")
            assertEquals(versions.last(), f.readText())
        }
    }

    @Test fun progressUpdatesNeverSwallowNewlyQueuedDownloads() = runBlocking<Unit> {
        TestEnv.init()
        checkAll(80, Arb.int(1..60), Arb.int(1..40), Arb.int(200..3000)) { adds, runners, updates ->
            Downloads.cancelAll()
            // 已经在下的几首：另一个线程不停刷新它们的进度，最后结束
            val running = (0 until runners).map { Track("run$it", "R$it", "A", "Al", 1000, null) }
            running.forEach { Downloads.download(it, 1) }
            val fresh = (0 until adds).map { Track("new$it-$adds-$updates", "N$it", "A", "Al", 1000, null) }
            val start = CyclicBarrier(2)
            val progress = thread {
                start.await()
                // 进度刷新期间陆续有几首下完，结束时间均匀散开
                var done = 0
                repeat(updates) { k ->
                    if (done < runners && k >= (done + 1L) * updates / (runners + 1)) Downloads.finished(running[done++].id)
                    if (done < runners) Downloads.reportProgress(running[done + k % (runners - done)].id, (k % 100) / 100f)
                }
                running.drop(done).forEach { Downloads.finished(it.id) }
            }
            start.await()
            fresh.forEach { Downloads.download(it, 1) }
            progress.join()
            val ctx = "adds=$adds runners=$runners updates=$updates"
            assertEquals(fresh.map { it.id }.toSet(), Downloads.active.value.keys, "进行中的任务丢了或多了\n$ctx")
            assertEquals(fresh.map { it.id }, Downloads.jobs.value.map { it.first.id }, "任务列表丢了或乱序\n$ctx")
            assertTrue(Downloads.active.value.values.all { it == -1f }, "新任务还没开始就有了进度\n$ctx")
        }
        Downloads.cancelAll()
    }
}
