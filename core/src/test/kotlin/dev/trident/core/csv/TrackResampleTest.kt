package dev.trident.core.csv

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 导出重采样测试：这些断言保护"插值点必须被标记"这条对外承诺。
 * 下游拿 CSV 做对齐时，靠 `interp` 列区分"量的"和"算的"。
 */
class TrackResampleTest {

    private fun p(t: Double, x: Double = 0.0, y: Double = 0.0, z: Double = 0.0, v: Double = 0.0) =
        TrackResample.Pt(t, x, y, z, v)

    @Test
    fun gridHitsRealSamplesAndMarksTheRest() {
        // 三个真实点：t=0 / 1 / 2，2 Hz 网格正好踩在它们上面，中间两个是插的
        val pts = listOf(
            p(0.0, x = 0.0, v = 0.0),
            p(1.0, x = 1.0, v = 0.5),
            p(2.0, x = 1.0, y = 1.0, v = 0.5)
        )
        val rows = TrackResample.resample(pts, 2.0)
        assertEquals(5, rows.size)
        assertEquals(listOf(false, true, false, true, false), rows.map { it.interp })
        assertEquals(0.5, rows[1].x, 1e-9)
        // 速度也在插：0.0 → 0.5 m/s，中点就是 0.25
        assertEquals(0.25, rows[1].v, 1e-9)
        assertEquals(0.5, rows[3].y, 1e-9)
        // 时间网格严格 0.5 s 一步
        rows.forEachIndexed { i, r -> assertEquals(i * 0.5, r.t, 1e-9) }
    }

    @Test
    fun lastPointIsKeptWhenGridUndershoots() {
        // 末点 0.9 s 不落在 1 Hz 网格上：必须原样补一行，且标成非插值
        val pts = listOf(p(0.0, x = 0.0), p(0.9, x = 0.9))
        val rows = TrackResample.resample(pts, 1.0)
        assertEquals(2, rows.size)
        assertEquals(0.0, rows.first().t, 1e-9)
        assertEquals(0.9, rows.last().t, 1e-9)
        assertEquals(0.9, rows.last().x, 1e-9)
        assertFalse(rows.last().interp)
    }

    @Test
    fun degenerateInputsArePassedThrough() {
        assertEquals(0, TrackResample.resample(emptyList(), 10.0).size)

        val single = listOf(p(3.0, x = 1.0))
        val one = TrackResample.resample(single, 10.0)
        assertEquals(1, one.size)
        assertEquals(3.0, one[0].t, 1e-9)
        assertFalse(one[0].interp)

        val pts = listOf(p(0.0), p(2.0, x = 2.0))
        val passthrough = TrackResample.resample(pts, 0.0)
        assertEquals(2, passthrough.size)
        assertTrue(passthrough.none { it.interp })

        // 所有点同一时刻：不要除零，也不要造出无穷多的行
        val sameT = listOf(p(1.0, x = 0.0), p(1.0, x = 5.0))
        assertEquals(2, TrackResample.resample(sameT, 10.0).size)
    }

    @Test
    fun oversampledRequestsAreThinnedNotExploded() {
        val pts = listOf(p(0.0), p(10.0, x = 10.0))
        val rows = TrackResample.resample(pts, 1000.0, maxRows = 100, maxInterpSpan = 60.0)
        assertTrue(rows.size <= 102, "rows=${rows.size}")
        assertTrue(rows.size > 50, "rows=${rows.size}")
        // 抽稀后仍是等间隔网格（末点是原样补上的真实点，可能比网格多出一小步）
        val body = rows.dropLast(1)
        val d = body[2].t - body[1].t
        body.drop(2).zipWithNext().forEach { (a, b) ->
            assertTrue(abs((b.t - a.t) - d) < 1e-6, "irregular spacing")
        }
        assertEquals(10.0, rows.last().t, 1e-9)
        assertFalse(rows.last().interp)
    }

    @Test
    fun everyMeasuredSampleSurvivesAndSpacingStaysBounded() {
        // 真实场景：42 步、每步 0.83 s、带一点抖动，导成 10 Hz
        val pts = (0..42).map { i ->
            val t = i * 0.83 + (i % 3) * 0.013
            p(t, x = 0.468 * i, y = -0.05 * i, v = 0.56)
        }
        val rows = TrackResample.resample(pts, 10.0)

        // ① 一个真实点都不能丢，且必须标成非插值
        val measured = rows.filter { !it.interp }
        assertEquals(pts.size, measured.size)
        pts.zip(measured).forEach { (src, got) ->
            assertEquals(src.t, got.t, 1e-9)
            assertEquals(src.x, got.x, 1e-9)
            assertEquals(src.y, got.y, 1e-9)
        }

        // ② 时间单调，间隔不超过 1.5 个网格步长
        rows.zipWithNext().forEach { (a, b) ->
            assertTrue(b.t > a.t, "time must increase: ${a.t} -> ${b.t}")
            assertTrue(b.t - a.t < 0.15 + 1e-9, "gap too wide: ${b.t - a.t}")
        }

        // ③ 插值点确实落在两端之间
        rows.forEach { r -> assertTrue(abs(r.x) <= 0.468 * 42 + 1e-6) }
    }

    @Test
    fun gapsAreNotBridgedWithFakeMotion() {
        // 5 s 空档（转身/站着）：不插值，只留两个真实点，让 #gap 去解释
        val pts = listOf(p(0.0, x = 0.0), p(1.0, x = 0.5), p(6.0, x = 0.6), p(6.8, x = 1.0))
        val rows = TrackResample.resample(pts, 10.0)
        val between = rows.filter { it.t > 1.0 && it.t < 6.0 }
        assertTrue(between.isEmpty(), "no rows should be invented inside a gap: ${between.size}")
        assertEquals(4, rows.count { !it.interp })
        // 超过门槛但显式放宽时可以插（给"连续但稀疏"的数据留口子）
        val loose = TrackResample.resample(pts, 10.0, maxInterpSpan = 10.0)
        assertTrue(loose.size > 40, "rows=${loose.size}")
    }

    @Test
    fun negativeOrNanHzIsRejected() {
        assertFailsWith<IllegalArgumentException> { TrackResample.resample(listOf(p(0.0), p(1.0)), -1.0) }
        assertFailsWith<IllegalArgumentException> { TrackResample.resample(listOf(p(0.0), p(1.0)), Double.NaN) }
    }
}
