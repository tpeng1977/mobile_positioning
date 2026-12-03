package dev.trident.core.sim

import dev.trident.core.math.Quat
import dev.trident.core.math.Vec3
import dev.trident.core.math.wrapAngle
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class Scenario(val label: String, val detail: String) {
    OUT_BACK_100("直线往返 100 m", "去程 100 m，折返后回到起点，累计约 202 m"),
    LOOP_100("街区闭环 100 m", "100 m 闭合环线，含四次 90° 转向");

    companion object {
        val ALL = listOf(OUT_BACK_100, LOOP_100)
    }
}

/** 真值采样（200 Hz）。 */
data class TruthSample(
    val t: Double,
    val p: Vec3,
    val v: Vec3,
    val a: Vec3,
    val q: Quat,
    val stance: Boolean,
    val yaw: Double
) {
    val speed: Double get() = v.hNorm()
}

/** 随机数发生器（xorshift64*），保证跨平台可复现。 */
class Rng(seed: Long) {

    private var s: Long = if (seed == 0L) 0x2545F4914F6CDD1DL else seed
    private var spare: Double = Double.NaN

    fun nextU(): Double {
        s = s xor (s shl 13)
        s = s xor (s ushr 7)
        s = s xor (s shl 17)
        return ((s ushr 11).toDouble()) / 9007199254740992.0
    }

    fun gauss(): Double {
        if (!spare.isNaN()) {
            val v = spare
            spare = Double.NaN
            return v
        }
        var u: Double
        var v2: Double
        var r: Double
        do {
            u = 2.0 * nextU() - 1.0
            v2 = 2.0 * nextU() - 1.0
            r = u * u + v2 * v2
        } while (r >= 1.0 || r == 0.0)
        val mul = sqrt(-2.0 * kotlin.math.ln(r) / r)
        spare = v2 * mul
        return u * mul
    }

    fun gauss(sigma: Double): Double = gauss() * sigma

    fun nextInt(bound: Int): Int = (nextU() * bound).toInt().coerceIn(0, bound - 1)
}

object Paths {

    private const val SAMPLING = 0.01

    /** 圆角矩形闭环，周长约 100 m。 */
    fun roundedSquare(perimeter: Double, radius: Double): List<Vec3> {
        val side = (perimeter - 2.0 * PI * radius) / 4.0
        val h = side / 2.0
        val out: MutableList<Vec3> = ArrayList()

        fun line(from: Vec3, to: Vec3) {
            val len = (to - from).norm()
            val n = (len / SAMPLING).toInt().coerceAtLeast(1)
            for (i in 0..n) {
                val u = i.toDouble() / n
                out.add(from * (1.0 - u) + to * u)
            }
        }

        fun arc(cx: Double, cy: Double, a0: Double, a1: Double) {
            val len = kotlin.math.abs(a1 - a0) * radius
            val n = (len / SAMPLING).toInt().coerceAtLeast(1)
            for (i in 0..n) {
                val a = a0 + (a1 - a0) * i / n
                out.add(Vec3(cx + radius * cos(a), cy + radius * sin(a), 0.0))
            }
        }

        // 起点：底边中点（+x 方向）
        out.add(Vec3(0.0, -h - radius, 0.0))
        line(Vec3(0.0, -h - radius, 0.0), Vec3(h, -h - radius, 0.0))
        arc(h, -h, -PI / 2, 0.0)
        line(Vec3(h + radius, -h, 0.0), Vec3(h + radius, h, 0.0))
        arc(h, h, 0.0, PI / 2)
        line(Vec3(h, h + radius, 0.0), Vec3(-h, h + radius, 0.0))
        arc(-h, h, PI / 2, PI)
        line(Vec3(-h - radius, h, 0.0), Vec3(-h - radius, -h, 0.0))
        arc(-h, -h, PI, 3 * PI / 2)
        line(Vec3(-h, -h - radius, 0.0), Vec3(0.0, -h - radius, 0.0))
        return out
    }

