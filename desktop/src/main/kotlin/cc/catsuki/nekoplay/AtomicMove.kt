package cc.catsuki.nekoplay

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * 桌面端的原子替换（#49）。File.renameTo 在 Windows 上目标已存在就失败，共享代码只好先删再改名、再不行直接写目标，
 * 读的人会看到半截文件。这里用 Files.move(ATOMIC_MOVE + REPLACE_EXISTING)，Windows 上是 MoveFileEx 原子替换；
 * 目标正被别人打开（读取、杀毒、索引）时会被拒：java.io 打开文件不带 FILE_SHARE_DELETE，开着就替换不了，
 * 读的人通常一眨眼就关，所以先紧接着重试 [SPINS] 次去碰那个空隙，再稍等重试，最多等 [MAX_WAIT_MS] 左右。
 */
internal object AtomicMove {
    const val SPINS = 2_000
    const val TRIES = 60
    const val MAX_WAIT_MS = 1_000L

    /** 第 [i] 次失败后等多久：2、4、8、16 毫秒，之后每次 25 毫秒 */
    fun backoff(i: Int): Long = minOf(2L shl minOf(i, 4), 25L)

    fun replace(tmp: File, target: File): Boolean = replace(tmp, target, ::move, { Thread.sleep(it) })

    fun replace(tmp: File, target: File, mover: (File, File) -> Unit, sleep: (Long) -> Unit, spins: Int = SPINS): Boolean {
        var waited = 0L; var spun = 0; var i = 0
        while (i < TRIES) {
            try { mover(tmp, target); return true } catch (e: IOException) {
                if (!tmp.exists()) return false
                if (spun < spins) { spun++; Thread.onSpinWait(); continue }
                val w = backoff(i++); if (waited + w > MAX_WAIT_MS) return false
                sleep(w); waited += w; spun = 0
            }
        }
        return false
    }

    private fun move(tmp: File, target: File) {
        try { Files.move(tmp.toPath(), target.toPath(), REPLACE_EXISTING, ATOMIC_MOVE) }
        // 跨卷之类不支持原子移动的情况（同目录下一般不会）：退到普通替换
        catch (e: AtomicMoveNotSupportedException) { Files.move(tmp.toPath(), target.toPath(), REPLACE_EXISTING) }
    }
}
