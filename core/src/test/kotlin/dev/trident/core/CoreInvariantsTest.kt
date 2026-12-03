package dev.trident.core

import dev.trident.core.est.InsEkf
import dev.trident.core.est.PdrEngine
import dev.trident.core.fid.Marker
import dev.trident.core.fid.MarkerMap
import dev.trident.core.math.Vec3
import dev.trident.core.math.wrapAngle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 核心不变量测试：这些数字是所有"误差多大"结论的地基，
 * 任何一次调参都必须让它们继续成立，否则不要发版。
 *
 * 只测纯 Kotlin 模块，不依赖 Android / 传感器。
 */
class CoreInvariantsTest {

    // ---------- 步态前端 ----------

    @Test
    fun pdrCountsStepsAtNormalWalkingCadence() {
        val pdr = PdrEngine(strideK = 0.45)
        val dt = 0.01
        val period = 0.62          // ≈ 97 步/分钟
        val amp = 0.55             // 加速度模长 ±0.55 m/s²
        var steps = 0
        var t = 0.0
        while (t < 10.0) {
            val accNorm = 9.81 + amp * sin(2.0 * PI * t / period)
            if (pdr.onSample(t, accNorm) != null) steps++
            t += dt
        }
        // 10 s / 0.62 s ≈ 16 步；允许 ±2 步的相位与首步误差
        assertTrue(steps in 14..18, "正常步频应得到约 16 步，实际 $steps")
        assertTrue(pdr.lastLength in 0.35..0.85, "Weinberg 步长应在 0.35–0.85，实际 ${pdr.lastLength}")
        assertTrue(abs(pdr.lastPeriod - period) < 0.06, "步周期应≈0.62 s，实际 ${pdr.lastPeriod}")
    }

    @Test
    fun pdrCadenceRecoversAfterShortHandShakeBurst() {
        // 走 3 s → 抖 1 s（≠ 步频）→ 再走 3 s；总步数不能明显多于正常步态
        val pdr = PdrEngine(strideK = 0.45)
        var steps = 0
        var t = 0.0
        while (t < 7.0) {
            val freq = if (t in 3.0..4.0) 4.2 else 1.0 / 0.62
            val amp = if (t in 3.0..4.0) 0.6 else 0.55
            val accNorm = 9.81 + amp * sin(2.0 * PI * t * freq)
            if (pdr.onSample(t, accNorm) != null) steps++
            t += 0.01
        }
        // 正常 7 s ≈ 11 步；抖动段最多被折射窗放行 ~2 步
        assertTrue(steps in 9..15, "短暂手抖后步数应仍在正常量级，实际 $steps")
    }

    @Test
    fun fixedStepOverridesWeinbergAndStaysInRange() {
        val pdr = PdrEngine(strideK = 0.45, fixedStep = 0.65)
        var last = 0.0
        var t = 0.0
        while (t < 3.0) {
            val ev = pdr.onSample(t, 9.81 + 0.5 * sin(2.0 * PI * t / 0.6))
            if (ev != null) last = ev.length
            t += 0.01
        }
        assertTrue(last > 0.64 && last < 0.66, "固定步长应严格生效，实际 $last")
    }

    // ---------- ESKF ----------

    @Test
    fun eskfDoesNotDriftWhenGravityIsCancelled() {
        val ekf = InsEkf()
        ekf.initializeStatic(Vec3.ZERO)
        // 机身 z 轴朝上、静止：R·f = (0,0,9.81)，与 -g 抵消，位置/速度都不该动
        val acc = Vec3(0.0, 0.0, 9.81)
        var t = 0.0
        while (t < 5.0) {
            ekf.predict(Vec3.ZERO, acc, 0.01)
            ekf.staticUpdate(acc)
            t += 0.01
        }
        assertTrue(ekf.p.hNorm() < 0.01, "静止 5 s 位置漂移应 <1 cm，实际 ${ekf.p.hNorm()} m")
        assertTrue(ekf.v.hNorm() < 0.01, "静止 5 s 速度应≈0，实际 ${ekf.v.hNorm()} m/s")
        assertTrue(ekf.P[0, 0].isFinite() && ekf.P[0, 0] > 0.0, "位置方差应为有限正数")
    }

    @Test
    fun eskfHeadingIsWrappedNotAccumulated() {
        // 连续转 10 圈后，wrapAngle 必须仍落在 (-π, π]，不能越滚越大
        val raw = 20.0 * PI
        val wrapped = wrapAngle(raw)
        assertTrue(wrapped in -PI..PI, "wrapAngle 结果越界：$wrapped")
        assertTrue(abs(wrapped) < 1e-9, "20π 应折回 0，实际 $wrapped")
        assertTrue(wrapAngle(Double.NaN) == 0.0, "NaN 输入应安全返回 0")
    }

    @Test
    fun positionObservationShrinksVarianceAndStaysFinite() {
        val ekf = InsEkf()
        ekf.initializeStatic(Vec3.ZERO)
        val p00Before = ekf.P[0, 0]
        ekf.updatePosition(1.0, 2.0, 0.3)
        assertTrue(ekf.p.x.isFinite() && ekf.p.y.isFinite(), "状态必须有限")
        assertTrue(ekf.P[0, 0] < p00Before, "位置观测应收缩方差：${p00Before} → ${ekf.P[0, 0]}")
        assertTrue(ekf.P[0, 0] < 1.0e4, "观测后方差不应触上限")
    }

    // ---------- 标记地图 ----------

    @Test
    fun markerProjectionIsMonotonicAlongTheChain() {
        // 沿 x 轴每 10 m 一枚，共 6 枚
        val markers = (0 until 6).map {
            Marker(idx = it, id = 100 + it, s = it * 10.0, p = Vec3(it * 10.0, 0.0, 0.0), yawRad = 0.0)
        }
        val map = MarkerMap(markers, spacing = 10.0)
        val sAt0 = map.projectS(Vec3(0.0, 1.0, 0.0))
        val sAt25 = map.projectS(Vec3(25.0, 1.0, 0.0))
        val sAt50 = map.projectS(Vec3(50.0, -1.0, 0.0))
        assertTrue(sAt0 < 1.0, "起点投影应≈0，实际 $sAt0")
        assertTrue(abs(sAt25 - 25.0) < 0.5, "25 m 处投影应≈25，实际 $sAt25")
        assertTrue(abs(sAt50 - 50.0) < 0.5, "50 m 处投影应≈50，实际 $sAt50")
        assertEquals(3, map.nearestIndex(31.0), "31 m 最近标记应是第 3 枚")
    }
}