    /**
     * 去程 distance 米，末端以半径 radius 的半圆折返（真实人体转弯，航向连续变化），
     * 返程与去程横向错开 2*radius，最后回到起点。
     */
    fun outAndBack(distance: Double, offset: Double): List<Vec3> {
        val radius = (offset / 2.0).coerceAtLeast(0.15)
        val width = 2.0 * radius
        val pts = ArrayList<Vec3>()

        fun line(from: Vec3, to: Vec3) {
            val len = (to - from).norm()
            val n = (len / SAMPLING).toInt().coerceAtLeast(1)
            for (i in 0 until n) {
                val u = i.toDouble() / n
                pts.add(from * (1.0 - u) + to * u)
            }
        }

        fun arc(cx: Double, cy: Double, a0: Double, a1: Double) {
            val len = kotlin.math.abs(a1 - a0) * radius
            val n = (len / SAMPLING).toInt().coerceAtLeast(1)
            for (i in 0 until n) {
                val a = a0 + (a1 - a0) * i / n
                pts.add(Vec3(cx + radius * cos(a), cy + radius * sin(a), 0.0))
            }
        }

        line(Vec3(0.0, 0.0, 0.0), Vec3(0.0, distance, 0.0))
        arc(radius, distance, PI, 0.0)            // 90° → 270°，向 +y 外侧绕行
        line(Vec3(width, distance, 0.0), Vec3(width, 0.0, 0.0))
        arc(radius, 0.0, 0.0, -PI)                // 270° → 90°，向 -y 外侧绕行
        pts.add(Vec3(0.0, 0.0, 0.0))
        return pts
    }

    fun build(scenario: Scenario): List<Vec3> {
        val raw = when (scenario) {
            Scenario.LOOP_100 -> roundedSquare(100.0, 5.0)
            Scenario.OUT_BACK_100 -> outAndBack(100.0, 1.2)
        }
        // 平移到起点为原点，保证与滤波器初始状态一致
        val first = raw.first()
        val shift = Vec3(first.x, first.y, 0.0)
        return raw.map { it - shift }
    }
}

/**
 * 轨迹生成器：给定路径 + 步态参数，生成 200 Hz 真值状态。
 *
 * 模型要点：
 * - 静止 2 s → 平滑加速到步速 → 行走 → 停止 2 s；
 * - 陀螺/加速度含生理性摆动（yaw ±3.5°, pitch ±2.5°, roll ±4°，1.75 Hz）与手抖（4.3 Hz）；
 * - 位置经过高斯低通，避免折角出现非物理冲击。
 */
