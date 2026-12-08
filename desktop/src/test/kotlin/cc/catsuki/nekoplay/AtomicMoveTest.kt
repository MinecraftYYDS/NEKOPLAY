package cc.catsuki.nekoplay

import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** #49 桌面端原子替换：替换成功、目标被占用时重试、等太久就放弃 */
class AtomicMoveTest {
    private val dir = File(System.getProperty("user.home"), "atomic-move").apply { mkdirs() }

    @Test fun replacesAnExistingTargetAndLeavesNoTmp() {
        val t = File(dir, "a.json").apply { writeText("old") }
        val tmp = File(dir, "a.json.tmp").apply { writeText("new") }
        assertTrue(AtomicMove.replace(tmp, t))
        assertEquals("new", t.readText()); assertFalse(tmp.exists())
    }

    @Test fun theDesktopPlatformInstallsIt() {
        TestEnv.init()
        val t = File(dir, "b.json").apply { writeText("old") }
        val tmp = File(dir, "b.json.tmp").apply { writeText("new") }
        assertTrue(atomicReplace(tmp, t)); assertEquals("new", t.readText())
        t.writeTextAtomic("third"); assertEquals("third", t.readText()); assertFalse(File(dir, "b.json.tmp").exists())
    }

    @Test fun aBrieflyHeldTargetIsRetried() {
        val tmp = File(dir, "c.tmp").apply { writeText("x") }
        var calls = 0; val slept = mutableListOf<Long>()
        val ok = AtomicMove.replace(tmp, File(dir, "c"), { _, _ -> if (++calls < 4) throw IOException("被占用") }, { slept += it }, spins = 0)
        assertTrue(ok); assertEquals(4, calls); assertEquals(listOf(2L, 4L, 8L), slept)
        assertEquals(listOf(2L, 4L, 8L, 16L, 25L, 25L), (0..5).map(AtomicMove::backoff))
    }

    @Test fun itGivesUpAfterAboutASecond() {
        val tmp = File(dir, "d.tmp").apply { writeText("x") }
        var waited = 0L; var calls = 0
        val ok = AtomicMove.replace(tmp, File(dir, "d"), { _, _ -> calls++; throw IOException("一直被占用") }, { waited += it }, spins = 0)
        assertFalse(ok)
        assertTrue(waited <= AtomicMove.MAX_WAIT_MS && waited > AtomicMove.MAX_WAIT_MS - 30, "等了 $waited 毫秒")
        assertTrue(calls in 2..AtomicMove.TRIES)
    }

    @Test fun itFirstRetriesRightAwayBeforeSleeping() {
        // 读的人一般马上就关文件：先紧接着重试，碰上空隙就不用睡
        val tmp = File(dir, "f.tmp").apply { writeText("x") }
        var calls = 0; val slept = mutableListOf<Long>()
        assertTrue(AtomicMove.replace(tmp, File(dir, "f"), { _, _ -> if (++calls <= AtomicMove.SPINS) throw IOException("被占用") }, { slept += it }))
        assertEquals(AtomicMove.SPINS + 1, calls); assertEquals(emptyList(), slept)
        // 每睡一次之后又能紧接着重试一轮
        calls = 0
        assertTrue(AtomicMove.replace(tmp, File(dir, "f"), { _, _ -> if (++calls <= 2 * 3 + 1) throw IOException("被占用") }, { slept += it }, spins = 3))
        assertEquals(listOf(2L), slept)
    }

    @Test fun aVanishedTmpStopsRightAway() {
        var calls = 0
        assertFalse(AtomicMove.replace(File(dir, "gone.tmp"), File(dir, "e"), { _, _ -> calls++; throw IOException("没有") }, { }))
        assertEquals(1, calls)
    }
}
