package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.TestEnv
import cc.catsuki.nekoplay.rowKey
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 列表行标识的属性测试。
 * - 0.7.0「列表偶发崩溃」：行标识是序号和 ID 直接拼接，第 1 行 ID 23 和第 12 行 ID 3 撞车
 * - 0.7.1「音乐百科列表崩溃」：只用标题做标识，插件返回重名条目时撞车
 */
class ListKeyPropertyTest {
    /** ID 只用数字和少量符号，长度很短，最容易拼出一样的字符串；允许重复 */
    private val ids = Arb.list(Arb.element("0", "1", "2", "3", "12", "23", "123", ":", "1:", ":2", "a", "a:1").let { a ->
        Arb.list(a, 1..3).map { it.joinToString("") }
    }, 0..40)

    @Test fun rowKeysAreUniqueEvenWithDuplicateOrNumericIds() = runBlocking<Unit> {
        checkAll(3000, ids) { list ->
            val keys = list.mapIndexed { i, id -> rowKey(i, id) }
            assertEquals(keys.size, keys.toSet().size, "行标识撞车：${keys.groupBy { it }.filter { it.value.size > 1 }.keys} ← $list")
        }
    }

    /**
     * 源码检查：列表的 key 里如果用了序号，序号前后不能紧挨着别的插值（"$i${t.id}"、"${t.id}$i" 都会撞车）。
     * 这类写法应改用 [rowKey] 或在中间加分隔符。
     */
    @Test fun noListKeyGluesTheIndexToAnotherValue() {
        TestEnv.init()
        val lambda = Regex("""itemsIndexed\([^\n]*?key\s*=\s*\{\s*(\w+)\s*,\s*\w+\s*->([^\n]*)""")
        val bad = mutableListOf<String>()
        File(TestEnv.repo, "shared/src").walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            f.readLines().forEachIndexed { n, line ->
                val m = lambda.find(line) ?: return@forEachIndexed
                val p = Regex.escape(m.groupValues[1])
                if (p == "_") return@forEachIndexed
                val body = m.groupValues[2].substringBefore("})")
                val glued = Regex("""\$\{?$p\}?\$|\$\{[^}]+\}\$\{?$p\b|\$[A-Za-z_][\w.]*\$\{?$p\b""")
                if (glued.containsMatchIn(body)) bad += "${f.relativeTo(TestEnv.repo)}:${n + 1}: ${line.trim().take(120)}"
            }
        }
        assertTrue(bad.isEmpty(), "这些列表的行标识把序号和别的值直接拼在一起：\n" + bad.joinToString("\n"))
    }
}
