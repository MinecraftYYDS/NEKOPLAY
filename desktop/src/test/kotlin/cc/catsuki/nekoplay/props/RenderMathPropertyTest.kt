package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.spectroSlices
import cc.catsuki.nekoplay.SmoothBezierEasing
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 动效和绘制里的纯计算。
 * - 0.6.7 #2「自定义曲线动效末帧顿挫」：贝塞尔缓动解得不准，最后几帧跳一下
 * - 0.7.1「瀑布频谱图列宽是小数时右边留缝」
 */
class RenderMathPropertyTest {
    /** 控制点：x 在 0..1，y 允许过冲到 -0.5..1.5；用整数生成避免 NaN 之类的边界值 */
    private val curves = Arb.bind(Arb.int(0..1000), Arb.int(-500..1500), Arb.int(0..1000), Arb.int(-500..1500)) { a, b, c, d ->
        SmoothBezierEasing(a / 1000f, b / 1000f, c / 1000f, d / 1000f)
    }
    private val fractions = Arb.int(0..100_000).map { it / 100_000f }

    /** 参照实现：双精度二分 200 次解 x(t) = f，再取 y(t) */
    private fun reference(e: SmoothBezierEasing, f: Float): Double {
        fun bez(p1: Double, p2: Double, t: Double) = 3 * (1 - t) * (1 - t) * t * p1 + 3 * (1 - t) * t * t * p2 + t * t * t
        val x1 = e.x1.toDouble().coerceIn(0.0, 1.0); val x2 = e.x2.toDouble().coerceIn(0.0, 1.0)
        var lo = 0.0; var hi = 1.0
        repeat(200) { val m = (lo + hi) / 2; if (bez(x1, x2, m) < f) lo = m else hi = m }
        return bez(e.y1.toDouble(), e.y2.toDouble(), (lo + hi) / 2)
    }

    @Test fun bezierEasingMatchesAPreciseSolveEverywhere() = runBlocking<Unit> {
        checkAll(3000, curves, fractions) { e, f ->
            val got = e.transform(f).toDouble()
            val want = if (f <= 0f) 0.0 else if (f >= 1f) 1.0 else reference(e, f)
            assertTrue(abs(got - want) < 2e-4, "$e 在 $f 处算出 $got，应为 $want")
        }
    }

    @Test fun bezierEasingLandsExactlyOnTheEnds() = runBlocking<Unit> {
        checkAll(2000, curves) { e ->
            assertEquals(0f, e.transform(0f)); assertEquals(1f, e.transform(1f))
            // 最后一帧之前一点点：离终点的距离不能大于曲线在终点附近的变化量（不然末帧会「跳」到 1）
            val near = e.transform(1f - 1e-4f)
            assertTrue(abs(1.0 - near) < 1e-4 * 3 * maxOf(1.0, abs(1 - e.y2.toDouble()) / maxOf(1e-3, 1 - e.x2.toDouble())) + 2e-4, "$e 末帧前是 $near")
        }
    }

    @Test fun spectrogramSlicesFillTheMeterForFractionalColumnWidths() = runBlocking<Unit> {
        // 仪表宽度 40~2000 像素（带小数），列宽 1~8 像素（以 0.05 为步长），环形缓冲的分界在任意列
        val cases = Arb.bind(Arb.int(4000..200_000), Arb.int(20..160), Arb.int(0..100_000)) { w100, c20, s -> Triple(w100 / 100f, c20 / 20f, s) }
        // 两个缩出来的反例（新段只剩 0 像素，补 1 像素后越过右边缘）：w=118.6/1.05 左边零头让 1 像素，w=40.7/1.1 零头是 0、旧段让 1 像素
        val known = listOf(Triple(118.6f, 1.05f, 1), Triple(40.7f, 1.1f, 1))
        checkAll(5000, cases) { c -> check(c) }
        known.forEach { check(it) }
    }

    private fun check(c: Triple<Float, Float, Int>) {
        val (w, colPx, s) = c
        val cols = (w / colPx).toInt().coerceAtLeast(1)
        val split = s % cols
        val (iw, left, right) = spectroSlices(w, cols, split, colPx)
        val ctx = "w=$w colPx=$colPx cols=$cols split=$split → 左边空 $iw，旧段 $left，新段 $right"
        assertTrue(iw in 0 until colPx.roundToInt().coerceAtLeast(1) + 1, "左边零头不对\n$ctx")
        // 四舍五入差半个像素以内；只有零头为 0、新段只剩 1 像素时旧段让出 1 像素
        val slack = if (split > 0 && iw == 0 && right == 1) 1f else 0.5f
        assertTrue(abs(left - (cols - split) * colPx) <= slack + 1e-3f, "旧段被拉伸了\n$ctx")
        if (split > 0) {
            assertEquals(w.toInt(), iw + left + right, "没有铺满到右边缘\n$ctx")
            assertTrue(abs(right - split * colPx) <= colPx + 1f, "新段被拉伸了\n$ctx")
        } else assertTrue(abs(w.toInt() - (iw + left)) <= 1, "没有铺满到右边缘\n$ctx")
    }
}