class TrajectoryGenerator(
    val scenario: Scenario,
    private val seed: Long = 1L,
    private val walkSpeed: Double = 1.35,
    private val stanceDetectable: Boolean = true
) {

    val dt: Double = 0.005
    val path: List<Vec3> = Paths.build(scenario)

    lateinit var truth: List<TruthSample>
        private set

    val pathLength: Double
    val duration: Double get() = truth.last().t

    private val cum = DoubleArray(path.size)

    init {
        var s = 0.0
        for (i in path.indices) {
            if (i > 0) s += (path[i] - path[i - 1]).norm()
            cum[i] = s
        }
        pathLength = s
        generate()
    }

    private fun pointAt(s: Double): Vec3 {
        if (s <= 0.0) return path.first()
        if (s >= pathLength) return path.last()
        var lo = 0
        var hi = path.size - 1
        while (lo + 1 < hi) {
            val mid = (lo + hi) / 2
            if (cum[mid] <= s) lo = mid else hi = mid
        }
        val seg = cum[hi] - cum[lo]
        val u = if (seg < 1e-9) 0.0 else (s - cum[lo]) / seg
        return path[lo] * (1.0 - u) + path[hi] * u
    }

    private fun speedAt(t: Double): Double {
        if (t < 2.0) return 0.0
        val ramp = 1.6
        val u = ((t - 2.0) / ramp).coerceIn(0.0, 1.0)
        val eased = u * u * (3.0 - 2.0 * u)
        return walkSpeed * eased
    }

    private fun generate() {
        val rng = Rng(seed)
        val raw = ArrayList<Vec3>()
        val rawT = ArrayList<Double>()
        var t = 0.0
        var s = 0.0
        var walkEnd = 0.0

        while (true) {
            raw.add(pointAt(s))
            rawT.add(t)
            val v = speedAt(t)
            s += v * dt
            t += dt
            if (s >= pathLength) {
                walkEnd = t
                break
            }
            if (t > 400.0) { walkEnd = t; break }
        }

        // 收尾静止 2 s，末端保持精确在路径终点
        val endT = walkEnd + 2.0
        while (t <= endT) {
            raw.add(path.last())
            rawT.add(t)
            t += dt
        }

        // 闭环用环绕边界，往返用端点保持，确保起点/终点严格重合
        val wrap = scenario == Scenario.LOOP_100
        val smoothed = gaussSmooth(raw, 20.0, wrap)

        val n = smoothed.size
        val posV = ArrayList<Vec3>(n)
        val accV = ArrayList<Vec3>(n)
        for (i in 0 until n) {
            val i0 = (i - 2).coerceIn(0, n - 1)
            val i1 = (i + 2).coerceIn(0, n - 1)
            val span = (i1 - i0) * dt
            posV.add(if (span > 0) (smoothed[i1] - smoothed[i0]) / span else Vec3.ZERO)
        }
        for (i in 0 until n) {
            val i0 = (i - 2).coerceIn(0, n - 1)
            val i1 = (i + 2).coerceIn(0, n - 1)
            val span = (i1 - i0) * dt
            accV.add(if (span > 0) (posV[i1] - posV[i0]) / span else Vec3.ZERO)
        }

        val yawInit = run {
            var k = 0
            while (k < n - 1 && posV[k].hNorm() < 0.4) k++
            atan2(posV[k].y, posV[k].x)
        }
        val swayPhase = rng.nextU() * 2 * PI
        var lastYaw = yawInit

        val out = ArrayList<TruthSample>(n)
        for (i in 0 until n) {
            val speed = posV[i].hNorm()
            val walking = speed > 0.25
            val yawBase = if (walking) atan2(posV[i].y, posV[i].x) else lastYaw
            if (walking) lastYaw = yawBase
            // 摆动幅度随速度平滑升到满幅：静止时无步态摆动（手机静置于台面/握持不动），
            // 否则残留的 1.75 Hz 摆动会在静止零偏标定窗口内引入系统性偏差
            val walkFactor = (speed / 0.6).coerceIn(0.0, 1.0)
            val amp = walkFactor
            val swayYaw = Math.toRadians(3.4) * amp * sin(2 * PI * 1.75 * rawT[i] + swayPhase)
            val swayPitch = Math.toRadians(2.6) * amp * sin(2 * PI * 1.75 * rawT[i] + 1.1)
            val swayRoll = Math.toRadians(4.1) * amp * sin(2 * PI * 0.875 * rawT[i] + 0.4)
            val tremor = Math.toRadians(0.55) * amp * sin(2 * PI * 4.3 * rawT[i])
            val yaw = yawBase + swayYaw + tremor
            val q = Quat.fromYawPitchRoll(yaw, swayPitch, swayRoll)
            out.add(
                TruthSample(
                    t = rawT[i],
                    p = smoothed[i],
                    v = posV[i],
                    a = accV[i],
                    q = q,
                    stance = stanceDetectable && speed < 0.22,
                    yaw = yaw
                )
            )
        }
        truth = out
    }

    private fun gaussSmooth(src: List<Vec3>, sigmaSamples: Double, wrap: Boolean): List<Vec3> {
        val radius = (3 * sigmaSamples).toInt()
        val kernel = DoubleArray(2 * radius + 1)
        var sum = 0.0
        for (k in -radius..radius) {
            val w = kotlin.math.exp(-0.5 * (k * k) / (sigmaSamples * sigmaSamples))
            kernel[k + radius] = w
            sum += w
        }
        for (k in kernel.indices) kernel[k] /= sum

        val n = src.size
        val dst = ArrayList<Vec3>(n)
        for (i in 0 until n) {
            var x = 0.0
            var y = 0.0
            var z = 0.0
            for (k in -radius..radius) {
                var idx = i + k
                idx = if (wrap) ((idx % n) + n) % n else idx.coerceIn(0, n - 1)
                val w = kernel[k + radius]
                x += src[idx].x * w
                y += src[idx].y * w
                z += src[idx].z * w
            }
            dst.add(Vec3(x, y, z))
        }
        return dst
    }

    /** 由真值姿态差分数值求世界系角速度。 */
    fun worldAngularRate(truth: List<TruthSample>): List<Vec3> {
        val out = ArrayList<Vec3>(truth.size)
        for (i in truth.indices) {
            val a = truth[i].q
            val b = truth[(i + 1).coerceAtMost(truth.size - 1)].q
            val dq = b.mul(a.conj()).normalized()
            out.add(dq.rotVec() / dt)
        }
        return out
    }
}
