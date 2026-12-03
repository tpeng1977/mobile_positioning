package dev.trident.core.est

import dev.trident.core.math.Vec3
import kotlin.math.abs
import kotlin.math.pow

/**
 * 步态事件检测 + Weinberg 步长模型。
 * 只依赖加速度模长（相对重力的波动），是行人航位推算（PDR）的标准前端。
 */
class PdrEngine(
    private val strideK: Double = 0.45,
    private val gravity: Double = 9.81,
    /**
     * 个人步长（米）。> 0 时直接采用该值，跳过 Weinberg 估计：
     * 用户用 10 m 地面标定一次，之后每一步就是这一步，误差不再随手臂摆动漂。
     */
    private val fixedStep: Double = 0.0
) {

    var stepCount: Int = 0
        private set

    /** 最近一步的步长与周期，界面用来解释"为什么走了这么远" */
    var lastLength: Double = 0.0
        private set
    var lastPeriod: Double = 0.0
        private set

    private var prevDev = 0.0
    private var peakDev = 0.0
    private var valleyDev = 0.0
    private var lastPeakT = Double.NaN
    private var warmed = 0

    data class StepEvent(val t: Double, val length: Double, val period: Double, val speed: Double)

    fun onSample(t: Double, accNorm: Double): StepEvent? {
        val dev = accNorm - gravity
        warmed++
        if (dev > peakDev) peakDev = dev
        if (dev < valleyDev) valleyDev = dev

        val isPeak = prevDev > 0.12 && dev < prevDev && peakDev > 0.28
        prevDev = dev
        if (!isPeak) {
            if (warmed < 5) {
                peakDev = dev
                valleyDev = dev
            }
            return null
        }
        // 单步周期不得短于 0.42 s（≈2.4 Hz，已高于正常步行步频），
        // 否则手持手机的小幅晃动会被当成一步，步数翻倍、里程翻倍。
        if (!lastPeakT.isNaN() && t - lastPeakT < 0.42) return null
        val amp = (peakDev - valleyDev).coerceIn(0.30, 6.0)
        // Weinberg：步长随加速度幅度缓慢增长。K=0.45 对应成人常规步行 0.55–0.65 m/步；
        // 上限压到 0.85 m——超过这个值已不是"一步"，而是把两报并成一步。
        val stepLength = if (fixedStep > 0.0) fixedStep.coerceIn(0.30, 1.20) else (strideK * amp.pow(0.25)).coerceIn(0.35, 0.85)
        val period = if (lastPeakT.isNaN() || t - lastPeakT > 2.5) 0.57 else (t - lastPeakT)
        lastPeakT = t
        peakDev = dev
        valleyDev = dev
        stepCount++
        lastLength = stepLength
        lastPeriod = period
        return StepEvent(t, stepLength, period, stepLength / period)
    }
}

/**
 * 静止/支撑相检测：加速度模长贴近重力且陀螺模长很小并持续一段时间。
 * 用于 ZUPT（零速修正）与重力方向对齐（ZARU）。
 */
class StaticDetector(
    private val accTol: Double = 0.06,
    private val gyroTol: Double = 0.12,
    private val holdSec: Double = 0.15,
    private val gravity: Double = 9.81
) {
    private var sinceT = Double.NaN

    fun update(t: Double, accNorm: Double, gyroNorm: Double): Boolean {
        val still = abs(accNorm - gravity) < accTol && gyroNorm < gyroTol
        if (!still) {
            sinceT = Double.NaN
            return false
        }
        if (sinceT.isNaN()) sinceT = t
        return t - sinceT >= holdSec
    }

    fun reset() { sinceT = Double.NaN }
}

/** 无 IMU 时的平面常速卡尔曼滤波（GNSS-only / Vision-only / GNSS+Vision）。 */
class PlanarKf(
    var x: Double = 0.0,
    var y: Double = 0.0,
    var vx: Double = 0.0,
    var vy: Double = 0.0,
    private val accelNoise: Double = 0.45
) {
    private val p = DoubleArray(16)
    private val tmp = DoubleArray(16)

    init {
        p[0] = 1e-6; p[5] = 1e-6; p[10] = 0.25; p[15] = 0.25
    }

    fun predict(dt: Double) {
        x += vx * dt
        y += vy * dt
        // P = F P Fᵀ（F = [[I, dtI], [0, I]]），就地计算不分配
        for (i in 0 until 4) for (j in 0 until 4) {
            var s = 0.0
            for (k in 0 until 4) {
                val fik = when (k) {
                    0 -> if (i == 0) 1.0 else 0.0
                    1 -> if (i == 1) 1.0 else 0.0
                    2 -> if (i == 0) dt else if (i == 2) 1.0 else 0.0
                    else -> if (i == 1) dt else if (i == 3) 1.0 else 0.0
                }
                s += fik * p[k * 4 + j]
            }
            tmp[i * 4 + j] = s
        }
        for (i in 0 until 4) for (j in 0 until 4) {
            var s = 0.0
            for (k in 0 until 4) {
                val fjk = when (k) {
                    0 -> if (j == 0) 1.0 else 0.0
                    1 -> if (j == 1) 1.0 else 0.0
                    2 -> if (j == 0) dt else if (j == 2) 1.0 else 0.0
                    else -> if (j == 1) dt else if (j == 3) 1.0 else 0.0
                }
                s += tmp[i * 4 + k] * fjk
            }
            p[i * 4 + j] = s
        }
        val qa = accelNoise * accelNoise
        p[2 * 4 + 2] += qa * dt
        p[3 * 4 + 3] += qa * dt
        p[0] += qa * dt * dt * dt / 3.0
        p[5] += qa * dt * dt * dt / 3.0
        p[2] += qa * dt * dt / 2.0
        p[8] += qa * dt * dt / 2.0
        p[1 * 4 + 2] += qa * dt * dt / 2.0
        p[2 * 4 + 0] += qa * dt * dt / 2.0
        p[1 * 4 + 3] += qa * dt * dt / 2.0
        p[3 * 4 + 1] += qa * dt * dt / 2.0
    }

    fun updatePosition(mx: Double, my: Double, sigma: Double) {
        val r = sigma * sigma
        for (axis in 0 until 2) {
            val h = DoubleArray(4)
            h[axis] = 1.0
            val meas = if (axis == 0) mx else my
            val est = if (axis == 0) x else y
            // S = H P H^T + R
            var s = r
            for (i in 0 until 4) for (j in 0 until 4) s += h[i] * p[i * 4 + j] * h[j]
            val k = DoubleArray(4)
            for (i in 0 until 4) {
                var v = 0.0
                for (j in 0 until 4) v += p[i * 4 + j] * h[j]
                k[i] = v / s
            }
            val innov = meas - est
            x += k[0] * innov
            y += k[1] * innov
            vx += k[2] * innov
            vy += k[3] * innov
            val np = p.copyOf()
            for (i in 0 until 4) for (j in 0 until 4) {
                np[i * 4 + j] -= k[i] * (p[0 * 4 + j] * h[0] + p[1 * 4 + j] * h[1] +
                    p[2 * 4 + j] * h[2] + p[3 * 4 + j] * h[3])
            }
            np.copyInto(p)
        }
    }

    val horizontalSigma: Double get() = kotlin.math.sqrt(p[0] + p[5])
    val velocitySigma: Double get() = kotlin.math.sqrt(p[10] + p[15])
    val velocity: Vec3 get() = Vec3(vx, vy, 0.0)
}
